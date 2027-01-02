using System.Diagnostics;
using System.Runtime.InteropServices;

namespace Pairly.Continuity.Documents;

/// <summary>Which programs have a file open, as Windows' Restart Manager knows it.</summary>
public static class FileUsers
{
    public static IReadOnlyList<int> Of(string path)
    {
        if (RmStartSession(out var session, 0, Guid.NewGuid().ToString("N")) != 0) return [];
        try
        {
            if (RmRegisterResources(session, 1, [path], 0, null, 0, null) != 0) return [];
            uint count = 0;
            if (RmGetList(session, out var needed, ref count, null, out _) != 234 /* ERROR_MORE_DATA */ || needed == 0) return [];
            var found = new ProcessInfo[needed + 4];
            count = (uint)found.Length;
            return RmGetList(session, out _, ref count, found, out _) != 0 ? [] : found.Take((int)count).Select(item => item.ProcessId).ToArray();
        }
        finally { RmEndSession(session); }
    }

    /// <summary>
    /// Asks the programs that have <paramref name="path"/> open to close its window, as its X does, so
    /// they can still ask about unsaved changes. True once the file is free.
    /// </summary>
    public static async Task<bool> CloseAsync(string path, TimeSpan wait)
    {
        var stem = Path.GetFileNameWithoutExtension(path);
        foreach (var window in MediaEngine.DesktopWindows.OpenWindows().Where(window => window.Title.Contains(stem, StringComparison.OrdinalIgnoreCase)))
            if (Of(path).Contains(window.ProcessId)) PostMessage(window.Handle, 0x10 /* WM_CLOSE */, 0, 0);
        for (var until = DateTime.UtcNow + wait; DateTime.UtcNow < until; await Task.Delay(300))
            if (Of(path).Count == 0) return true;
        return false;
    }

    /// <summary>The window of the program that has the file open; the one that shows it, if that can be told.</summary>
    public static MediaEngine.WindowInfo? WindowOf(string path)
    {
        var users = Of(path);
        var stem = Path.GetFileNameWithoutExtension(path);
        // Acrobat opens files in a helper process without a window of its own.
        var names = users.Select(NameOf).Where(name => name is not null).ToHashSet(StringComparer.OrdinalIgnoreCase);
        return MediaEngine.DesktopWindows.OpenWindows().Where(item => users.Contains(item.ProcessId) || names.Contains(item.ProcessName))
            .OrderByDescending(item => item.Title.Contains(stem, StringComparison.OrdinalIgnoreCase)).FirstOrDefault();
    }

    /// <summary>Brings the program that has the file open to the front. False when none with a window has.</summary>
    public static bool BringForward(string path)
    {
        if (WindowOf(path) is not { } window) return false;
        if (IsIconic(window.Handle)) ShowWindow(window.Handle, 9 /* SW_RESTORE */);
        SetForegroundWindow(window.Handle);
        // Another tab is in front: opening a file that is open already makes Acrobat show its tab.
        if (window.ProcessName.StartsWith("Acro", StringComparison.OrdinalIgnoreCase) && !window.Title.Contains(Path.GetFileNameWithoutExtension(path), StringComparison.OrdinalIgnoreCase))
        {
            try
            {
                using var process = Process.GetProcessById(window.ProcessId);
                if (process.MainModule?.FileName is { } program) Process.Start(new ProcessStartInfo(program) { ArgumentList = { path } })?.Dispose();
            }
            catch (Exception ex) when (ex is ArgumentException or InvalidOperationException or System.ComponentModel.Win32Exception) { /* Then the person picks the tab. */ }
        }

        return true;
    }

    private static string? NameOf(int processId)
    {
        try { using var process = Process.GetProcessById(processId); return process.ProcessName; }
        catch (Exception ex) when (ex is ArgumentException or InvalidOperationException) { return null; }
    }

    [DllImport("user32.dll")]
    private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")]
    private static extern bool ShowWindow(IntPtr window, int command);
    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr window);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct ProcessInfo
    {
        public int ProcessId;
        public System.Runtime.InteropServices.ComTypes.FILETIME StartTime;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string AppName;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string ServiceName;
        public int Type;
        public uint Status;
        public uint Session;
        [MarshalAs(UnmanagedType.Bool)] public bool Restartable;
    }

    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    private static extern int RmStartSession(out uint session, int flags, string key);
    [DllImport("rstrtmgr.dll")]
    private static extern int RmEndSession(uint session);
    [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
    private static extern int RmRegisterResources(uint session, uint files, string[] paths, uint apps, ProcessInfo[]? processes, uint services, string[]? names);
    [DllImport("rstrtmgr.dll")]
    private static extern int RmGetList(uint session, out uint needed, ref uint count, [In, Out] ProcessInfo[]? processes, out uint reasons);
    [DllImport("user32.dll")]
    private static extern bool PostMessage(IntPtr window, uint message, nint w, nint l);
}
