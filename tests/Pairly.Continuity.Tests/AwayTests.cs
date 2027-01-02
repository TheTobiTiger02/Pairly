using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Streaming;
using Xunit;

namespace Pairly.Continuity.Tests;

public sealed class AwayTests
{
    private sealed class Clock : TimeProvider
    {
        private DateTimeOffset _now = DateTimeOffset.UnixEpoch;
        private TimerCallback? _tick;
        public override DateTimeOffset GetUtcNow() => _now;
        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan due, TimeSpan period) { _tick = callback; return new Nothing(); }
        public void Pass(int seconds) { for (var i = 0; i < seconds; i++) { _now += TimeSpan.FromSeconds(1); _tick!(null); } }
        private sealed class Nothing : ITimer { public bool Change(TimeSpan due, TimeSpan period) => true; public void Dispose() { } public ValueTask DisposeAsync() => default; }
    }

    private sealed class Cover : ICover
    {
        public readonly List<string> Said = [];
        public event Action<string>? Ended;
        public void Say(string word) => Said.Add(word);
        public void End(string reason) => Ended!(reason);
    }

    private readonly Clock _clock = new();
    private readonly List<Cover> _covers = [];
    private bool _away = true, _streaming;

    private AwayGuard Guard() => new(_ => _away, () => _streaming, () => { _covers.Add(new()); return _covers[^1]; }, _clock);
    private bool Locking => _covers[^1].Said.Contains(AwayCover.Lock);

    [Fact]
    public void OnlyAPhoneThatIsAwayCoversThePc()
    {
        var guard = Guard();
        _away = false;
        guard.Used("phone");
        Assert.Empty(_covers);
        guard.Mode = AwayScreen.Always;
        guard.Used("phone");
        Assert.Single(_covers);

        _away = true;
        var never = Guard();
        never.Mode = AwayScreen.Never;
        never.Used("phone");
        Assert.Single(_covers);
    }

    [Fact]
    public void APictureKeepsItCoveredAndClosingItLocks()
    {
        var guard = Guard();
        _streaming = true;
        guard.Used("phone");
        _clock.Pass(600);
        Assert.False(Locking);
        _streaming = false;
        _clock.Pass(9);
        Assert.False(Locking);
        _clock.Pass(3);
        Assert.True(Locking);
        Assert.Equal(AwayCover.Lock, _covers[0].Said[^1]); // nothing after it
    }

    [Fact]
    public void ChangingTheWindowDoesNotLock()
    {
        var guard = Guard();
        _streaming = true;
        guard.Used("phone");
        _clock.Pass(5);
        _streaming = false;
        _clock.Pass(5);
        _streaming = true;
        guard.Used("phone");
        _clock.Pass(300);
        Assert.False(Locking);
        Assert.Single(_covers);
    }

    [Fact]
    public void LookingKeepsItCoveredButNeverStartsIt()
    {
        var guard = Guard();
        guard.Seen();
        Assert.Empty(_covers);
        guard.Used("phone");
        for (var i = 0; i < 40; i++) { _clock.Pass(4); guard.Seen(); }
        Assert.False(Locking);
        _clock.Pass(16);
        Assert.True(Locking);
    }

    [Fact]
    public void SomeoneAtThePcEndsItAndTheNextUseStartsAgain()
    {
        var guard = Guard();
        bool? local = null;
        guard.Interrupted += value => local = value;
        _streaming = true;
        guard.Used("phone");
        _covers[0].End(AwayCover.SaidLocal);
        Assert.True(local);
        Assert.False(guard.IsCovered);
        guard.Used("phone");
        Assert.Equal(2, _covers.Count);
    }

    [Fact]
    public void AStreamThePhoneAskedForCountsAtOnce()
    {
        var use = new StreamUse(sentHere: false, away: true, now: 0);
        Assert.True(use.Started());
        Assert.False(use.Controlled(100, 50)); // already counted
        Assert.True(use.Resumed(awayNow: true));
    }

    [Fact]
    public void AStreamSentFromThePcDoesNotCountWhileSomeoneIsThere()
    {
        var use = new StreamUse(sentHere: true, away: true, now: 0);
        Assert.False(use.Started());
        Assert.False(use.Resumed(awayNow: true));
        Assert.False(use.Controlled(5_000, 4_000));
        Assert.False(use.Controlled(70_000, 20_000)); // used the PC at 50 s
        Assert.False(use.Controlled(109_000, 38_900)); // only what the phone did at 70 s
        Assert.True(use.Controlled(111_000, 1_950)); // a minute after they last did
        Assert.False(use.Controlled(112_000, 950));
        Assert.True(use.Resumed(awayNow: true));
    }

    [Fact]
    public void LeavingHomeWithAStreamSentFromThePcCounts()
    {
        var use = new StreamUse(sentHere: true, away: false, now: 0);
        Assert.False(use.Started());
        Assert.False(use.Resumed(awayNow: false));
        Assert.True(use.Resumed(awayNow: true));
    }

    [Fact]
    public void ClosingThePictureIsNotControl()
    {
        Assert.False(new VisibilityMessage(false).IsInput);
        Assert.False(new VisibilityMessage(true).IsInput);
        Assert.False(new KeyframeRequestMessage().IsInput);
        Assert.False(new RotateMessage(1).IsInput);
        Assert.True(new MouseMoveMessage(1, 1).IsInput);
        Assert.True(new TextMessage("a").IsInput);
    }

    [Fact]
    public void InputThatWindowsHidesCountsUnlessItCameFromThePhone()
    {
        var input = new UnseenInput();
        Assert.False(input.IsUse(100, false, -5000, 0));
        Assert.False(input.IsUse(200, true, -5000, 250)); // the click that opened the admin window
        Assert.False(input.IsUse(200, true, -5000, 2000));
        Assert.False(input.IsUse(300, true, -5000, 2250));
        Assert.False(input.IsUse(300, true, 2260, 2500)); // the phone said so a moment later
        Assert.False(input.IsUse(300, true, 2260, 9000));
        Assert.False(input.IsUse(400, true, 2260, 9250));
        Assert.True(input.IsUse(400, true, 2260, 9750));
    }

    private static byte[] Raw(int type, params (int At, int Value, int Size)[] parts)
    {
        var bytes = new byte[48];
        BitConverter.TryWriteBytes(bytes, type);
        foreach (var (at, value, size) in parts) BitConverter.GetBytes(value).AsSpan(0, size).CopyTo(bytes.AsSpan(24 + at));
        return bytes;
    }

    private static byte[] Moved(int x, int y) => Raw(0, (12, x, 4), (16, y, 4));

    [Fact]
    public void AShakingDeskIsNotSomeone()
    {
        var input = new LocalInput();
        for (var i = 0; i < 100; i++) Assert.False(input.IsUse(Moved(1, 0), i * 400));
        Assert.True(new LocalInput().IsUse(Moved(60, 0), 0));
    }

    [Fact]
    public void KeysAndButtonsCountWhenPressedNotWhenLetGo()
    {
        var input = new LocalInput();
        Assert.True(input.IsUse(Raw(1, (2, 0, 2)), 0));
        Assert.False(input.IsUse(Raw(1, (2, 1, 2)), 0));
        Assert.True(input.IsUse(Raw(0, (4, 1, 2)), 0));
        Assert.False(input.IsUse(Raw(0, (4, 2, 2)), 0));
    }
}
