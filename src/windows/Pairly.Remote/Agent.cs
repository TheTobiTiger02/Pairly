using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO.MemoryMappedFiles;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text.Json;
using Pairly.Continuity.MediaEngine;

namespace Pairly.Remote;

/// <summary>
/// The service's eyes and hands on the PC's own display, only there while a phone is connected to <see cref="Control"/>. Windows
/// asks for administrator rights, and shows its lock screen, on a desktop of its own that only Windows itself can see. This follows
/// it there and sends pictures of it. The ordinary desktop is shown by Pairly as always; here it only gets the input.
/// </summary>
internal static class Agent
{
    private const int MostAcross = 1920;
    private const string Open = "open", Prompt = "prompt", Locked = "locked";

    private static volatile string _where = Open;
    private static int _view;
    private static volatile Tuple<int, int> _frame = Tuple.Create(1920, 1080);
    private static volatile bool _ended;
    private static (int Left, int Top, int Width, int Height) _secure;
    private static readonly object SecureGate = new(), TellGate = new();

    public static void Run(string read, string write)
    {
        SetProcessDpiAwarenessContext(-4 /* per monitor, v2 */);
        using var told = new AnonymousPipeClientStream(PipeDirection.In, read);
        using var says = new AnonymousPipeClientStream(PipeDirection.Out, write);
        var watch = new Thread(() => Watch(says)) { IsBackground = true, Name = "Eyes" };
        watch.Start();
        using var hands = new Hands();
        while (Packets.ReadAsync(told, CancellationToken.None).GetAwaiter().GetResult() is { } packet && !_ended)
        {
            try { hands.Do(packet.Kind, packet.Content); }
            catch (Exception ex) when (ex is InvalidDataException or ArgumentException or IndexOutOfRangeException or JsonException or InvalidOperationException or FormatException) { /* not something a phone would send */ }
        }
    }

    private static void Say(Stream to, byte kind, byte[] content)
    {
        lock (TellGate) Packets.WriteAsync(to, kind, content, CancellationToken.None).GetAwaiter().GetResult();
    }

    private static void Watch(Stream says)
    {
        using var desktop = new InputDesktop();
        using var eyes = new Eyes();
        string? said = null;
        try
        {
            while (true)
            {
                // The name says which one is in front: "Winlogon" is Windows' own.
                if (desktop.Follow())
                {
                    var where = desktop.Name != "Winlogon" ? Open : Native.StateOf(Native.ConsoleSession) == PcState.Unlocked ? Prompt : Locked;
                    if (where != Open)
                    {
                        var (_, left, top, width, height) = DesktopWindows.MonitorOf(GetForegroundWindow());
                        lock (SecureGate) _secure = (left, top, width, height);
                    }

                    _where = where;
                    if (where != said)
                    {
                        Say(says, Packets.Text, JsonSerializer.SerializeToUtf8Bytes(new { type = "where", where }));
                        said = where;
                        eyes.Forget();
                    }

                    if (where != Open && eyes.Look(Secure) is { } picture) Say(says, Packets.Picture, picture);
                }

                Thread.Sleep(80);
            }
        }
        catch (IOException) { _ended = true; /* the service is done with this */ }
    }

    private static (int Left, int Top, int Width, int Height) Secure { get { lock (SecureGate) return _secure; } }

    /// <summary>One thread's way to whatever desktop is in front. Such a thread must not own windows.</summary>
    private sealed class InputDesktop : IDisposable
    {
        private nint _desktop;
        public string Name { get; private set; } = "";

        /// <summary>False when Windows is just changing it.</summary>
        public unsafe bool Follow()
        {
            var front = OpenInputDesktop(0, false, 0x10000000 /* GENERIC_ALL */);
            if (front == 0) return false;
            var name = stackalloc char[64];
            if (!GetUserObjectInformation(front, 2 /* UOI_NAME */, name, 126, out _) || new string(name) is var found && found == Name) { CloseDesktop(front); return Name.Length > 0; }
            if (!SetThreadDesktop(front)) { CloseDesktop(front); return false; }
            if (_desktop != 0) CloseDesktop(_desktop);
            (_desktop, Name) = (front, found);
            return true;
        }

        public void Dispose() { if (_desktop != 0) CloseDesktop(_desktop); }
    }

    private sealed class Eyes : IDisposable
    {
        private static readonly ImageCodecInfo Jpeg = ImageCodecInfo.GetImageEncoders().First(codec => codec.FormatID == ImageFormat.Jpeg.Guid);
        private readonly EncoderParameters _quality = new(1) { Param = { [0] = new(Encoder.Quality, 78L) } };
        private byte[] _last = [];

        public void Forget() => _last = [];

        /// <summary>Null while nothing changes.</summary>
        public byte[]? Look((int Left, int Top, int Width, int Height) at)
        {
            if (at.Width <= 0 || at.Height <= 0) return null;
            using var whole = new Bitmap(at.Width, at.Height, PixelFormat.Format32bppRgb);
            try
            {
                using var canvas = Graphics.FromImage(whole);
                canvas.CopyFromScreen(at.Left, at.Top, 0, 0, whole.Size);
                DrawPointer(canvas, at.Left, at.Top);
            }
            catch (System.ComponentModel.Win32Exception) { return null; /* the desktop went away in between */ }

            var bits = whole.LockBits(new(0, 0, at.Width, at.Height), ImageLockMode.ReadOnly, PixelFormat.Format32bppRgb);
            try
            {
                unsafe
                {
                    var now = new ReadOnlySpan<byte>((void*)bits.Scan0, bits.Stride * bits.Height);
                    if (now.SequenceEqual(_last)) return null;
                    if (_last.Length != now.Length) _last = new byte[now.Length];
                    now.CopyTo(_last);
                }
            }
            finally { whole.UnlockBits(bits); }

            using var file = new MemoryStream();
            if (at.Width <= MostAcross) whole.Save(file, Jpeg, _quality);
            else
            {
                using var small = new Bitmap(MostAcross, at.Height * MostAcross / at.Width, PixelFormat.Format32bppRgb);
                using (var canvas = Graphics.FromImage(small)) { canvas.InterpolationMode = InterpolationMode.HighQualityBilinear; canvas.DrawImage(whole, 0, 0, small.Width, small.Height); }
                small.Save(file, Jpeg, _quality);
            }

            return file.ToArray();
        }

        private static void DrawPointer(Graphics canvas, int left, int top)
        {
            var pointer = new CursorInfo { Size = Marshal.SizeOf<CursorInfo>() };
            if (!GetCursorInfo(ref pointer) || (pointer.Flags & 1) == 0 || !GetIconInfo(pointer.Cursor, out var icon)) return;
            if (icon.Mask != 0) DeleteObject(icon.Mask);
            if (icon.Color != 0) DeleteObject(icon.Color);
            var context = canvas.GetHdc();
            DrawIconEx(context, pointer.X - left - icon.HotX, pointer.Y - top - icon.HotY, pointer.Cursor, 0, 0, 0, 0, 3 /* DI_NORMAL */);
            canvas.ReleaseHdc(context);
        }

        public void Dispose() => _quality.Dispose();
    }

    private sealed class Hands : IDisposable
    {
        private readonly InputDesktop _desktop = new();
        private readonly TouchInjector _touch = new();
        private ulong? _finger;
        private MemoryMappedFile? _note;
        private long _triedNote;

        public void Do(byte kind, byte[] content)
        {
            if (!_desktop.Follow()) return;
            var secure = _desktop.Name == "Winlogon";
            if (kind == Packets.Text) { Hear(content); return; }
            TellCover();
            var bounds = secure && Secure is { Width: > 0 } shown ? shown : View();
            (int X, int Y) At(int x, int y, int width, int height) =>
                FrameMap.ToScreen(x, y, width <= 0 ? _frame.Item1 : width, height <= 0 ? _frame.Item2 : height, (bounds.Width, bounds.Height), bounds);
            switch (ControlMessages.Decode(content))
            {
                case TouchMessage touch:
                    var (touchX, touchY) = At(touch.X, touch.Y, touch.FrameWidth, touch.FrameHeight);
                    // Windows takes no made-up touch on its own desktop, so a finger is the mouse there.
                    if (_finger == touch.PointerId || (secure && _finger is null && !_touch.IsTouching && touch.Action == TouchAction.Down)) Point(touch, touchX, touchY);
                    else if (!secure || _touch.IsTouching) _touch.Touch(touch.Action, touch.PointerId, touchX, touchY);
                    break;
                case ScrollMessage scroll when scroll.FrameWidth <= 0: InputInjector.ScrollAtCursor(scroll.Horizontal, scroll.Vertical); break;
                case ScrollMessage scroll:
                    var (scrollX, scrollY) = At(scroll.X, scroll.Y, scroll.FrameWidth, scroll.FrameHeight);
                    InputInjector.ScrollAt(scrollX, scrollY, scroll.Horizontal, scroll.Vertical);
                    break;
                case MouseMoveMessage move:
                    var scale = Math.Max((double)bounds.Width / _frame.Item1, (double)bounds.Height / _frame.Item2);
                    InputInjector.MoveBy((int)Math.Round(move.Dx * scale), (int)Math.Round(move.Dy * scale), bounds);
                    break;
                case MouseButtonMessage button: InputInjector.Button(button.Button, button.Action == KeyAction.Down); break;
                case KeyMessage { Action: KeyAction.Down } key when KeyMapWindows.VirtualKey(key.KeyCode) is var code and not 0: InputInjector.Chord(code, KeyMapWindows.Modifiers(key.MetaState)); break;
                case TextMessage text: InputInjector.Text(text.Value); break;
            }
        }

        private void Point(TouchMessage touch, int x, int y)
        {
            InputInjector.MoveToScreen(x, y);
            if (touch.Action == TouchAction.Down) { _finger = touch.PointerId; InputInjector.Button(MouseButton.Left, down: true); }
            else if (touch.Action != TouchAction.Move) { _finger = null; InputInjector.Button(MouseButton.Left, down: false); }
        }

        private void Hear(byte[] content)
        {
            using var json = JsonDocument.Parse(content);
            var said = json.RootElement;
            switch (said.GetProperty("type").GetString())
            {
                case "view":
                    _view = said.GetProperty("screen").GetInt32();
                    _frame = Tuple.Create(Math.Clamp(said.GetProperty("width").GetInt32(), 1, 16384), Math.Clamp(said.GetProperty("height").GetInt32(), 1, 16384));
                    break;
                case "keys" when said.GetProperty("keys").GetString() is { } keys && KeyCombo.Parse(keys) is { } combo:
                    TellCover();
                    InputInjector.Chord(combo.Key, combo.Modifiers);
                    break;
            }
        }

        private static (int Left, int Top, int Width, int Height) View()
        {
            var all = DesktopWindows.Monitors().Select(item => (item.Left, item.Top, item.Width, item.Height)).ToArray();
            return all.Length == 0 ? (0, 0, 1, 1) : _view < 0 ? FrameMap.Around(all) : all[_view < all.Length ? _view : 0];
        }

        /// <summary>Pairly's black cover locks the PC when someone else types. It leaves a place to note that this was the phone.</summary>
        private void TellCover()
        {
            try
            {
                if (_note is null)
                {
                    if (Environment.TickCount64 - _triedNote < 1000) return;
                    _triedNote = Environment.TickCount64;
                    _note = MemoryMappedFile.OpenExisting(@"Local\PairlyAwayCover", MemoryMappedFileRights.ReadWrite);
                }

                using var place = _note.CreateViewAccessor(0, 8);
                place.Write(0, Environment.TickCount64);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* not covered */ }
        }

        public void Dispose()
        {
            _desktop.Follow();
            InputInjector.ReleaseAll();
            _touch.Dispose();
            _note?.Dispose();
            _desktop.Dispose();
        }
    }

    [StructLayout(LayoutKind.Sequential)] private struct CursorInfo { public int Size, Flags; public nint Cursor; public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct IconInfo { public int IsIcon, HotX, HotY; public nint Mask, Color; }

    [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(nint context);
    [DllImport("user32.dll")] private static extern nint OpenInputDesktop(uint flags, bool inherit, uint access);
    [DllImport("user32.dll")] private static extern bool SetThreadDesktop(nint desktop);
    [DllImport("user32.dll")] private static extern bool CloseDesktop(nint desktop);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern unsafe bool GetUserObjectInformation(nint thing, int what, char* into, int size, out int needed);
    [DllImport("user32.dll")] private static extern nint GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool GetCursorInfo(ref CursorInfo info);
    [DllImport("user32.dll")] private static extern bool GetIconInfo(nint cursor, out IconInfo info);
    [DllImport("user32.dll")] private static extern bool DrawIconEx(nint context, int x, int y, nint icon, int width, int height, uint step, nint brush, uint flags);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(nint thing);
}
