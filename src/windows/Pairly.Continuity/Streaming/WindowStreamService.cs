using KeyAction = Pairly.Continuity.MediaEngine.KeyAction;
using ControlMessages = Pairly.Continuity.MediaEngine.ControlMessages;
using TouchAction = Pairly.Continuity.MediaEngine.TouchAction;
using NavigationTarget = Pairly.Continuity.MediaEngine.NavigationTarget;
using Pairly.Server.Streaming;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.Json;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Streaming;

/// <summary>
/// Streams a PC window to a phone, and plays the phone's touches, trackpad and typing back into it.
///
/// Built to start instantly: the frames go over the phone's already-open media channel, and the
/// GPU converter and hardware encoder are kept warm per phone and orientation, so starting a
/// stream is just "start capturing and ask for a keyframe". The output always has the phone's
/// shape, so the window fills the phone screen, and it can be resized to that shape too.
/// </summary>
public sealed class WindowStreamService : IDisposable
{
    public const int MaxLongEdge = 1920;

    /// <summary>Tablets (screens wider than a phone's, under 1.8:1) get their full resolution, up to this.</summary>
    public const int MaxTabletLongEdge = 2560;
    private static readonly TimeSpan MinFrameInterval = TimeSpan.FromMilliseconds(15);

    private readonly MediaChannelHub _channels;
    private readonly DiagnosticsLog _diagnostics;
    private readonly HandoffTimeline _timeline;
    private readonly ConcurrentDictionary<string, Session> _sessions = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<(string Device, int Width, int Height), Pipeline> _pipelines = new();
    private readonly ConcurrentDictionary<string, (int Width, int Height)> _screens = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, byte> _opusDevices = new(StringComparer.Ordinal);
    private readonly object _gpuGate = new();
    private Gpu? _gpu;

    public WindowStreamService(MediaChannelHub channels, DiagnosticsLog diagnostics, HandoffTimeline timeline)
    {
        _channels = channels;
        _diagnostics = diagnostics;
        _timeline = timeline;
        channels.RecordReceived += OnRecord;
        channels.KeyframeNeeded += deviceId =>
        {
            if (_sessions.TryGetValue(deviceId, out var session))
            {
                session.RequestKeyframe();
                session.FellBehind();
            }
        };
        channels.RoundTrip += (deviceId, time) =>
        {
            if (_sessions.TryGetValue(deviceId, out var session))
            {
                session.MeasuredRoundTrip(time);
            }
        };
        channels.ChannelChanged += (deviceId, open) =>
        {
            if (!_sessions.TryGetValue(deviceId, out var session)) return;
            if (open) session.ResumeIfAsked();
            else session.Pause();
        };
    }

    /// <summary>How long a stream waits for a phone whose connection dropped, for example between Wi-Fi and mobile data.</summary>
    public static readonly TimeSpan ResumeWithin = TimeSpan.FromSeconds(60);

    /// <summary>Whether the phone may still see the desktop (true) or a window (false). Asked again when it comes back.</summary>
    internal Func<string, bool, bool>? Allowed { get; set; }

    /// <summary>A phone uses the PC through a stream, see <see cref="StreamUse"/>. Any thread.</summary>
    public event Action<string>? Used;

    /// <summary>A stream to a phone (device id) started (true) or ended (false), with the window's title. Any thread.</summary>
    public event Action<string, string, bool>? SessionChanged;

    private readonly object _mutedGate = new();

    /// <summary>
    /// Where apps turned down for a stream are noted (with their volume), so that after a crash
    /// the next start gives them their sound back. Set by the host.
    /// </summary>
    public string? MutedAppsPath { get; set; }

    /// <summary>Notes (volume) or forgets (null) an app turned down while its sound plays on a phone.</summary>
    private void RememberMuted(string process, double? volume)
    {
        if (MutedAppsPath is null)
        {
            return;
        }

        lock (_mutedGate)
        {
            try
            {
                var muted = File.Exists(MutedAppsPath)
                    ? JsonSerializer.Deserialize<Dictionary<string, double>>(File.ReadAllText(MutedAppsPath)) ?? []
                    : [];
                if (volume is null)
                {
                    muted.Remove(process);
                }
                else
                {
                    muted[process] = volume.Value;
                }

                File.WriteAllText(MutedAppsPath, JsonSerializer.Serialize(muted));
            }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
            {
                // Only the crash case needs it.
            }
        }
    }

    /// <summary>Gives apps a stream left turned down (Pairly stopped mid-stream) their sound back.</summary>
    public void RestoreMutedApps()
    {
        if (MutedAppsPath is null || !File.Exists(MutedAppsPath))
        {
            return;
        }

        try
        {
            foreach (var (process, volume) in JsonSerializer.Deserialize<Dictionary<string, double>>(File.ReadAllText(MutedAppsPath)) ?? [])
            {
                if (AppVolume.Get(process) == 0) AppVolume.Set(process, volume);
            }

            File.Delete(MutedAppsPath);
        }
        catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
        {
        }
    }

    /// <summary>Send the window's sound along with its picture; read when each stream starts.</summary>
    public bool PlayOnBoth { get; set; }
    internal Func<string, bool>? AudioAllowed { get; set; }
    public bool StreamAudio { get; set; } = true;

    /// <summary>How much bandwidth streams may use; read when each stream starts.</summary>
    public StreamQuality Quality { get; set; } = StreamQuality.Auto;

    /// <summary>Resize streamed windows to the phone's shape (restored afterwards).</summary>
    public bool FitToPhone { get; set; } = true;

    /// <summary>Keep the PC awake and unlocked while a phone is controlling it.</summary>
    public bool KeepAwakeWhileStreaming { get; set; } = true;

    public bool IsStreaming => !_sessions.IsEmpty;

    /// <summary>A phone is about to click, touch or type.</summary>
    public event Action? InputArrived;

    /// <summary>Whether a window is streamed to this phone (it then takes the phone's input).</summary>
    public bool IsStreamingTo(string deviceId) => _sessions.ContainsKey(deviceId);

    /// <summary>Opus away from home, when the phone plays it; on the home Wi-Fi PCM costs the phone less.</summary>
    public bool SendsOpus(string deviceId) => _opusDevices.ContainsKey(deviceId) && _channels.IsRemote(deviceId);

    /// <summary>Whether the phone said it plays Opus; older phones only get PCM.</summary>
    public void SetAudioCodecs(string deviceId, IReadOnlyList<string>? codecs)
    {
        if (codecs?.Contains(OpusAudio.Codec) == true)
        {
            _opusDevices[deviceId] = 0;
        }
        else
        {
            _opusDevices.TryRemove(deviceId, out _);
        }
    }

    /// <summary>
    /// The phone's screen in its natural orientation. Warms up a landscape pipeline in the
    /// background so the first stream starts as fast as later ones.
    /// </summary>
    public void SetScreen(string deviceId, int width, int height)
    {
        if (width <= 0 || height <= 0)
        {
            return;
        }

        _screens[deviceId] = (Math.Min(width, height), Math.Max(width, height));
        var (w, h) = OutputSize(_screens[deviceId], landscape: true);
        _ = Task.Run(() =>
        {
            try
            {
                GetPipeline(deviceId, w, h);
            }
            catch (Exception ex)
            {
                _diagnostics.Record(DiagnosticsCategory.Stream, "prewarm.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            }
        });
    }

    /// <summary>
    /// Starts streaming <paramref name="window"/> to a phone at once and returns what the viewer
    /// needs to know. The phone gets the frames on its media channel. <paramref name="sentHere"/>: by
    /// someone at the PC, not asked for by the phone.
    /// </summary>
    public StreamOffer Start(string deviceId, IntPtr window, string title, string sessionId, bool sentHere = false)
    {
        if (window == IntPtr.Zero) throw new ArgumentException("Missing window", nameof(window));
        return StartView(deviceId, window, title, sessionId, sentHere: sentHere);
    }

    /// <summary>Instead of a monitor's number: all of them in one picture.</summary>
    internal const int AllMonitors = -1;

    // Only the separately authorized desktop request can select the monitor.
    internal StreamOffer StartDesktop(string deviceId, string sessionId, int monitor = 0) =>
        StartView(deviceId, IntPtr.Zero, "Desktop", sessionId, monitor);

    private StreamOffer StartView(string deviceId, IntPtr window, string title, string sessionId, int monitor = 0, bool sentHere = false)
    {
        if (!_channels.IsOpen(deviceId))
        {
            throw new InvalidOperationException("The phone's media channel is not open.");
        }

        if (_sessions.TryRemove(deviceId, out var previous))
        {
            previous.Stop("replaced by a new stream", notify: false);
        }

        if (window != IntPtr.Zero) DesktopWindows.EnsureRestored(window);
        var (_, _, windowWidth, windowHeight) = ViewBounds(window, monitor);
        var landscape = windowWidth >= windowHeight;
        var (width, height) = _screens.TryGetValue(deviceId, out var screen)
            ? OutputSize(screen, landscape)
            : OutputSize(windowWidth, windowHeight);
        var session = new Session(this, deviceId, sessionId, window, title, width, height, monitor, new StreamUse(sentHere, _channels.IsRemote(deviceId), Environment.TickCount64));
        _sessions[deviceId] = session;
        _ = Task.Run(session.Start);
        return new StreamOffer(sessionId, width, height, title, StreamKinds.Window);
    }

    /// <summary>A session-level command from the viewer: stop, return, fit, unfit.</summary>
    public void Control(string deviceId, StreamControlPayload control)
    {
        if (control.Action == StreamActions.FirstFrame)
        {
            _timeline.Mark(control.SessionId, "viewer first frame", control.ElapsedMs);
            return;
        }

        if (!_sessions.TryGetValue(deviceId, out var session) || session.SessionId != control.SessionId)
        {
            // Too late to continue: the viewer shouldn't wait for it.
            if (control.Action == StreamActions.Resume) SendEnd(deviceId, control.SessionId, "the stream is over");
            return;
        }

        switch (control.Action)
        {
            case "auto": session.SetQuality(StreamQuality.Auto); break;
            case "quality": session.SetQuality(StreamQuality.High); break;
            case "performance": session.SetQuality(StreamQuality.Performance); break;
            case "dataSaver": session.SetQuality(StreamQuality.DataSaver); break;
            case StreamActions.Resume:
                session.Resume();
                break;
            case StreamActions.Stop:
                session.Stop("the phone closed the stream");
                break;
            case StreamActions.Return:
                session.Stop("continued on the PC", bringToFront: true);
                break;
            case StreamActions.Fit:
                session.SetFit(true);
                break;
            case StreamActions.Unfit:
                session.SetFit(false);
                break;
        }
    }

    private static (int Left, int Top, int Width, int Height) ViewBounds(IntPtr window, int monitor)
    {
        if (window != IntPtr.Zero) return DesktopWindows.Bounds(window);
        if (monitor == AllMonitors) return FrameMap.Around(DesktopWindows.Monitors().Select(item => (item.Left, item.Top, item.Width, item.Height)));
        var (_, left, top, width, height) = MonitorAt(monitor);
        return (left, top, width, height);
    }

    /// <summary>A monitor by its place in <see cref="DesktopWindows.Monitors"/>; the main one when it is gone.</summary>
    private static (IntPtr Monitor, int Left, int Top, int Width, int Height) MonitorAt(int index) =>
        index > 0 && DesktopWindows.Monitors() is var all && index < all.Count ? all[index] : DesktopWindows.MonitorOf(IntPtr.Zero);

    internal void Stop(string deviceId)
    {
        if (_sessions.TryGetValue(deviceId, out var session)) session.Stop("Sharing stopped");
    }

    /// <summary>The phone lost its connection: nothing it held stays pressed, and the stream waits for it.</summary>
    internal void Pause(string deviceId)
    {
        if (_sessions.TryGetValue(deviceId, out var session)) session.Pause();
    }

    /// <summary><paramref name="code"/> tells the phone why, when it is something to explain.</summary>
    public void StopAll(string reason = "stopped on the PC", string? code = null)
    {
        foreach (var session in _sessions.Values)
        {
            session.Stop(reason, code: code);
        }
    }

    private void SendEnd(string deviceId, string sessionId, string reason, string? code = null) =>
        _channels.Send(deviceId, StreamChannel.Meta, StreamRecordFlags.None, 0, JsonSerializer.SerializeToUtf8Bytes(new { type = "end", session = sessionId, reason, code }));

    public void Dispose()
    {
        StopAll();
        foreach (var pipeline in _pipelines.Values)
        {
            pipeline.Dispose();
        }

        _gpu?.Dispose();
    }

    /// <summary>Scales a window into at most 1920x1080 keeping its shape, with even dimensions.</summary>
    public static (int Width, int Height) OutputSize(int width, int height)
    {
        width = Math.Max(width, 64);
        height = Math.Max(height, 64);
        var scale = Math.Min(1.0, Math.Min((double)MaxLongEdge / width, 1080.0 / height));
        return (Math.Max(64, (int)(width * scale) & ~1), Math.Max(64, (int)(height * scale) & ~1));
    }

    /// <summary>
    /// The phone's screen (natural orientation), turned and capped at 1920 on the long edge; a
    /// tablet's at 2560, since its screen is large enough to show the difference.
    /// </summary>
    public static (int Width, int Height) OutputSize((int Width, int Height) screen, bool landscape)
    {
        var shortEdge = Math.Min(screen.Width, screen.Height);
        var longEdge = Math.Max(screen.Width, screen.Height);
        var tablet = (double)longEdge / Math.Max(1, shortEdge) < 1.8;
        var scale = Math.Min(1.0, (double)(tablet ? MaxTabletLongEdge : MaxLongEdge) / longEdge);
        var s = Math.Max(64, (int)(shortEdge * scale) & ~1);
        var l = Math.Max(64, (int)(longEdge * scale) & ~1);
        return landscape ? (l, s) : (s, l);
    }

    private Gpu SharedGpu()
    {
        lock (_gpuGate)
        {
            return _gpu ??= Gpu.Create();
        }
    }

    private Pipeline GetPipeline(string deviceId, int width, int height) =>
        _pipelines.GetOrAdd((deviceId, width, height), key =>
        {
            var started = Stopwatch.StartNew();
            var pipeline = new Pipeline(SharedGpu(), key.Width, key.Height);
            _diagnostics.Record(DiagnosticsCategory.Stream, "pipeline.ready",
                $"{key.Width}x{key.Height} via {pipeline.Encoder.Name} in {started.ElapsedMilliseconds} ms", deviceId);
            return pipeline;
        });

    private void OnRecord(string deviceId, StreamRecordHeader header, byte[] payload)
    {
        if (header.Channel == StreamChannel.Control && _sessions.TryGetValue(deviceId, out var session))
        {
            try
            {
                var message = ControlMessages.Decode(payload);
                if (message.IsInput)
                {
                    if (session.Use.Controlled(Environment.TickCount64, (long)PresenceMonitor.IdleTime().TotalMilliseconds)) Used?.Invoke(deviceId);
                    InputArrived?.Invoke();
                }
                session.HandleInput(message);
            }
            catch (Exception ex) when (ex is InvalidDataException or ArgumentException or IndexOutOfRangeException or ArgumentOutOfRangeException)
            {
                _diagnostics.Record(DiagnosticsCategory.Stream, "input.bad", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            }
        }
    }

    /// <summary>A warm converter and encoder for one output size. Frames go to its current session.</summary>
    private sealed class Pipeline : IDisposable
    {
        public Pipeline(Gpu gpu, int width, int height)
        {
            Converter = new Nv12Converter(gpu, width, height);
            Encoder = H264Encoder.Create(gpu, width, height);
            Encoder.FrameEncoded += frame => Sink?.OnEncoded(frame);
        }

        public Nv12Converter Converter { get; }
        public H264Encoder Encoder { get; }
        public volatile Session? Sink;

        /// <summary>SPS/PPS from the last keyframe that carried them; re-sent before later keyframes.</summary>
        public byte[]? CodecConfig { get; set; }

        public void Dispose()
        {
            Encoder.Dispose();
            Converter.Dispose();
        }
    }

    private sealed class Session(WindowStreamService owner, string deviceId, string sessionId, IntPtr window, string title, int width, int height, int monitor, StreamUse use)
    {
        private readonly object _gate = new();
        private readonly Stopwatch _clock = Stopwatch.StartNew();
        private readonly TouchInjector _touch = new();
        private Pipeline? _pipeline;
        private IPictureSource? _capture;
        private AudioLoopback? _audio;
        private OpusAudioEncoder? _opus;
        private KeepAwake? _keepAwake;
        private Timer? _idleRefresh;
        private Vortice.Direct3D11.ID3D11Texture2D? _lastNv12;
        private TimeSpan _lastFrame = TimeSpan.FromDays(-1);
        private bool Desktop => window == IntPtr.Zero;
        private bool _mutedDesktop;
        private (int Width, int Height) _content = (width, height);
        private Within _reach;
        private TimeSpan _reachSaid;
        private byte[]? _savedPlacement;
        private bool _keyframeSent;
        private volatile bool _hidden;
        private volatile bool _paused;
        private bool _resumeAsked, _sendsOpus;
        private Timer? _giveUp;
        private StreamQuality _quality = owner.Quality;
        private int _width = width, _height = height;
        private (int Width, int Height) _full = (width, height);
        private TimeSpan _lastProbe;
        private string? _mutedProcess;
        private double? _restoreVolume;
        private static readonly TimeSpan ProbeInterval = TimeSpan.FromSeconds(2);
        private int _stopped;
        private BitrateLadder _bitrate = new(owner.Quality, owner._channels.IsRemote(deviceId), DateTimeOffset.UtcNow);

        public string SessionId { get; } = sessionId;
        public StreamUse Use { get; } = use;

        public void SetQuality(StreamQuality quality)
        {
            lock (_gate)
            {
                if (_stopped != 0) return;
                _quality = quality;
                _bitrate = new(quality, owner._channels.IsRemote(deviceId), DateTimeOffset.UtcNow);
                _pipeline?.Encoder.SetBitrate(_bitrate.Bitrate);
                Resize(_full);
            }
        }

        public void Start()
        {
            lock (_gate)
            {
                if (_stopped != 0) return;
                StartLocked();
            }
        }

        private void StartLocked()
        {
            try
            {
                if (!Desktop) DesktopWindows.BringToFront(window);
                if (owner.FitToPhone)
                {
                    SetFit(true, restart: false);
                }

                StartCapture();
                SendMeta(new { type = "format", session = SessionId, width = _width, height = _height, title });

                if (owner.KeepAwakeWhileStreaming)
                {
                    _keepAwake = new KeepAwake("Pairly is streaming a window to your phone.");
                }

                // A still window sends no frames of its own; repeat the last one, often at first
                // so a late viewer never waits.
                _idleRefresh = new Timer(_ => RepeatLastFrame(), null, 100, 100);
                owner._timeline.Mark(SessionId, "stream started");
                owner.SessionChanged?.Invoke(deviceId, title, true);
                if (Use.Started()) owner.Used?.Invoke(deviceId);
                if (owner.StreamAudio && owner.AudioAllowed?.Invoke(deviceId) == true)
                {
                    StartAudio();
                }
            }
            catch (Exception ex)
            {
                owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.start.failed", ex.ToString(), deviceId, DiagnosticsSeverity.Error);
                Stop("the stream could not start");
            }
        }

        private void StartCapture()
        {
            lock (_gate)
            {
                if (_stopped != 0) return;
                _lastNv12 = null;
                _capture?.Dispose();
                _pipeline = owner.GetPipeline(deviceId, _width, _height);
                _pipeline.Sink = this;
                _pipeline.Encoder.SetBitrate(_bitrate.Bitrate);
                _keyframeSent = false;
                _pipeline.Encoder.RequestKeyframe();

                // A monitor crop can expose another app that covers the selected window.
                _capture = !Desktop ? new WindowCapture(owner.SharedGpu(), window)
                    : monitor == AllMonitors ? new DesktopCapture(owner.SharedGpu(), DesktopWindows.Monitors())
                    : WindowCapture.ForMonitor(owner.SharedGpu(), MonitorAt(monitor).Monitor);
                _capture.Closed += () => Stop("the capture target was closed");

                _capture.FrameArrived += OnFrame;
                _capture.FrameFailed += ex => owner._diagnostics.Record(DiagnosticsCategory.Stream, "frame.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
                _capture.Start();
            }
        }

        private void StartAudio()
        {
            try
            {
                OpenAudio();

                // The sound continues on the phone only. The capture takes the app's audio before
                // the mixer's volume, so turning the app down here doesn't quiet the phone.
                if (Desktop && !owner.PlayOnBoth && AppVolume.Muted() == false)
                {
                    _mutedDesktop = true;
                    AppVolume.SetMuted(true);
                }
                else if (!Desktop && !owner.PlayOnBoth && DesktopWindows.Describe(window)?.ProcessName is { } process && AppVolume.Get(process) is > 0)
                {
                    _mutedProcess = process;
                    _restoreVolume = AppVolume.Get(process);
                    owner.RememberMuted(process, _restoreVolume);
                    AppVolume.Set(process, 0);
                }
            }
            catch (Exception ex)
            {
                // Video without sound still beats nothing.
                owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.audio.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            }
        }

        private void OpenAudio()
        {
            _audio = Desktop ? AudioLoopback.AllExcept(Environment.ProcessId) : AudioLoopback.ForWindow(window);

            // Opus away from home, when the phone plays it: a tenth of the PCM's bitrate for the
            // same sound. On the home Wi-Fi, PCM costs the phone less (see OpusAudio).
            _sendsOpus = owner.SendsOpus(deviceId);
            var opus = _sendsOpus ? new OpusAudioEncoder() : null;
            _opus = opus;
            _audio.Captured += (pcm, count) =>
            {
                var at = (long)_clock.Elapsed.TotalMicroseconds;
                if (opus is null)
                {
                    owner._channels.Send(deviceId, StreamChannel.Audio, StreamRecordFlags.None, at, pcm[..count]);
                }
                else
                {
                    opus.Encode(pcm.AsSpan(0, count), packet => owner._channels.Send(deviceId, StreamChannel.Audio, StreamRecordFlags.Opus, at, packet));
                }
            };
            _audio.Start();
            owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.audio", opus is null ? "pcm" : $"opus {OpusAudio.Bitrate / 1000} kbit/s", deviceId);
        }

        /// <summary>The phone is out of reach. Its fingers and buttons are let go at once; the picture waits for it.</summary>
        public void Pause()
        {
            _touch.ReleaseAll();
            InputInjector.ReleaseAll();
            lock (_gate)
            {
                if (_stopped != 0 || _paused) return;
                _paused = true;
                _resumeAsked = false;
                _giveUp = new Timer(_ => Stop("the phone did not come back"), null, ResumeWithin, Timeout.InfiniteTimeSpan);
            }

            owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.paused", title, deviceId);
        }

        /// <summary>The phone is back and its viewer is still open.</summary>
        public void Resume()
        {
            if (owner.Allowed?.Invoke(deviceId, Desktop) == false)
            {
                Stop("no longer allowed");
                return;
            }

            lock (_gate)
            {
                if (_stopped != 0) return;
                if (!owner._channels.IsOpen(deviceId))
                {
                    _resumeAsked = true;
                    return;
                }

                _paused = _resumeAsked = false;
                _giveUp?.Dispose();
                _giveUp = null;
                // It may have changed from Wi-Fi to mobile data meanwhile.
                _bitrate = new(_quality, owner._channels.IsRemote(deviceId), DateTimeOffset.UtcNow);
                _pipeline?.Encoder.SetBitrate(_bitrate.Bitrate);
                if (_audio is not null && _sendsOpus != owner.SendsOpus(deviceId))
                {
                    _audio.Dispose();
                    _opus?.Dispose();
                    try { OpenAudio(); }
                    catch (Exception ex) { owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.audio.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning); }
                }

                Resize(_full);
                SendMeta(new { type = "format", session = SessionId, width = _width, height = _height, title });
                _keyframeSent = false;
                _lastFrame = TimeSpan.FromDays(-1);
                RequestKeyframe();
            }

            owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.resumed", title, deviceId);
            if (Use.Resumed(owner._channels.IsRemote(deviceId))) owner.Used?.Invoke(deviceId);
        }

        /// <summary>The viewer's wish can arrive before its channel does.</summary>
        public void ResumeIfAsked()
        {
            if (_resumeAsked) Resume();
        }

        public void RequestKeyframe() => _pipeline?.Encoder.RequestKeyframe();

        private void SetHidden(bool hidden)
        {
            if (_hidden == hidden)
            {
                return;
            }

            _hidden = hidden;
            owner._diagnostics.Record(DiagnosticsCategory.Stream, hidden ? "viewer.hidden" : "viewer.shown", title, deviceId);
            if (!hidden)
            {
                // The next idle tick resends the latest picture, as a keyframe the decoder can start from.
                _lastFrame = TimeSpan.FromDays(-1);
                RequestKeyframe();
            }
        }

        /// <summary>The phone couldn't keep up and video was dropped: use less.</summary>
        public void FellBehind()
        {
            lock (_gate)
            {
                if (_bitrate.Dropped(DateTimeOffset.UtcNow) is { } lower)
                {
                    _pipeline?.Encoder.SetBitrate(lower);
                    owner._diagnostics.Record(DiagnosticsCategory.Stream, "bitrate.down", $"{lower / 1_000_000.0:0.#} Mbps", deviceId);
                    Resize(_full);
                }
            }
        }

        /// <summary>A slow echo means the link is filling up: step down before frames have to be dropped.</summary>
        public void MeasuredRoundTrip(TimeSpan time)
        {
            bool congested;
            lock (_gate)
            {
                congested = _bitrate.Congested(time, DateTimeOffset.UtcNow);
            }

            if (congested)
            {
                FellBehind();
            }
        }

        /// <summary>After a while without drops, try more again; probe the link every couple of seconds.</summary>
        private void AdaptBitrate()
        {
            var now = _clock.Elapsed;
            if (now - _lastProbe > ProbeInterval)
            {
                _lastProbe = now;
                owner._channels.Probe(deviceId);
            }

            lock (_gate)
            {
                if (_bitrate.Tick(DateTimeOffset.UtcNow) is { } higher)
                {
                    _pipeline?.Encoder.SetBitrate(higher);
                    owner._diagnostics.Record(DiagnosticsCategory.Stream, "bitrate.up", $"{higher / 1_000_000.0:0.#} Mbps", deviceId);
                    Resize(_full);
                }
            }
        }

        /// <summary>Resizes the window to the phone's shape (remembering where it was), or puts it back.</summary>
        public void SetFit(bool fit, bool restart = true)
        {
            if (Desktop) return;
            // A window with a fixed size (a dialog, Calculator-style tools) keeps its layout when it is
            // stretched, so its content would end up tiny in a corner. It is shown as it is instead.
            if (fit && _savedPlacement is null && !DesktopWindows.IsFullscreen(window) && DesktopWindows.CanResize(window))
            {
                _savedPlacement = DesktopWindows.SavePlacement(window);
                var target = DesktopWindows.FitRect(DesktopWindows.WorkAreaOf(window), (double)_width / _height);
                DesktopWindows.MoveTo(window, target);
            }
            else if (!fit && _savedPlacement is { } saved)
            {
                DesktopWindows.RestorePlacement(window, saved);
                _savedPlacement = null;
            }
            else
            {
                return;
            }

            if (restart && Volatile.Read(ref _stopped) == 0)
            {
                // The window may now be on screen where it was not; pick the right capture again.
                StartCapture();
            }
        }

        private void OnFrame(Vortice.Direct3D11.ID3D11Texture2D texture, int sourceWidth, int sourceHeight)
        {
            var now = _clock.Elapsed;
            var pipeline = _pipeline;
            if (now - _lastFrame < MinFrameInterval || pipeline is null || Volatile.Read(ref _stopped) != 0)
            {
                return;
            }

            _lastFrame = now;
            try
            {
                _content = (sourceWidth, sourceHeight);
                var nv12 = pipeline.Converter.Convert(texture, sourceWidth, sourceHeight);
                _lastNv12 = nv12;

                // Hidden on the phone: keep the latest picture for its return, but encode and send
                // nothing, so its Wi-Fi radio can rest. Audio carries on.
                if (!_hidden && !_paused)
                {
                    pipeline.Encoder.TryEncode(nv12, (long)now.TotalMicroseconds);
                }
            }
            catch (Exception ex)
            {
                owner._diagnostics.Record(DiagnosticsCategory.Stream, "frame.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            }
        }

        /// <summary>Where the phone's clicks don't arrive, and why, so that it can go through Pairly Remote.</summary>
        private void TellReach()
        {
            if (!Desktop || Environment.IsPrivilegedProcess || Volatile.Read(ref _stopped) != 0) return;
            var now = AwayCover.Reach();
            // Said again now and then: a viewer that is still opening misses the first.
            if (now == _reach && (now == Within.Reach || _clock.Elapsed - _reachSaid < TimeSpan.FromSeconds(1))) return;
            (_reach, _reachSaid) = (now, _clock.Elapsed);
            SendMeta(new { type = "reach", session = SessionId, reach = now switch { Within.Administrator => "admin", Within.Question => "prompt", Within.LockScreen => "locked", _ => "" } });
        }

        private void RepeatLastFrame()
        {
            AdaptBitrate();
            TellReach();
            var now = _clock.Elapsed;
            var interval = now < TimeSpan.FromSeconds(2) ? TimeSpan.FromMilliseconds(100) : TimeSpan.FromMilliseconds(500);
            if (_lastNv12 is not { } nv12 || _pipeline is not { } pipeline || now - _lastFrame < interval
                || _hidden || _paused || Volatile.Read(ref _stopped) != 0)
            {
                return;
            }

            _lastFrame = now;
            try
            {
                pipeline.Encoder.TryEncode(nv12, (long)now.TotalMicroseconds);
            }
            catch (Exception)
            {
            }
        }

        public void OnEncoded(EncodedFrame frame)
        {
            if (Volatile.Read(ref _stopped) != 0 || _pipeline is not { } pipeline)
            {
                return;
            }

            if (frame.IsKeyframe)
            {
                var (config, rest) = AnnexB.SplitParameterSets(frame.Data);
                if (config.Length > 0)
                {
                    pipeline.CodecConfig = H264Sps.DeclareNoReordering(config);
                }

                if (pipeline.CodecConfig is { } cached)
                {
                    owner._channels.Send(deviceId, StreamChannel.Video, StreamRecordFlags.CodecConfig, frame.PresentationTimeUs, cached);
                }

                owner._channels.Send(deviceId, StreamChannel.Video, StreamRecordFlags.Keyframe, frame.PresentationTimeUs, rest);
                if (!_keyframeSent)
                {
                    _keyframeSent = true;
                    owner._timeline.Mark(SessionId, "first keyframe sent");
                }

                return;
            }

            // A decoder cannot start on a delta frame.
            if (_keyframeSent)
            {
                owner._channels.Send(deviceId, StreamChannel.Video, StreamRecordFlags.None, frame.PresentationTimeUs, frame.Data);
            }
        }

        public void HandleInput(ControlMessage message)
        {
            if (Volatile.Read(ref _stopped) != 0)
            {
                return;
            }

            if (!Desktop && message is not (KeyframeRequestMessage or VisibilityMessage or RotateMessage)
                && !DesktopWindows.IsForeground(window))
            {
                if (message is TouchMessage { Action: TouchAction.Down } or MouseButtonMessage { Action: KeyAction.Down })
                    DesktopWindows.BringToFront(window);
                if (!DesktopWindows.IsForeground(window)) return;
            }
            var bounds = ViewBounds(window, monitor);
            (int X, int Y) ToScreen(int x, int y, int frameWidth, int frameHeight) =>
                FrameMap.ToScreen(x, y, frameWidth <= 0 ? _width : frameWidth, frameHeight <= 0 ? _height : frameHeight, _content, bounds);

            switch (message)
            {
                case TouchMessage touch:
                {
                    if (!Desktop && touch.Action == TouchAction.Down && !_touch.IsTouching)
                    {
                        DesktopWindows.BringToFront(window);
                    }

                    var (x, y) = ToScreen(touch.X, touch.Y, touch.FrameWidth, touch.FrameHeight);
                    _touch.Touch(touch.Action, touch.PointerId, x, y);
                    break;
                }

                case ScrollMessage scroll when scroll.FrameWidth <= 0:
                    InputInjector.ScrollAtCursor(scroll.Horizontal, scroll.Vertical);
                    break;
                case ScrollMessage scroll:
                {
                    var (x, y) = ToScreen(scroll.X, scroll.Y, scroll.FrameWidth, scroll.FrameHeight);
                    InputInjector.ScrollAt(x, y, scroll.Horizontal, scroll.Vertical);
                    break;
                }

                case MouseMoveMessage move:
                {
                    // Frame pixels to screen pixels, at the scale the window is shown.
                    var scale = Math.Max((double)_content.Width / _width, (double)_content.Height / _height) * ((double)bounds.Width / Math.Max(1, _content.Width));
                    InputInjector.MoveBy((int)Math.Round(move.Dx * scale), (int)Math.Round(move.Dy * scale), bounds);
                    break;
                }

                case MouseButtonMessage button:
                    if (!Desktop && button.Action == KeyAction.Down)
                    {
                        DesktopWindows.BringToFront(window);
                    }

                    InputInjector.Button(button.Button, button.Action == KeyAction.Down);
                    break;
                case KeyMessage { Action: KeyAction.Down } key:
                {
                    var vk = KeyMapWindows.VirtualKey(key.KeyCode);
                    if (vk != 0)
                    {
                        InputInjector.Chord(vk, KeyMapWindows.Modifiers(key.MetaState));
                    }

                    break;
                }

                case TextMessage text:
                    InputInjector.Text(text.Value);
                    break;
                case NavigateMessage { Target: NavigationTarget.Back }:
                    InputInjector.Chord(0xA6 /* VK_BROWSER_BACK */, []);
                    break;
                case KeyframeRequestMessage:
                    RequestKeyframe();
                    break;
                case VisibilityMessage visibility:
                    SetHidden(!visibility.Visible);
                    break;
                case RotateMessage rotate:
                    Rotate(rotate.Orientation == 1);
                    break;
            }
        }

        /// <summary>The phone turned: switch to the other output shape (and refit the window).</summary>
        private void Rotate(bool landscape)
        {
            if (!owner._screens.TryGetValue(deviceId, out var screen))
            {
                return;
            }

            Resize(OutputSize(screen, landscape));
        }

        /// <summary>Streams at a new frame size: turned, or scaled for the bitrate (the viewer is told first).</summary>
        private void Resize((int Width, int Height) full)
        {
            var (w, h) = _bitrate.Reduced ? BitrateLadder.Reduce(full) : full;
            if (w == _width && h == _height)
            {
                return;
            }

            // Only a turn changes the shape the window is fitted to; a smaller size keeps it.
            var turned = (w >= h) != (_width >= _height);
            _full = full;
            _width = w;
            _height = h;
            var wasFitted = _savedPlacement is not null;
            if (wasFitted && turned)
            {
                SetFit(false, restart: false);
                SetFit(true, restart: false);
            }

            SendMeta(new { type = "format", session = SessionId, width = _width, height = _height, title });
            StartCapture();
        }

        private void SendMeta(object meta) =>
            owner._channels.Send(deviceId, StreamChannel.Meta, StreamRecordFlags.None, 0, JsonSerializer.SerializeToUtf8Bytes(meta));

        public void Stop(string reason, bool bringToFront = false, bool notify = true, string? code = null)
        {
            if (Interlocked.Exchange(ref _stopped, 1) != 0)
            {
                return;
            }

            lock (_gate)
            {
                _idleRefresh?.Dispose();
                _capture?.Dispose();
                _audio?.Dispose();
                _opus?.Dispose();
                if (_mutedDesktop && AppVolume.Muted() == true) AppVolume.SetMuted(false);
                if (_mutedProcess is { } muted)
                {
                    // Back on the PC: its sound comes back at the level it had.
                    if (_restoreVolume is { } volume && AppVolume.Get(muted) == 0) AppVolume.Set(muted, volume);
                    owner.RememberMuted(muted, null);
                    _mutedProcess = null;
                }
                _giveUp?.Dispose();
                _touch.Dispose();
                InputInjector.ReleaseAll();
                _keepAwake?.Dispose();
                if (_pipeline is { } pipeline && ReferenceEquals(pipeline.Sink, this))
                {
                    pipeline.Sink = null;
                }
            }

            if (_savedPlacement is { } saved)
            {
                DesktopWindows.RestorePlacement(window, saved);
            }

            if (!Desktop && bringToFront)
            {
                DesktopWindows.BringToFront(window);
            }

            if (notify)
            {
                owner.SendEnd(deviceId, SessionId, reason, code);
            }

            owner._sessions.TryRemove(new KeyValuePair<string, Session>(deviceId, this));
            owner._diagnostics.Record(DiagnosticsCategory.Stream, "stream.stopped", $"{title}: {reason}", deviceId);
            owner.SessionChanged?.Invoke(deviceId, title, false);
        }
    }
}
