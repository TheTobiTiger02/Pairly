using Pairly.Continuity.Browser;
using Pairly.Continuity.Handoff;
using Pairly.Continuity.Media;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity;

/// <summary>
/// Everything that makes this PC a Pairly device, wired together: the host, every activity source
/// (browser tabs, media sessions, windows), the openers, and the coordinator. The desktop app and
/// the headless dev host both run exactly this.
/// </summary>
public sealed class ContinuityRuntime : IAsyncDisposable
{
    private readonly HttpClient _http;

    public ContinuityRuntime(Pairly.Server.ContinuityLink link)
    {
        // Physical pixels everywhere: window bounds, capture and input must agree on every monitor.
        SetProcessDpiAwarenessContext(new IntPtr(-4) /* PER_MONITOR_AWARE_V2 */);
        Host = new ContinuityHost(link);
        _http = new HttpClient(new LookupHandler(Host) { AllowAutoRedirect = false }) { MaxResponseContentBufferSize = 8 * 1024 * 1024, Timeout = TimeSpan.FromSeconds(10) };
        var youtube = new YouTubeResolver(_http);
        Media = new MediaSessionSource(Host.Diagnostics, Host.Files);
        Browser = new BrowserBridge(Host.Diagnostics, _http);
        Windows = new WindowSource(Host.Files) { Enabled = () => Host.Participants().Any(d => Host.IsConnected(d.DeviceId)) };
        link.Browser = async ctx => { if (Host.Options.Browser) await Browser.HandleAsync(ctx); else ctx.Response.StatusCode = 403; };
        Media.IsCoveredElsewhere = Browser.Covers;

        Browser.Approvals = new BrowserApprovals(Path.Combine(Host.StorageDirectory, "browser-approvals.json"));
        Apps = new Pairly.Continuity.Apps.AppDirectory(Host.StorageDirectory, Host.Diagnostics) { ResumeExisting = ResumeExistingAsync };
        var mediaOpener = new MediaOpener(Media, youtube, Host.Diagnostics, Browser.ExpectSeek, ResumeExistingAsync);
        Coordinator = new HandoffCoordinator(
            Host,
            [Browser, Media, Windows],
            [
                new LocalMediaOpener(Host.Files, Media, Host.Diagnostics),
                mediaOpener
            ],
            new ActivityEnricher(youtube, Host.Diagnostics, new StremioResolver(_http)),
            Apps)
        {
            OfferStream = (activity, target, sessionId, sentHere) => Host.Sharing(target) && Host.Allows(target, Access.Stream) && activity.Window is { } window
                ? Host.WindowStreams.Start(target, DesktopWindows.FromToken(window.WindowToken), activity.Title, sessionId, sentHere)
                : null,
            // Both ways, whichever the activity came from: pausing an already paused player is harmless.
            PauseElsewhere = async activity => await Browser.PauseMatchingAsync(activity.Title) | await Media.PauseMatchingAsync(activity.Title),
            OfferDocument = (activity, target) => activity.Window is { } window && DesktopWindows.Describe(DesktopWindows.FromToken(window.WindowToken)) is { } shown
                && Documents.DocumentService.Prepare(shown) is { } path ? Host.Documents.Offer(path, target) : null,
            OpenInBrowser = (activity, browser) => mediaOpener.TryOpenAsync(activity, browser, CancellationToken.None),
            CaptureBrowserReturnTarget = Browser.CaptureReturnTarget
        };
        Host.Documents.FileOf = id => Coordinator.LocalActivities.FirstOrDefault(item => item.Id == id)?.Window is { } window
            && DesktopWindows.Describe(DesktopWindows.FromToken(window.WindowToken)) is { } shown ? Documents.DocumentService.Prepare(shown) : null;
        Host.Documents.Send = (target, path) => Host.Documents.Offer(path, target) is { } document ? Coordinator.SendDocumentAsync(target, document) : Task.CompletedTask;
        Host.MessageReceived += new RemoteViews(Host, Apps.Pc).ReceiveAsync;
        Presence.Changed += state =>
        {
            if (state == PresenceState.Locked) Host.WindowStreams.StopAll();
            Coordinator.SetLocalPresence(state);
        };
        Nearby = new NearbyDevices(Host.Devices, Host.Diagnostics, PresenceMonitor.IdleTime);
        Host.MessageReceived += (deviceId, envelope) =>
        {
            if (envelope.Type == MessageTypes.DeviceMotion && envelope.Read<MotionPayload>() is { Walking: true })
            {
                Nearby.Walking(deviceId, DateTimeOffset.UtcNow);
            }

            return Task.CompletedTask;
        };
        // A phone changing Wi-Fi as it walks off reconnects: what it missed meanwhile is sent again.
        Host.DeviceConnectionChanged += (deviceId, connected) =>
        {
            if (connected && Nearby.IsNear(deviceId) is { } near)
            {
                _ = Host.SendAsync(deviceId, MessageTypes.Proximity, new ProximityPayload(near));
            }
        };
        Nearby.Changed += (deviceId, near) =>
        {
            _ = Host.SendAsync(deviceId, MessageTypes.Proximity, new ProximityPayload(near));
            // Sat down with the phone: offer what it was doing. While locked, unlocking offers it instead.
            if (near && Presence.State != PresenceState.Locked && Coordinator.SuggestionForReturn(deviceId) is { } suggestion)
            {
                WelcomeBack?.Invoke(suggestion.Device, suggestion.Activity);
            }
        };
        Presence.Returned += away =>
        {
            if (Coordinator.SuggestionForReturn() is { } suggestion)
            {
                WelcomeBack?.Invoke(suggestion.Device, suggestion.Activity);
            }
        };
        Browser.SendRequested += (activityId, target) => _ = Coordinator.SendAsync(target, activityId);
        Browser.SendUrlRequested += (activity, target) => _ = Coordinator.SendActivityAsync(target, activity);
        Browser.FindHandoff = Coordinator.History.Find;
        Browser.ReturnTabUpdated = Coordinator.History.UpdateReturnTab;
        Browser.CorrelatedSendRequested += request => _ = SendBrowserAsync(request);
        Browser.CorrelatedRetryRequested += (previous, requestId) => _ = RetryBrowserAsync(previous, requestId);
        Coordinator.HandoffUpdated += Browser.PublishHandoff;
        Coordinator.DevicesChanged += PublishDevicesToBrowsers;
    }

    private async Task SendBrowserAsync(BrowserSendRequest request)
    {
        try
        {
            if (request.Activity is { } activity) await Coordinator.SendActivityAsync(request.TargetDeviceId, activity, requestId: request.RequestId);
            else await Coordinator.SendAsync(request.TargetDeviceId, request.ActivityId, requestId: request.RequestId);
        }
        catch (Exception ex) { Coordinator.FailRequest(request.RequestId, ex.Message); }
    }

    private async Task RetryBrowserAsync(string previous, string requestId)
    {
        await Coordinator.RecoverAsync(previous, newRequestId: requestId);
    }

    /// <summary>The phone sends go to first (the app's default), for the browsers' menus.</summary>
    public Func<string?>? DefaultPhone { get; set; }

    /// <summary>Tells the browser extensions which phones there are, the default one marked.</summary>
    public void PublishDevicesToBrowsers()
    {
        var preferred = DefaultPhone?.Invoke();
        Browser.PublishDevices(Coordinator.GetDevices()
            .Where(device => device.Kind == DeviceKinds.Phone)
            .Select(device => new BridgeDevice(device.DeviceId, device.Name, device.Online, device.DeviceId == preferred))
            .ToArray());
    }

    /// <summary>Something coming back continues in the tab or app that still has it, when one does.</summary>
    private async Task<OpenResult?> ResumeExistingAsync(Activity activity, long positionMs, string? browserExe) =>
        await Browser.TryResumeAsync(activity, positionMs, browserExe)
        ?? (browserExe is null && activity.ContinuationId is null && activity.Playback is not null
            && !ContentLinks.IsTwitchLive(activity.Url ?? "")
            && await Media.TryResumeAsync(activity, positionMs) ? OpenResult.Opened("Continued where it was on this PC") : null);

    public ContinuityHost Host { get; }
    public MediaSessionSource Media { get; }
    public BrowserBridge Browser { get; }
    public WindowSource Windows { get; }
    public HandoffCoordinator Coordinator { get; }
    public Pairly.Continuity.Apps.AppDirectory Apps { get; }
    public PresenceMonitor Presence { get; } = new();

    /// <summary>Phones near this PC, from their Bluetooth signal.</summary>
    public NearbyDevices Nearby { get; }

    /// <summary>
    /// The user came back to this PC while a phone is playing something: offer to continue it
    /// here. Any thread.
    /// </summary>
    public event Action<DeviceView, Activity>? WelcomeBack;

    public async Task StartAsync()
    {

        Host.DeviceConnectionChanged += (id, online) =>
        {
            if (online && Host.Allows(id, Access.Handoff)) _ = StartMediaAsync();
        };
        if (Host.Participants().Any(x => Host.IsConnected(x.DeviceId))) await StartMediaAsync();
        if (Host.Options.Nearby) Nearby.Start();
        _ = Apps.Pc.RefreshAsync();
    }

    private int _started;
    private async Task StartMediaAsync()
    {
        if (Interlocked.Exchange(ref _started, 1) != 0) return;
        try { await Media.StartAsync(); }
        catch (Exception ex) { Interlocked.Exchange(ref _started, 0); Host.Diagnostics.Record(DiagnosticsCategory.Media, "media.unavailable", ex.Message); }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr value);

    public async ValueTask DisposeAsync()
    {
        Coordinator.Dispose();
        Presence.Dispose();
        Nearby.Dispose();
        Windows.Dispose();
        Media.Dispose();
        Host.Dispose();
        await Task.CompletedTask;
        _http.Dispose();
    }
}
