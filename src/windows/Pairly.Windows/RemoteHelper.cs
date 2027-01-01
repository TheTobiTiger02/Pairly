using System.ComponentModel;
using System.Diagnostics;
using System.IO;

namespace Pairly.Windows;

/// <summary>
/// Pairly Remote, which unlocks this PC before anyone is signed in. It is installed on its own and for the whole PC. Pairly only
/// opens its window; the Windows password is entered there and never passes through here.
/// </summary>
internal static class RemoteHelper
{
    private const string Download = "https://github.com/TheTobiTiger02/Pairly/releases/latest/download/Pairly-Remote-Setup.exe";

    public static string? Installed
    {
        get
        {
            var path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Pairly Remote", "PairlyRemote.exe");
            return File.Exists(path) ? path : null;
        }
    }

    public static void Open()
    {
        try
        {
            using var process = Process.Start(Installed is { } path ? new ProcessStartInfo(path, "setup") { UseShellExecute = true, Verb = "runas" } : new ProcessStartInfo(Download) { UseShellExecute = true });
        }
        // The user said no when Windows asked for permission.
        catch (Win32Exception ex) when (ex.NativeErrorCode == 1223) { }
    }
}
