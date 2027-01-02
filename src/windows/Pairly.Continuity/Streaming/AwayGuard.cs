using System.Diagnostics;

namespace Pairly.Continuity.Streaming;

/// <summary>When the PC goes black and locks itself while a phone uses it.</summary>
public enum AwayScreen { WhenAway, Always, Never }

/// <summary>What keeps the PC to the phone: see <see cref="AwayCover"/>.</summary>
internal interface ICover
{
    void Say(string word);

    /// <summary>It ended, and why. Any thread, once.</summary>
    event Action<string>? Ended;
}

/// <summary>
/// When a stream counts as a phone using the PC, which covers and later locks it. One the phone asked for does at once. One that
/// someone at the PC sent does not: they sit right there, and their next key would lock them out. It does once the phone comes back
/// from outside after it was at home, as when they left with it, or controls the PC while nobody has used the PC itself for a minute.
/// Times are in milliseconds.
/// </summary>
internal sealed class StreamUse(bool sentHere, bool away, long now)
{
    // What the phone does moves the time of the last input too, a moment after it arrives.
    private const long Here = 60_000, Own = 500;
    private readonly object _gate = new();
    private bool _waits = sentHere;
    private long _used = now, _controlled = long.MinValue / 2;

    public bool Started() { lock (_gate) return !_waits; }

    public bool Resumed(bool awayNow)
    {
        lock (_gate)
        {
            if (awayNow && !away) _waits = false;
            return !_waits;
        }
    }

    /// <summary>Before the phone's input is passed on. True once, when this is what makes it count.</summary>
    public bool Controlled(long now, long idle)
    {
        lock (_gate)
        {
            if (!_waits) return false;
            if (now - idle > _controlled + Own) _used = Math.Max(_used, now - idle);
            _controlled = now;
            _waits = now - _used < Here;
            return !_waits;
        }
    }
}

/// <summary>
/// Covers the PC from the moment a phone that is away from home uses it until that is over, and then locks it. "Over" is a moment
/// after the last picture was closed, so that changing from one window to the next doesn't lock the PC in between.
/// </summary>
public sealed class AwayGuard : IDisposable
{
    internal static readonly TimeSpan AfterPicture = TimeSpan.FromSeconds(10), AfterInput = TimeSpan.FromSeconds(60), AfterLook = TimeSpan.FromSeconds(15);

    private readonly Func<string, bool> _isAway;
    private readonly Func<bool> _isStreaming;
    private readonly Func<ICover?> _open;
    private readonly TimeProvider _time;
    private readonly ITimer _timer;
    private readonly object _gate = new();
    private ICover? _cover;
    private DateTimeOffset _until;
    private long _typed;
    private bool _wasStreaming, _ending;

    internal AwayGuard(Func<string, bool> isAway, Func<bool> isStreaming, Func<ICover?>? open = null, TimeProvider? time = null)
    {
        _isAway = isAway;
        _isStreaming = isStreaming;
        _open = open ?? CoverProcess.Open;
        _time = time ?? TimeProvider.System;
        _timer = _time.CreateTimer(_ => Tick(), null, TimeSpan.FromSeconds(1), TimeSpan.FromSeconds(1));
    }

    public AwayScreen Mode { get; set; }

    public bool IsCovered { get { lock (_gate) return _cover is not null; } }

    /// <summary>It is over because someone used the PC itself (true), or because it got locked.</summary>
    public event Action<bool>? Interrupted;

    /// <summary>A phone shows or controls the PC.</summary>
    public void Used(string deviceId, TimeSpan? keep = null)
    {
        lock (_gate)
        {
            if (_cover is null)
            {
                if (Mode == AwayScreen.Never || (Mode == AwayScreen.WhenAway && !_isAway(deviceId)) || _open() is not { } cover) return;
                _cover = cover;
                _ending = false;
                cover.Ended += reason => OnEnded(cover, reason);
            }

            Keep(keep ?? AfterInput);
        }
    }

    /// <summary>Right before something from a phone is typed or clicked, so that it doesn't pass for someone at the PC.</summary>
    public void Typing()
    {
        lock (_gate)
        {
            if (_cover is null || _ending || Environment.TickCount64 - _typed < 200) return;
            _typed = Environment.TickCount64;
            _cover.Say(AwayCover.Phone);
        }
    }

    /// <summary>The phone still looks at the PC, which alone is no reason to cover it.</summary>
    public void Seen() { lock (_gate) if (_cover is not null) Keep(AfterLook); }

    private void Keep(TimeSpan time)
    {
        var until = _time.GetUtcNow() + time;
        if (until > _until) _until = until;
    }

    private void Tick()
    {
        lock (_gate)
        {
            if (_cover is null) return;
            var streaming = _isStreaming();
            if (_wasStreaming && !streaming) _until = _time.GetUtcNow() + AfterPicture;
            _wasStreaming = streaming;
            if (_ending) return;
            _ending = !streaming && _time.GetUtcNow() >= _until;
            _cover.Say(_ending ? AwayCover.Lock : AwayCover.Beat);
        }
    }

    private void OnEnded(ICover cover, string reason)
    {
        lock (_gate)
        {
            if (!ReferenceEquals(_cover, cover)) return;
            _cover = null;
            _wasStreaming = false;
            _until = default;
        }

        if (reason != AwayCover.End) Interrupted?.Invoke(reason == AwayCover.SaidLocal);
    }

    public void Dispose()
    {
        _timer.Dispose();
        lock (_gate)
        {
            // Pairly is being closed while the phone is away: the PC must not stay open.
            _cover?.Say(AwayCover.Lock);
            _cover = null;
        }
    }

    private sealed class CoverProcess : ICover
    {
        private readonly Process _process;

        private CoverProcess(Process process) => _process = process;

        public event Action<string>? Ended;

        public static ICover? Open()
        {
            if (Environment.ProcessPath is not { } program) return null;
            try
            {
                var process = Process.Start(new ProcessStartInfo(program, AwayCover.Argument) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true });
                if (process is null) return null;
                var cover = new CoverProcess(process);
                _ = cover.WaitAsync();
                return cover;
            }
            catch (System.ComponentModel.Win32Exception) { return null; }
        }

        public void Say(string word)
        {
            try { _process.StandardInput.WriteLine(word); _process.StandardInput.Flush(); }
            catch (Exception ex) when (ex is IOException or ObjectDisposedException or InvalidOperationException) { /* it ended; WaitAsync says so */ }
        }

        private async Task WaitAsync()
        {
            await Task.Yield();
            var said = await _process.StandardOutput.ReadLineAsync();
            await _process.WaitForExitAsync();
            _process.Dispose();
            Ended?.Invoke(said ?? AwayCover.Lock);
        }
    }
}
