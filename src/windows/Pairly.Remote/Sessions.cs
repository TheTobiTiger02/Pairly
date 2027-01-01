using System.ComponentModel;
using System.Diagnostics;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace Pairly.Remote;

/// <summary>Starts programs on the PC's own display, which a service can't show anything on or click in itself.</summary>
internal static unsafe partial class Sessions
{
    private const int TokenSessionId = 12;

    /// <summary>This program again, with Windows' own rights, where the phone is supposed to see and click.</summary>
    public static Process StartAgent(uint session, string read, string write)
    {
        if (!OpenProcessToken(-1, 0x02000000 /* MAXIMUM_ALLOWED */, out var own)) throw new Win32Exception();
        nint token = 0;
        try
        {
            if (!DuplicateTokenEx(own, 0x02000000, 0, 2 /* impersonation */, 1 /* primary */, out token) || !SetTokenInformation(token, TokenSessionId, in session, 4)) throw new Win32Exception();
            return Start(token, $"\"{Installer.Program}\" agent {read} {write}", 0, inherit: true);
        }
        finally { CloseHandle(own); if (token != 0) CloseHandle(token); }
    }

    /// <summary>
    /// Pairly itself, right after the phone signed in: Windows takes its time with the programs it starts by itself, and until
    /// then the phone has nothing to talk to. Only if it starts with Windows anyway, as the user and with their rights.
    /// </summary>
    public static bool StartPairly(uint session, string sid)
    {
        using var run = Registry.Users.OpenSubKey($@"{sid}\Software\Microsoft\Windows\CurrentVersion\Run");
        using var approved = Registry.Users.OpenSubKey($@"{sid}\Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run");
        // An odd first byte: turned off in Windows' settings.
        if (run?.GetValue("Pairly") is not string command || approved?.GetValue("Pairly") is byte[] and [var state, ..] && (state & 1) != 0) return false;
        if (!WTSQueryUserToken(session, out var token)) return false;
        nint environment = 0;
        try
        {
            if (!CreateEnvironmentBlock(out environment, token, false)) return false;
            Start(token, command, environment, inherit: false).Dispose();
            return true;
        }
        catch (Win32Exception) { return false; }
        finally { if (environment != 0) DestroyEnvironmentBlock(environment); CloseHandle(token); }
    }

    private static Process Start(nint token, string command, nint environment, bool inherit)
    {
        fixed (char* desktop = @"winsta0\default")
        fixed (char* line = command.ToCharArray().Append('\0').ToArray())
        {
            var start = new StartupInfo { Size = sizeof(StartupInfo), Desktop = desktop };
            if (!CreateProcessAsUser(token, null, line, 0, 0, inherit, 0x400 /* unicode environment */ | 0x08000000 /* no window */, environment, null, in start, out var made)) throw new Win32Exception();
            CloseHandle(made.Thread);
            try { return Process.GetProcessById((int)made.Id); } finally { CloseHandle(made.Process); }
        }
    }

    /// <summary>
    /// Ctrl+Alt+Del, which Windows takes from nothing but a keyboard unless it is told that services may press it. Told only for this
    /// moment, and never against a rule somebody set.
    /// </summary>
    public static bool PressSecureKeys()
    {
        const string name = "SoftwareSASGeneration";
        using var policies = Registry.LocalMachine.CreateSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System");
        var rule = policies.GetValue(name) as int?;
        if (rule is not (null or 1 or 3)) return false;
        try
        {
            if (rule is null) policies.SetValue(name, 1);
            SendSAS(false);
            // It is only looked at a moment later.
            if (rule is null) Thread.Sleep(500);
            return true;
        }
        finally { if (rule is null) policies.DeleteValue(name, throwOnMissingValue: false); }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct StartupInfo
    {
        public int Size;
        public char* Reserved, Desktop, Title;
        public int X, Y, Width, Height, Columns, Rows, Fill, Flags;
        public short Show, Reserved2Size;
        public nint Reserved2, Input, Output, Error;
    }

    [StructLayout(LayoutKind.Sequential)] private struct ProcessInformation { public nint Process, Thread; public uint Id, ThreadId; }

    [LibraryImport("advapi32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool OpenProcessToken(nint process, uint access, out nint token);
    [LibraryImport("advapi32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool DuplicateTokenEx(nint token, uint access, nint attributes, int level, int type, out nint copy);
    [LibraryImport("advapi32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool SetTokenInformation(nint token, int what, in uint value, int size);
    [LibraryImport("advapi32.dll", EntryPoint = "CreateProcessAsUserW", SetLastError = true, StringMarshalling = StringMarshalling.Utf16)] [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool CreateProcessAsUser(nint token, string? program, char* command, nint process, nint thread, [MarshalAs(UnmanagedType.Bool)] bool inherit, uint flags, nint environment, string? folder, in StartupInfo start, out ProcessInformation made);
    [LibraryImport("wtsapi32.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool WTSQueryUserToken(uint session, out nint token);
    [LibraryImport("userenv.dll", SetLastError = true)] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool CreateEnvironmentBlock(out nint environment, nint token, [MarshalAs(UnmanagedType.Bool)] bool inherit);
    [LibraryImport("userenv.dll")] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool DestroyEnvironmentBlock(nint environment);
    [LibraryImport("kernel32.dll")] [return: MarshalAs(UnmanagedType.Bool)] private static partial bool CloseHandle(nint handle);
    [LibraryImport("sas.dll")] private static partial void SendSAS([MarshalAs(UnmanagedType.Bool)] bool asUser);
}
