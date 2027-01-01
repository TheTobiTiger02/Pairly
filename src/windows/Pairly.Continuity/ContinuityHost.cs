using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Pairly.Continuity.Media;
using Pairly.Continuity.Protocol;
using Pairly.Continuity.Streaming;
using Pairly.Server;

namespace Pairly.Continuity;

/// <summary>4096 was the sign-in over Remote Desktop. Phones may still have it saved, so it must not come to mean something else.</summary>
[Flags]
public enum Access { None = 0, Handoff = 1, Remote = 2, Stream = 4, Audio = 8, Folders = 16, Wake = 32, Hotspot = 64, Power = 128, History = 256, Desktop = 512, Library = 1024, Discovery = 2048, Documents = 8192 }

public sealed class ContinuityOptions
{
    public ConcurrentDictionary<string, Access> Grants { get; set; } = new();
    public bool Browser { get; set; }
    public bool Nearby { get; set; }
    public bool Suggestions { get; set; }
    public bool Lookups { get; set; }
    public Dictionary<string, int> Shortcuts { get; set; } = [];
    public bool Hotkeys { get; set; }
    public bool CopyCodes { get; set; }
    public bool AutoOpen { get; set; }
    public string? DefaultPhone { get; set; }
    public string[] Folders { get; set; } = [];
    public StreamQuality Quality { get; set; }
    public bool PlayOnBoth { get; set; }
    public bool StreamAudio { get; set; }
    public AwayScreen AwayScreen { get; set; }

    /// <summary>PDFs open in a window of Pairly's while a device writes on them.</summary>
    public bool DocumentWindow { get; set; } = true;

    /// <summary>A button on the window of a program that shows a PDF, except in these programs.</summary>
    public bool DocumentButton { get; set; } = true;
    public string[] NoButtonIn { get; set; } = [];

    /// <summary>An entry for PDFs in the right-click menu of the Explorer.</summary>
    public bool DocumentMenu { get; set; } = true;

    /// <summary>The device a document went to last.</summary>
    public string? LastDocumentDevice { get; set; }

    /// <summary>Devices whose permission to change documents was asked for once.</summary>
    public HashSet<string> DocumentsAsked { get; set; } = [];
}

/// <summary>What keeps a document from going to a device.</summary>
public enum DocumentObstacle { None, Offline, NotSharedHere, NotSharedThere, OldApp }

internal sealed class LookupHandler(ContinuityHost host) : HttpClientHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
        host.Options.Lookups && request.RequestUri is { Scheme: "https", Host: "www.youtube.com" or "v3-cinemeta.strem.io" or "i.ytimg.com" }
            ? base.SendAsync(request, token) : Task.FromResult(new HttpResponseMessage(HttpStatusCode.Forbidden));
}

/// <summary>Routes only negotiated, authenticated extensions. Pairly owns all device trust and sockets.</summary>
public sealed class ContinuityHost : IDisposable
{
    private readonly ContinuityLink _link;
    private readonly InternetDiscovery _discovery;
    public Uri? Coordinator => _discovery.Endpoint;
    private readonly PlayerLibrary _library = new();
    private readonly ConcurrentDictionary<string, long> _online = new();
    private readonly ConcurrentDictionary<string, bool> _participation = new();
    private readonly ConcurrentDictionary<(string Device, string Token), DateTime> _mediaLeases = new();
    private readonly ConcurrentDictionary<string, (string Device, string Path, DateTime Until)> _downloads = new();
    public ContinuityOptions Options { get; }
    public HostIdentity Identity => _link.Identity;
    public string StorageDirectory => Identity.StorageDirectory;
    public Pairly.Core.DeviceRegistry Devices => _link.Devices;
    public DeviceNames DeviceNames { get; }
    public DeviceBatteries Batteries { get; } = new();
    public WakeRelays WakeRelays { get; }
    public DiagnosticsLog Diagnostics { get; } = new();
    public HandoffTimeline Timeline { get; }
    public LocalFiles Files { get; } = new();
    public SharedFolders Shared { get; } = new();
    public MediaChannelHub MediaChannels { get; }
    public WindowStreamService WindowStreams { get; }
    public PcSound Sound { get; }
    public DeviceSound DeviceSounds { get; }
    public PcRemote Remote { get; }
    public AwayGuard Away { get; }
    public Documents.DocumentService Documents { get; }
    private readonly ConcurrentDictionary<string, bool> _documents = new();

    /// <summary>Whether the app on that device knows documents.</summary>
    public bool SupportsDocuments(string id) => _documents.ContainsKey(id) && IsConnected(id);

    public DocumentObstacle ObstacleTo(string id) =>
        !_online.ContainsKey(id) ? DocumentObstacle.Offline
        : !Allows(id, Access.Handoff) ? DocumentObstacle.NotSharedHere
        : !_participation.GetValueOrDefault(id) ? DocumentObstacle.NotSharedThere
        : !_documents.ContainsKey(id) ? DocumentObstacle.OldApp : DocumentObstacle.None;

    /// <summary>True once per pairing: the first document asks whether the device may change it.</summary>
    public bool AskAboutDocuments(string id) => !Allows(id, Access.Documents) && TrustOf(id) is { } key && !Options.DocumentsAsked.Contains(key);

    public void DocumentsAnswered(string id, bool allow)
    {
        if (TrustOf(id) is not { } key) return;
        Options.DocumentsAsked.Add(key);
        if (allow) Grant(id, Granted(id) | Access.Documents); else Save();
    }

    internal string? TrustOf(string id) => Devices.GetDevice(id) is { } phone ? GrantKey(phone.TrustKey) : null;
    public event Func<string, Envelope, Task>? MessageReceived;
    public event Action<string, bool>? DeviceConnectionChanged;
    private string SettingsPath => Path.Combine(StorageDirectory, "continuity.json");

    public ContinuityHost(ContinuityLink link)
    {
        _link = link;
        try { Options = JsonSerializer.Deserialize<ContinuityOptions>(File.ReadAllText(SettingsPath)) ?? new(); }
        catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException) { Options = new(); }
        DeviceNames = new(Path.Combine(StorageDirectory, "device-names.json"));
        WakeRelays = new(Path.Combine(StorageDirectory, "wake-relays.json"));
        Timeline = new(Diagnostics);
        MediaChannels = new(link.Tickets, Diagnostics);
        WindowStreams = new(MediaChannels, Diagnostics, Timeline) { MutedAppsPath = Path.Combine(StorageDirectory, "muted-apps.json") };
        WindowStreams.AudioAllowed = id => Allows(id, Access.Audio);
        WindowStreams.Allowed = (id, desktop) => desktop ? Allows(id, Access.Remote | Access.Desktop) : Allows(id, Access.Stream) && (Sharing(id) || Allows(id, Access.Remote));
        WindowStreams.RestoreMutedApps();
        Away = new(MediaChannels.IsRemote, () => WindowStreams.IsStreaming);
        WindowStreams.SessionChanged += (id, _, started) => { if (started) Away.Used(id); };
        WindowStreams.Resumed += id => Away.Used(id);
        WindowStreams.InputArrived += () => Away.Typing();
        Away.Interrupted += local => WindowStreams.StopAll(local ? "someone is using the PC" : "Windows was locked", local ? "local" : null);
        Sound = new(MediaChannels, WindowStreams, Diagnostics);
        DeviceSounds = new(this);
        Remote = new(this);
        Apply();
        _discovery = new(this);
        link.Disconnected = Disconnect;
        link.Receive = Receive;
        link.Stream = (socket, token) => socket.IsEncrypted && _online.TryGetValue(socket.DeviceId, out var gen)
            && socket.SessionId == gen.ToString() && CanUseMedia(socket.DeviceId)
            ? MediaChannels.AcceptAsync(socket, token) : socket.DisposeAsync().AsTask();
        link.ResolveFile = Resolve;
        Documents = new(this);
        link.Document = Documents.HandleAsync;
    }

    private void Apply()
    {
        Shared.Roots = Options.Folders;
        WindowStreams.Quality = Options.Quality;
        WindowStreams.PlayOnBoth = Options.PlayOnBoth;
        WindowStreams.StreamAudio = Options.StreamAudio;
        Away.Mode = Options.AwayScreen;
    }

    public void Save()
    {
        Apply();
        File.WriteAllText(SettingsPath + ".tmp", JsonSerializer.Serialize(Options));
        File.Move(SettingsPath + ".tmp", SettingsPath, true);
    }

    // A re-pair with the same device ID has a different trust key and starts with no privileges.
    public static string GrantKey(string trustKey) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes("Pairly grants/" + trustKey)));
    public Access Granted(string id) => Devices.GetDevice(id) is { } phone ? Options.Grants.GetValueOrDefault(GrantKey(phone.TrustKey)) : Access.None;
    public bool Allows(string id, Access access) => Granted(id).HasFlag(access);
    internal bool CanTakePlayback(string id) => Sharing(id) && Allows(id, Access.Remote | Access.Library);
    public bool Sharing(string id) => Allows(id, Access.Handoff) && _participation.GetValueOrDefault(id);
    public void Grant(string id, Access access)
    {
        if (Devices.GetDevice(id) is not { } phone) return;
        Options.Grants[GrantKey(phone.TrustKey)] = access;
        Save();
        if (_online.TryGetValue(id, out var gen))
        {
            var participating = _participation.GetValueOrDefault(id);
            var documents = _documents.ContainsKey(id);
            WindowStreams.Stop(id);
            Disconnect(id, gen);
            _participation[id] = participating;
            if (documents) _documents[id] = true;
            Connect(id, gen);
        }
    }

    public IEnumerable<Pairly.Core.LinkedDevice> Participants() => Devices.GetDevices().Where(d => Sharing(d.DeviceId));
    public bool IsConnected(string id) => _online.ContainsKey(id) && Granted(id) != Access.None;
    private bool CanUseMedia(string id) => (Granted(id) & (Access.Stream | Access.Audio | Access.Remote)) != 0;
    private void Disconnect(string id, long generation)
    {
        if (!_online.TryRemove(new KeyValuePair<string,long>(id, generation))) return;
        _participation.TryRemove(id, out _);
        _documents.TryRemove(id, out _);
        foreach (var key in _mediaLeases.Keys.Where(key => key.Device == id)) _mediaLeases.TryRemove(key, out _);
        WindowStreams.Pause(id);
        _library.Revoke(id);
        Sound.Stop(id);
        MediaChannels.Disconnect(id);
        Batteries.Clear(id);
        foreach (var item in _downloads.Where(x => x.Value.Device == id)) _downloads.TryRemove(item.Key, out _);
        DeviceConnectionChanged?.Invoke(id, false);
    }

    private void Connect(string id, long gen)
    {
        _online[id] = gen;
        SendAccess(id);
        if (Sharing(id)) DeviceConnectionChanged?.Invoke(id, true);
        if (Allows(id, Access.Wake)) PublishWake();
    }

    private void SendAccess(string id) => _ = _link.SendAsync(id, Envelope.Create("access", Identity.HostId, new
    {
        grants = (int)Granted(id), documents = true, documentWindow = Documents?.Window?.Invoke() == true,
        coordinator = Allows(id, Access.Discovery) ? Coordinator?.AbsoluteUri : null
    }));

    /// <summary>After something every device should know about this PC changed.</summary>
    public void SendAccess() { foreach (var id in _online.Keys) SendAccess(id); }

    private void PublishWake()
    {
        var ids = _online.Keys.Where(id => Allows(id, Access.Wake)).ToArray();
        var relays = WakeRelays.All.Where(r => Allows(r.Key, Access.Wake))
            .Select(r => new WakeRelay(r.Key, DeviceNames.Get(r.Key) ?? Devices.GetDevice(r.Key)!.DisplayName, r.Value)).ToArray();
        var key = HMACSHA256.HashData(Identity.Certificate.GetCertHash(HashAlgorithmName.SHA256), Encoding.UTF8.GetBytes(
            string.Join("|", Devices.GetDevices().Where(d => Allows(d.DeviceId, Access.Wake)).OrderBy(d => d.DeviceId).Select(d => d.TrustKey))));
        foreach (var id in ids) _ = SendAsync(id, MessageTypes.HostEndpoints, new HostEndpointsPayload(Identity.HostId, [], WakeTargets(), Convert.ToBase64String(key), relays));
    }

    private string? Resolve(string token)
    {
        if (token.StartsWith("player-", StringComparison.Ordinal))
            return _library.Resolve(token, id => IsConnected(id) && Allows(id, Access.Library));
        if (_downloads.TryGetValue(token, out var item))
            return item.Until > DateTime.UtcNow && IsConnected(item.Device) && Allows(item.Device, Access.Folders)
                ? Shared.ResolveFile(item.Path) : null;
        return _mediaLeases.Any(p => p.Key.Token == token && p.Value > DateTime.UtcNow && Sharing(p.Key.Device) && IsConnected(p.Key.Device))
            ? Files.Resolve(token) : null;
    }

    private async Task Receive(string id, long gen, JsonElement payload)
    {
        var msg = payload.Deserialize<Envelope>(Json.Options);
        if (msg is null || msg.Version != Envelope.CurrentVersion || msg.DeviceId != id || msg.Payload.ValueKind != JsonValueKind.Object) return;
        if (msg.Type == "hello")
        {
            if (_online.TryGetValue(id, out var old)) { if (old >= gen) return; Disconnect(id, old); }
            _participation[id] = msg.Payload.TryGetProperty("handoff", out var enabled) && enabled.ValueKind == JsonValueKind.True;
            Connect(id, gen);
            return;
        }
        if (!_online.TryGetValue(id, out var current) || current != gen || !IsConnected(id)) return;
        if (msg.Type == "participation")
        {
            var next = msg.Payload.TryGetProperty("handoff", out var active) && active.ValueKind == JsonValueKind.True;
            if (_participation.GetValueOrDefault(id) == next) return;
            _participation[id] = next;
            if (!next)
            {
                WindowStreams.Stop(id);
                foreach (var key in _mediaLeases.Keys.Where(key => key.Device == id)) _mediaLeases.TryRemove(key, out _);
            }
            if (Allows(id, Access.Handoff)) DeviceConnectionChanged?.Invoke(id, next);
            return;
        }
        switch (msg.Type)
        {
            case MessageTypes.DeviceInfo:
                var info = msg.ReadRequired<DeviceInfoPayload>();
                WindowStreams.SetAudioCodecs(id, info.AudioCodecs);
                if (info.Documents == true) _documents[id] = true;
                if (info is { ScreenWidth: > 0 and <= 8192, ScreenHeight: > 0 and <= 8192 })
                    WindowStreams.SetScreen(id, info.ScreenWidth.Value, info.ScreenHeight.Value);
                if (Allows(id, Access.Wake)) { WakeRelays.Set(id, info.WakeRelay); PublishWake(); }
                return;
            case MessageTypes.MediaChannel:
                if (CanUseMedia(id)) await SendAsync(id, msg.Type, MediaChannels.Issue(id, gen.ToString()));
                return;
            case "player.request":
                if (!Allows(id, Access.Library) || !Guid.TryParseExact(msg.Id, "N", out _)) return;
                var reply = await _library.QueryAsync(id, msg.Payload, operation => _online.TryGetValue(id, out var active)
                    && active == gen && (operation == "take" ? CanTakePlayback(id) : Allows(id, Access.Library)));
                if (_online.TryGetValue(id, out var same) && same == gen)
                    await SendAsync(id, "player.reply", new { request = msg.Id, reply });
                return;
            case "pc.view":
                if (!Allows(id, Access.Remote)) return;
                break;
            case MessageTypes.StreamControl:
                if ((Sharing(id) && Allows(id, Access.Stream)) || Allows(id, Access.Remote)) WindowStreams.Control(id, msg.ReadRequired<StreamControlPayload>());
                return;
            case MessageTypes.FolderList:
                if (Allows(id, Access.Folders)) { var list = msg.ReadRequired<FolderListPayload>(); await SendAsync(id, MessageTypes.FolderListing, Shared.List(list.RequestId, list.Path)); }
                return;
            case MessageTypes.FileFetch:
                if (Allows(id, Access.Folders) && Shared.ResolveFile(msg.ReadRequired<FileFetchPayload>().Path) is { } path)
                {
                    foreach (var expired in _downloads.Where(x => x.Value.Until <= DateTime.UtcNow)) _downloads.TryRemove(expired.Key, out _);
                    if (_downloads.Count >= 128) return;
                    var token = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
                    _downloads[token] = (id, path, DateTime.UtcNow.AddMinutes(10));
                    await SendAsync(id, MessageTypes.FileOffer, new FileOfferPayload(Guid.NewGuid().ToString("N"), Path.GetFileName(path), new FileInfo(path).Length, LocalFiles.MimeFor(path), token));
                }
                return;
            case MessageTypes.PcControl:
                var action = msg.ReadRequired<PcControlPayload>().Action;
                if (action == PcControlActions.State && Allows(id, Access.Audio)) break;
                if (!Allows(id, PcControlActions.Needs(action))) return;
                break;
            case MessageTypes.DeviceSound:
                if (!Allows(id, Access.Audio)) return;
                break;
            case MessageTypes.TimelineClear:
                if (!Sharing(id) || !Allows(id, Access.History)) return;
                break;
            case MessageTypes.DeviceMotion:
                if (!Options.Nearby || !Sharing(id)) return;
                break;
            default:
                if (!Sharing(id)) return;
                break;
        }
        if (MessageReceived is { } handlers)
            foreach (Func<string,Envelope,Task> handler in handlers.GetInvocationList()) await handler(id, msg);
    }

    public Task<bool> SendAsync<T>(string id, string type, T payload)
    {
        var allowed = type switch
        {
            MessageTypes.Timeline => Sharing(id) && Allows(id, Access.History),
            MessageTypes.MediaChannel => CanUseMedia(id),
            MessageTypes.DeviceSound => Allows(id, Access.Audio),
            "player.reply" => Allows(id, Access.Library),
            "pc.views" or "pc.view.preview" => Allows(id, Access.Remote),
            MessageTypes.PcState => CanUseMedia(id) || Allows(id, Access.Power),
            MessageTypes.HostEndpoints => Allows(id, Access.Wake),
            MessageTypes.FileOffer or MessageTypes.FolderListing => Allows(id, Access.Folders),
            MessageTypes.HotspotOpen => Allows(id, Access.Hotspot),
            _ => Sharing(id)
        };
        if (!allowed || !IsConnected(id)) return Task.FromResult(false);
        if (payload is HandoffDeliverPayload { Activity.File: { } file } && Files.Resolve(file.FileId) != null)
            _mediaLeases[(id, file.FileId)] = DateTime.UtcNow.AddHours(6);
        return _link.SendAsync(id, Envelope.Create(type, Identity.HostId, payload));
    }

    public void Dispose()
    {
        _link.Receive = null;
        _link.Stream = null;
        _link.Disconnected = null;
        _link.Browser = null;
        _link.ResolveFile = null;
        _link.Document = null;
        Documents.Dispose();
        _discovery.Dispose();
        Sound.Dispose();
        DeviceSounds.Dispose();
        WindowStreams.Dispose();
        Away.Dispose();
        MediaChannels.Dispose();
    }

    public async Task<bool> SendWhenConnectedAsync<T>(string deviceId, string type, T payload, TimeSpan? wait = null)
    {
        if (await SendAsync(deviceId, type, payload))
        {
            return true;
        }

        var connected = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        void OnChange(string id, bool isConnected)
        {
            if (id == deviceId && isConnected)
            {
                connected.TrySetResult();
            }
        }

        DeviceConnectionChanged += OnChange;
        try
        {
            if (IsConnected(deviceId) || await Task.WhenAny(connected.Task, Task.Delay(wait ?? TimeSpan.FromSeconds(10))) == connected.Task)
            {
                return await SendAsync(deviceId, type, payload);
            }

            return false;
        }
        finally
        {
            DeviceConnectionChanged -= OnChange;
        }
    }

    public static IReadOnlyList<WakeTarget> WakeTargets()
    {
        try
        {
            return NetworkInterface.GetAllNetworkInterfaces()
                .Where(network => network.OperationalStatus == OperationalStatus.Up
                    && network.NetworkInterfaceType is NetworkInterfaceType.Ethernet or NetworkInterfaceType.Wireless80211
                    && network.GetPhysicalAddress().GetAddressBytes().Length == 6
                    && network.GetIPProperties().GatewayAddresses.Any(gateway => gateway.Address.AddressFamily == AddressFamily.InterNetwork))
                .OrderBy(network => network.NetworkInterfaceType == NetworkInterfaceType.Ethernet ? 0 : 1)
                .SelectMany(network => network.GetIPProperties().UnicastAddresses
                    .Where(unicast => unicast.Address.AddressFamily == AddressFamily.InterNetwork && !Pairly.Server.Networking.EndpointEnumerator.IsTailscale(unicast.Address))
                    .Select(unicast => new WakeTarget(
                        string.Join(':', network.GetPhysicalAddress().GetAddressBytes().Select(part => part.ToString("X2"))),
                        Broadcast(unicast.Address, unicast.IPv4Mask).ToString())))
                .Distinct()
                .ToArray();
        }
        catch (NetworkInformationException)
        {
            return Array.Empty<WakeTarget>();
        }
    }

    public static IPAddress Broadcast(IPAddress address, IPAddress mask)
    {
        var bytes = address.GetAddressBytes();
        var maskBytes = mask.GetAddressBytes();
        return new IPAddress(bytes.Select((part, index) => (byte)(part | ~maskBytes[index])).ToArray());
    }

}
