using System.Runtime.InteropServices;

namespace Pairly.Continuity.Streaming;

/// <summary>
/// While the PC is used from a phone somewhere else, nobody in front of it should see or touch what happens there. This runs in a
/// small process of its own: black windows that screen capture leaves out, and a watch on the PC's own keyboard, mouse and touch.
/// It locks Windows when one of them is used, when it is told to, and when Pairly stops answering. A process of its own, because a
/// PC left black by a program that hangs would look broken.
/// </summary>
public static class AwayCover
{
    public const string Argument = "--away-cover";

    /// <summary>Said on the way out: someone used the PC itself, or Windows was locked some other way.</summary>
    public const string SaidLocal = "local", SaidLocked = "locked";

    /// <summary>Told to it: still here, still here and the phone is about to click or type, lock and end, end without locking.</summary>
    public const string Beat = ".", Phone = "phone", Lock = "lock", End = "end";

    private const uint WmInput = 0x00FF, WmTimer = 0x0113, WmDisplayChange = 0x007E, WmFinish = 0x8001;
    private static readonly TimeSpan Silence = TimeSpan.FromSeconds(6), LockTimeout = TimeSpan.FromSeconds(4), Settle = TimeSpan.FromMilliseconds(1500);

    private static readonly WindowProcedure Procedure = OnMessage;
    private static readonly List<IntPtr> Covers = [];
    private static readonly LocalInput Input = new();
    private static readonly Dictionary<IntPtr, bool> Real = [];
    private static IntPtr _watcher;
    private static System.IO.MemoryMappedFiles.MemoryMappedViewAccessor? _note;
    private static readonly UnseenInput Unseen = new();
    private static long _heard, _started, _phone = long.MinValue / 2;
    private static string? _reason;
    private static bool _lock;

    public static void Run(TextReader told, TextWriter says)
    {
        SetProcessDpiAwarenessContext(-4 /* per monitor, v2 */);
        _started = _heard = Environment.TickCount64;
        // Pairly Remote clicks for the phone where Pairly can't, and notes here when.
        using var note = Note();
        _note = note?.CreateViewAccessor(0, 8);
        var module = GetModuleHandle(null);
        var description = new WindowClass { Size = Marshal.SizeOf<WindowClass>(), Procedure = Marshal.GetFunctionPointerForDelegate(Procedure), Instance = module, Background = GetStockObject(4 /* black */), Name = "PairlyAwayCover" };
        RegisterClassEx(ref description);
        _watcher = CreateWindowEx(0, "PairlyAwayCover", "", 0, 0, 0, 0, 0, 0, 0, module, 0);
        Watch();
        CoverMonitors();
        SetTimer(_watcher, 1, 250, 0);
        new Thread(() => Listen(told)) { IsBackground = true, Name = "Pairly away cover" }.Start();

        while (_reason is null && GetMessage(out var message, 0, 0, 0) > 0)
        {
            TranslateMessage(ref message);
            DispatchMessage(ref message);
        }

        // Black until the lock screen is there. If Windows won't lock, the screen comes back all the same.
        if (_lock && LockWorkStation())
            for (var waited = Environment.TickCount64; !IsLocked() && Environment.TickCount64 - waited < LockTimeout.TotalMilliseconds;) Thread.Sleep(50);
        foreach (var cover in Covers) DestroyWindow(cover);
        try { says.WriteLine(_reason); says.Flush(); } catch (IOException) { /* Pairly is gone */ }
    }

    private static void Listen(TextReader told)
    {
        try
        {
            while (told.ReadLine() is { } line)
            {
                Volatile.Write(ref _heard, Environment.TickCount64);
                if (line == Phone) Volatile.Write(ref _phone, Environment.TickCount64);
                if (line == Lock) { Finish(Lock, locking: true); return; }
                if (line == End) { Finish(End, locking: false); return; }
            }
        }
        catch (IOException) { }

        // Pairly ended or crashed: nobody is in control any more.
        Finish(Lock, locking: true);
    }

    private static System.IO.MemoryMappedFiles.MemoryMappedFile? Note()
    {
        try { return System.IO.MemoryMappedFiles.MemoryMappedFile.CreateOrOpen(@"Local\PairlyAwayCover", 8); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return null; }
    }

    private static void Finish(string reason, bool locking)
    {
        if (Interlocked.CompareExchange(ref _reason, reason, null) is not null) return;
        _lock = locking;
        PostMessage(_watcher, WmFinish, 0, 0);
    }

    private static IntPtr OnMessage(IntPtr window, uint message, IntPtr wide, IntPtr data)
    {
        switch (message)
        {
            case WmInput:
                if (Environment.TickCount64 - _started > Settle.TotalMilliseconds && IsSomeoneHere(data)) Finish(SaidLocal, locking: true);
                break;
            case WmDisplayChange when window == _watcher || Covers.Contains(window):
                CoverMonitors();
                break;
            case WmTimer:
                if (Environment.TickCount64 - Volatile.Read(ref _heard) > Silence.TotalMilliseconds) Finish(Lock, locking: true);
                else if (IsLocked()) Finish(SaidLocked, locking: false);
                else if (Unseen.IsUse(LastInput(), Reach() != Within.Reach, Math.Max(Volatile.Read(ref _phone), _note?.ReadInt64(0) ?? 0), Environment.TickCount64)) Finish(SaidLocal, locking: true);
                // Other windows that stay on top may have come in front.
                foreach (var cover in Covers) SetWindowPos(cover, -1, 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0010 /* NOSIZE | NOMOVE | NOACTIVATE */);
                break;
        }

        return DefWindowProc(window, message, wide, data);
    }

    private static void CoverMonitors()
    {
        var screens = new List<Box>();
        EnumDisplayMonitors(0, 0, (_, _, box, _) => { screens.Add(Marshal.PtrToStructure<Box>(box)); return true; }, 0);
        while (Covers.Count > screens.Count)
        {
            DestroyWindow(Covers[^1]);
            Covers.RemoveAt(Covers.Count - 1);
        }

        for (var i = 0; i < screens.Count; i++)
        {
            if (i == Covers.Count)
            {
                // Clicks go through: the phone uses what is below.
                var cover = CreateWindowEx(0x00080000 | 0x20 | 0x8 | 0x80 | 0x08000000 /* LAYERED | TRANSPARENT | TOPMOST | TOOLWINDOW | NOACTIVATE */,
                    "PairlyAwayCover", "", 0x80000000 /* WS_POPUP */, 0, 0, 0, 0, 0, 0, GetModuleHandle(null), 0);
                SetLayeredWindowAttributes(cover, 0, 255, 2 /* LWA_ALPHA */);
                // A Windows that can't leave it out of the picture would show the phone black too.
                if (!SetWindowDisplayAffinity(cover, 0x11 /* WDA_EXCLUDEFROMCAPTURE */)) { DestroyWindow(cover); return; }
                // Or the taskbar would step back behind the other windows, as it does for a full-screen video.
                SetProp(cover, "NonRudeHWND", 1);
                Covers.Add(cover);
            }

            var screen = screens[i];
            SetWindowPos(Covers[i], -1, screen.Left, screen.Top, screen.Right - screen.Left, screen.Bottom - screen.Top, 0x0010 | 0x0040 /* NOACTIVATE | SHOWWINDOW */);
        }
    }

    /// <summary>Raw input names the device it came from. What the phone does has none, so only the PC's own devices count.</summary>
    private static void Watch()
    {
        var size = Marshal.SizeOf<RawDevice>();
        // One at a time: a kind this PC doesn't know must not turn off the others.
        foreach (var (page, usage) in ((ushort, ushort)[])[(1, 2), (1, 6), (0x0D, 2), (0x0D, 4), (0x0D, 5)]) // mouse, keyboard, pen, touchscreen, touchpad
            RegisterRawInputDevices([new RawDevice { Page = page, Usage = usage, Flags = 0x100 /* also in the background */, Target = _watcher }], 1, size);
    }

    private static unsafe bool IsSomeoneHere(IntPtr data)
    {
        uint size = 0;
        const uint head = 24;
        GetRawInputData(data, 0x10000003, null, ref size, head);
        if (size is 0 or > 4096) return false;
        var bytes = stackalloc byte[(int)size];
        if (GetRawInputData(data, 0x10000003, bytes, ref size, head) != size) return false;
        var device = *(IntPtr*)(bytes + 8);
        return device != 0 && IsReal(device) && Input.IsUse(new ReadOnlySpan<byte>(bytes, (int)size), Environment.TickCount64);
    }

    /// <summary>Touch from the phone comes from a device too, one that Windows makes up and that is not plugged in anywhere.</summary>
    private static unsafe bool IsReal(IntPtr device)
    {
        if (Real.TryGetValue(device, out var known)) return known;
        uint length = 0;
        GetRawInputDeviceInfo(device, 0x20000007 /* RIDI_DEVICENAME */, null, ref length);
        if (length is 0 or > 1024) return Real[device] = false;
        var name = stackalloc char[(int)length + 1];
        GetRawInputDeviceInfo(device, 0x20000007, name, ref length);
        return Real[device] = !new string(name).Contains("VIRTUAL_DIGITIZER", StringComparison.OrdinalIgnoreCase);
    }

    private static uint LastInput()
    {
        var last = new LastInputInfo { Size = 8 };
        return GetLastInputInfo(ref last) ? last.Time : 0;
    }

    /// <summary>In a window of a program with administrator rights, and where Windows asks for them, it keeps the keyboard from everyone else.</summary>
    internal static Within Reach()
    {
        if (IsLocked()) return Within.LockScreen;
        var desktop = OpenInputDesktop(0, false, 1 /* DESKTOP_READOBJECTS */);
        if (desktop == 0) return Within.Question;
        CloseDesktop(desktop);
        if (GetWindowThreadProcessId(GetForegroundWindow(), out var id) == 0) return Within.Reach;
        var process = OpenProcess(0x1000 /* PROCESS_QUERY_LIMITED_INFORMATION */, false, id);
        if (process == 0) return Within.Administrator;
        var open = OpenProcessToken(process, 8 /* TOKEN_QUERY */, out var token);
        var elevated = !open || !GetTokenInformation(token, 20 /* TokenElevation */, out var value, 4, out _) || value != 0;
        if (open) CloseHandle(token);
        CloseHandle(process);
        return elevated ? Within.Administrator : Within.Reach;
    }

    /// <summary>The lock screen itself, unlike a question from Windows for administrator rights, which hides the desktop too.</summary>
    public static bool IsLocked()
    {
        if (!WTSQuerySessionInformation(0, -1, 25 /* WTSSessionInfoEx */, out var info, out var length)) return false;
        try { return length >= 16 && Marshal.ReadInt32(info) == 1 && Marshal.ReadInt32(info, 16) == 0 /* WTS_SESSIONSTATE_LOCK */; }
        finally { WTSFreeMemory(info); }
    }

    private delegate IntPtr WindowProcedure(IntPtr window, uint message, IntPtr wide, IntPtr data);
    private delegate bool MonitorFound(IntPtr monitor, IntPtr context, IntPtr box, IntPtr data);

    [StructLayout(LayoutKind.Sequential)] private struct LastInputInfo { public uint Size, Time; }
    [StructLayout(LayoutKind.Sequential)] private struct Box { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)] private struct RawDevice { public ushort Page, Usage; public uint Flags; public IntPtr Target; }
    [StructLayout(LayoutKind.Sequential)] private struct Message { public IntPtr Window; public uint Id; public IntPtr Wide, Data; public uint Time; public int X, Y; }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WindowClass { public int Size; public uint Style; public IntPtr Procedure; public int ClassExtra, WindowExtra; public IntPtr Instance, Icon, Cursor, Background; public string? Menu; public string Name; public IntPtr SmallIcon; }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr GetModuleHandle(string? name);
    [DllImport("gdi32.dll")] private static extern IntPtr GetStockObject(int index);
    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern ushort RegisterClassEx(ref WindowClass description);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr CreateWindowEx(uint extended, string name, string title, uint style, int x, int y, int width, int height, IntPtr parent, IntPtr menu, IntPtr instance, IntPtr data);
    [DllImport("user32.dll")] private static extern bool DestroyWindow(IntPtr window);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr DefWindowProc(IntPtr window, uint message, IntPtr wide, IntPtr data);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetMessage(out Message message, IntPtr window, uint from, uint to);
    [DllImport("user32.dll")] private static extern bool TranslateMessage(ref Message message);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr DispatchMessage(ref Message message);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool PostMessage(IntPtr window, uint message, IntPtr wide, IntPtr data);
    [DllImport("user32.dll")] private static extern IntPtr SetTimer(IntPtr window, IntPtr id, uint milliseconds, IntPtr callback);
    [DllImport("user32.dll")] private static extern bool SetLayeredWindowAttributes(IntPtr window, uint key, byte alpha, uint flags);
    [DllImport("user32.dll")] private static extern bool SetWindowDisplayAffinity(IntPtr window, uint affinity);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern bool SetProp(IntPtr window, string name, IntPtr value);
    [DllImport("user32.dll")] private static extern bool EnumDisplayMonitors(IntPtr context, IntPtr clip, MonitorFound found, IntPtr data);
    [DllImport("user32.dll")] private static extern bool RegisterRawInputDevices(RawDevice[] devices, uint count, int size);
    [DllImport("user32.dll")] private static extern unsafe uint GetRawInputData(IntPtr input, uint command, byte* data, ref uint size, uint head);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern unsafe uint GetRawInputDeviceInfo(IntPtr device, uint command, char* data, ref uint size);
    [DllImport("user32.dll")] private static extern bool LockWorkStation();
    [DllImport("user32.dll")] private static extern bool GetLastInputInfo(ref LastInputInfo info);
    [DllImport("user32.dll")] private static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint access);
    [DllImport("user32.dll")] private static extern bool CloseDesktop(IntPtr desktop);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("kernel32.dll")] private static extern IntPtr OpenProcess(uint access, bool inherit, uint id);
    [DllImport("advapi32.dll")] private static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll")] private static extern bool GetTokenInformation(IntPtr token, int kind, out int value, int size, out int length);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr handle);
    [DllImport("wtsapi32.dll", CharSet = CharSet.Unicode)] private static extern bool WTSQuerySessionInformation(IntPtr server, int session, int kind, out IntPtr info, out int length);
    [DllImport("wtsapi32.dll")] private static extern void WTSFreeMemory(IntPtr memory);
}

/// <summary>What ordinary programs, and with them the phone, can use right now, or what keeps them out.</summary>
internal enum Within { Reach, Administrator, Question, LockScreen }

/// <summary>
/// Where Windows doesn't say what was pressed, it still says when something last was. That counts unless the phone did something
/// around the same time.
/// </summary>
internal sealed class UnseenInput
{
    private const int PhoneBefore = 1500, Wait = 500;
    private uint? _last;
    private bool _wasOutOfReach;
    private long? _since;

    public bool IsUse(uint last, bool outOfReach, long phone, long now)
    {
        // What led there, such as the click that opened the window, was still seen.
        if (_last is { } before && before != last && outOfReach && _wasOutOfReach) _since ??= now;
        (_last, _wasOutOfReach) = (last, outOfReach);
        if (!outOfReach || (_since is { } since && phone > since - PhoneBefore)) _since = null;
        return _since is { } started && now - started >= Wait;
    }
}

/// <summary>Tells someone using the PC from a desk that shakes: a mouse has to travel a little, anything else counts at once.</summary>
internal sealed class LocalInput
{
    private const int Travel = 40, Within = 1000;
    private int _moved;
    private long _since;
    private (int X, int Y)? _at;

    /// <summary><paramref name="input"/> is a RAWINPUT: 24 bytes that say what it is, then the device's own data.</summary>
    public bool IsUse(ReadOnlySpan<byte> input, long now)
    {
        if (input.Length < 40) return false;
        var data = input[24..];
        switch (BitConverter.ToInt32(input))
        {
            case 1: return (data[2] & 1) == 0; // a key pressed, not let go
            case 2: return true;
        }

        if ((BitConverter.ToUInt16(data[4..]) & ~0x2AA /* buttons let go */) != 0) return true;
        var (x, y) = (BitConverter.ToInt32(data[12..]), BitConverter.ToInt32(data[16..]));
        if ((data[0] & 1) != 0)
        {
            // A tablet or a virtual machine's mouse says where it is, not how far it went.
            var before = _at ?? (x, y);
            _at = (x, y);
            (x, y) = ((x - before.X) / 32, (y - before.Y) / 32);
        }

        if (now - _since > Within) (_since, _moved) = (now, 0);
        _moved += Math.Abs(x) + Math.Abs(y);
        return _moved > Travel;
    }
}
