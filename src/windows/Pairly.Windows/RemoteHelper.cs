using System.ComponentModel;
using System.Diagnostics;
using System.IO;

namespace Pairly.Windows;

/// <summary>
/// Pairly Remote, the part of Pairly that unlocks this PC before anyone is signed in. It comes with Pairly and does nothing until
/// it is switched on here, which copies it to Program Files as a Windows service. The Windows password is entered in its own
/// window, which only administrators can change, and never passes through here.
/// </summary>
internal static class RemoteHelper
{
    private const string Name = "PairlyRemote.exe";

    public static string? Installed => Existing(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Pairly Remote", Name));

    /// <summary>The Store package leaves it out: packaged apps can't install a service.</summary>
    public static string? Bundled => Existing(Path.Combine(AppContext.BaseDirectory, Name));

    /// <summary>This Pairly brings a newer one than the one in use.</summary>
    public static bool IsOutdated => Installed is { } used && Bundled is { } own && Version(used) < Version(own);

    /// <summary>Shows the phones that may unlock this PC; installs or updates first when needed. Windows asks for permission.</summary>
    public static Task OpenAsync() => Installed is { } used && !IsOutdated ? RunAsync(used, "setup") : Bundled is { } own ? RunAsync(own, "") : Task.CompletedTask;

    public static Task RemoveAsync() => Installed is { } used ? RunAsync(used, "uninstall") : Task.CompletedTask;

    public static void OpenPage() { using var _ = Process.Start(new ProcessStartInfo("https://github.com/TheTobiTiger02/Pairly/releases/latest") { UseShellExecute = true }); }

    private static async Task RunAsync(string path, string arguments)
    {
        try
        {
            using var process = Process.Start(new ProcessStartInfo(path, arguments) { UseShellExecute = true, Verb = "runas" });
            if (process is not null) await process.WaitForExitAsync();
        }
        // The user said no when Windows asked for permission.
        catch (Win32Exception ex) when (ex.NativeErrorCode == 1223) { }
    }

    private static string? Existing(string path) => File.Exists(path) ? path : null;
    private static Version Version(string path) => FileVersionInfo.GetVersionInfo(path) is var info ? new(info.FileMajorPart, info.FileMinorPart, info.FileBuildPart) : new();
}
