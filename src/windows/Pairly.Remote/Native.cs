using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Principal;

namespace Pairly.Remote;

internal sealed class RealWindows : IWindows
{
    public PcState State => Native.StateOf(Native.ConsoleSession);

    public int CheckPassword(string user, ReadOnlySpan<byte> password) => Native.CheckPassword(user, password);

    public void TurnOff(bool restart) => Process.Start(new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "shutdown.exe"),
        (restart ? "/r" : "/s") + " /t 3 /c \"Asked for by your phone with Pairly.\"") { CreateNoWindow = true, UseShellExecute = false })?.Dispose();

    public void StartPairly(string sid) => _ = Task.Run(async () =>
    {
        for (var i = 0; i < 240; i++, await Task.Delay(250))
        {
            var session = Native.ConsoleSession;
            if (Native.StateOf(session) != PcState.Unlocked) continue;
            // The sign-in is over a little before the user's desktop is there.
            if (Native.ConsoleUser?.Sid != sid || Process.GetProcessesByName("explorer").All(process => { using (process) return process.SessionId != session; })) continue;
            Sessions.StartPairly(session, sid);
            return;
        }
    });
}

internal static unsafe partial class Native
{
    /// <summary>The session on the PC's own display; a Remote Desktop session is never this one.</summary>
    public static uint ConsoleSession => WTSGetActiveConsoleSessionId();

    public static PcState StateOf(uint session)
    {
        if (Ask(session, 5 /* WTSUserName */, static (data, _) => *(char*)data == 0) is not false) return PcState.SignIn;
        // WTSINFOEX: the level, then from byte 8 the session id, its state and its flags (0 locked, 1 unlocked).
        return Ask(session, 25 /* WTSSessionInfoEx */, static (data, size) => size >= 20 && *(int*)data == 1 && *(int*)(data + 16) == 1) is true ? PcState.Unlocked : PcState.Locked;
    }

    /// <summary>Who is signed in at the PC's own display. The administrator who allowed the setup may be someone else.</summary>
    public static (string Sid, string Name)? ConsoleUser
    {
        get
        {
            var session = ConsoleSession;
            if (Text(session, 5 /* WTSUserName */) is not { Length: > 0 } name || Text(session, 7 /* WTSDomainName */) is not { } domain) return null;
            return (((SecurityIdentifier)new NTAccount(domain, name).Translate(typeof(SecurityIdentifier))).Value, $@"{domain}\{name}");
        }
    }

    private static string? Text(uint session, int what)
    {
        if (!WTSQuerySessionInformation(0, session, what, out var data, out _)) return null;
        try { return Marshal.PtrToStringUni(data); } finally { WTSFreeMemory(data); }
    }

    private static bool? Ask(uint session, int what, Func<nint, uint, bool> read)
    {
        if (!WTSQuerySessionInformation(0, session, what, out var data, out var size)) return null;
        try { return read(data, size); } finally { WTSFreeMemory(data); }
    }

    public static int CheckPassword(string user, ReadOnlySpan<byte> password)
    {
        var slash = user.IndexOf('\\');
        var text = Marshal.AllocHGlobal(password.Length + 2);
        try
        {
            password.CopyTo(new Span<byte>((void*)text, password.Length));
            *(char*)(text + password.Length) = '\0';
            if (!LogonUser(user[(slash + 1)..], slash < 0 ? null : user[..slash], text, 2 /* interactive */, 0, out var token)) return Marshal.GetLastPInvokeError();
            CloseHandle(token);
            return 0;
        }
        finally
        {
            new Span<byte>((void*)text, password.Length).Clear();
            Marshal.FreeHGlobal(text);
        }
    }

    /// <summary>Whether Windows itself is behind a pipe, not a program that took its name.</summary>
    public static bool IsServedBySystem(nint pipe)
    {
        if (!GetNamedPipeServerProcessId(pipe, out var id)) return false;
        var process = OpenProcess(0x1000 /* query limited information */, false, id);
        if (process == 0) return false;
        try
        {
            if (!OpenProcessToken(process, 8 /* query */, out var token)) return false;
            try { using var identity = new WindowsIdentity(token); return identity.IsSystem; } finally { CloseHandle(token); }
        }
        finally { CloseHandle(process); }
    }

    /// <summary>Lets a program without a console of its own write to the one it was started from.</summary>
    [LibraryImport("kernel32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static partial bool AttachConsole(uint process);
    [LibraryImport("kernel32.dll")] private static partial nint GetStdHandle(int which);
    [LibraryImport("user32.dll", EntryPoint = "MessageBoxW", StringMarshalling = StringMarshalling.Utf16)] private static partial int MessageBox(nint owner, string text, string title, uint kind);

    /// <summary>Without WPF: loading that in a program that ends without a window crashes it on the way out.</summary>
    public static void ShowError(string text) => MessageBox(0, text, "Pairly Remote", 0x10010); // error, in front

    /// <summary>Lets a window program write to the console it was started from, unless its output already goes into a file.</summary>
    public static void UseConsole() { if (GetStdHandle(-11) is 0 or -1) AttachConsole(uint.MaxValue); }

    [LibraryImport("user32.dll")] [return: MarshalAs(UnmanagedType.Bool)] public static partial bool AllowSetForegroundWindow(uint process);
    [LibraryImport("kernel32.dll")] private static partial uint WTSGetActiveConsoleSessionId();
    [LibraryImport("wtsapi32.dll", EntryPoint = "WTSQuerySessionInformationW", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool WTSQuerySessionInformation(nint server, uint session, int what, out nint data, out uint size);
    [LibraryImport("wtsapi32.dll")] private static partial void WTSFreeMemory(nint data);
    [LibraryImport("advapi32.dll", EntryPoint = "LogonUserW", SetLastError = true, StringMarshalling = StringMarshalling.Utf16)] [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool LogonUser(string user, string? domain, nint password, int type, int provider, out nint token);
    [LibraryImport("kernel32.dll")] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool CloseHandle(nint handle);
    [LibraryImport("kernel32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool GetNamedPipeServerProcessId(nint pipe, out uint id);
    [LibraryImport("kernel32.dll", SetLastError = true)] private static partial nint OpenProcess(uint access, [MarshalAs(UnmanagedType.Bool)] bool inherit, uint id);
    [LibraryImport("advapi32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool OpenProcessToken(nint process, uint access, out nint token);
}
