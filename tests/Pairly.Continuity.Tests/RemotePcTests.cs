using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Tests;

public class RemotePcTests
{
    [Theory]
    [InlineData("restart", Access.Power)]
    [InlineData("shutdown", Access.Power)]
    [InlineData("sleep", Access.Power)]
    [InlineData("lock", Access.Power)]
    [InlineData("sound", Access.Audio)]
    [InlineData("volume", Access.Remote)]
    [InlineData("something newer", Access.Remote)]
    public void ControlsNeedTheirOwnPermission(string action, Access needed) =>
        Assert.Equal(needed, PcControlActions.Needs(action));

    [Theory]
    [InlineData("desktop", 0)]
    [InlineData("desktop:1", 1)]
    [InlineData("desktop:all", -1)]
    [InlineData("desktop:0", null)]
    [InlineData("desktop:-1", null)]
    [InlineData("desktop: 1", null)]
    [InlineData("desktop:99", null)]
    [InlineData("desktop:", null)]
    [InlineData("list", null)]
    public void OnlyRealScreenKeysCount(string key, int? index) => Assert.Equal(index, RemoteViews.ScreenIndex(key));

    [Fact]
    public void AllScreensSpanFromTheFirstToTheLastPixel() =>
        Assert.Equal((-1920, -200, 1920 + 2560, 1640), Pairly.Continuity.MediaEngine.DesktopCapture.Around([(0, 0, 2560, 1440), (-1920, -200, 1920, 1080)]));

    [Fact]
    public void ScreenKeysComeBackAsTheSameScreen()
    {
        for (var index = 0; index < 4; index++) Assert.Equal(index, RemoteViews.ScreenIndex(RemoteViews.ScreenKey(index)));
    }

    [Theory]
    [InlineData("Budget 2027 - Excel", "Excel")]
    [InlineData("Settings", "Settings")]
    [InlineData("a - b — Mozilla Firefox", "Mozilla Firefox")]
    [InlineData("", "")]
    public void WindowsAreNamedByTheirProgram(string title, string app) => Assert.Equal(app, RemoteViews.AppPart(title));

    [Fact]
    public void TheMainMonitorComesFirst()
    {
        var monitors = DesktopWindows.Monitors();
        if (monitors.Count == 0) return; // a build machine without a screen
        Assert.Equal(DesktopWindows.MonitorOf(IntPtr.Zero), monitors[0]);
        Assert.Equal(monitors.Count, monitors.Select(item => item.Monitor).Distinct().Count());
    }

    [Fact]
    public void OlderPcsLeaveLockedOut()
    {
        Assert.DoesNotContain("locked", Json.Serialize(Envelope.Create(MessageTypes.PcState, "pc", new PcStatePayload(0.5, false, false))));
        Assert.Contains("\"locked\":true", Json.Serialize(Envelope.Create(MessageTypes.PcState, "pc", new PcStatePayload(0.5, false, false, Locked: true))));
    }
}
