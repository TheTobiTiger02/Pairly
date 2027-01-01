using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using Pairly.Continuity.Documents;
using Pairly.Continuity.MediaEngine;
using Pairly.Windows.Localization;
using Button = System.Windows.Controls.Button;
using Color = System.Windows.Media.Color;
using Cursors = System.Windows.Input.Cursors;

namespace Pairly.Windows;

/// <summary>
/// A small button in the title bar of a program that shows a PDF. It belongs to Pairly and only
/// lies over the other window while that one is in front, in a spot the title bar leaves empty.
/// Nothing is put into the other program.
/// </summary>
internal sealed class DocumentButton : IDisposable
{
    // Segoe Fluent Icons.
    private const char PhoneIcon = (char)0xE8EA, DownIcon = (char)0xE70D, CheckIcon = (char)0xE73E;

    private readonly Window _window;
    private readonly TextBlock _label;
    private readonly Button _send, _more;
    private readonly DispatcherTimer _settle = new() { Interval = TimeSpan.FromMilliseconds(180) };
    private readonly WinEventProc _callback;
    private readonly IntPtr _foregroundHook;
    private IntPtr _windowHook, _nameHook;
    private WindowInfo? _target;
    private Frame _frame;
    private string? _path;
    private int _look;
    private bool _menuOpen, _busy;

    /// <summary>The devices a document can go to right now, the likely one first.</summary>
    public required Func<IReadOnlyList<(string Id, string Name)>> Devices { get; init; }

    /// <summary>Whether the button may appear on this program's windows.</summary>
    public required Func<string, bool> Wanted { get; init; }

    /// <summary>Sends what the window shows to a device. True when it is on its way.</summary>
    public required Func<WindowInfo, string, Task<bool>> Send { get; init; }
    public required Action<string> HideIn { get; init; }

    public DocumentButton()
    {
        var ink = new SolidColorBrush(Color.FromRgb(0x1E, 0x1B, 0x2E));
        var lilac = new SolidColorBrush(Color.FromRgb(0xC4, 0xB5, 0xFD));
        _label = new TextBlock { FontSize = 12, FontWeight = FontWeights.SemiBold, Foreground = ink, VerticalAlignment = VerticalAlignment.Center, MaxWidth = 150, TextTrimming = TextTrimming.CharacterEllipsis };
        TextBlock Glyph(char icon, double size) => new() { Text = icon.ToString(), FontSize = size, Foreground = ink, VerticalAlignment = VerticalAlignment.Center, FontFamily = (System.Windows.Media.FontFamily)System.Windows.Application.Current.FindResource("IconFontFamily") };
        var phone = Glyph(PhoneIcon, 12);
        phone.Margin = new Thickness(0, 0, 5, 0);
        _send = Part(new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, Children = { phone, _label } }, new Thickness(8, 0, 7, 0), new CornerRadius(4, 0, 0, 4), lilac);
        _more = Part(Glyph(DownIcon, 9), new Thickness(6, 0, 7, 0), new CornerRadius(0, 4, 4, 0), lilac);
        _more.Margin = new Thickness(1, 0, 0, 0);
        System.Windows.Automation.AutomationProperties.SetName(_more, Tr("Other device or hide", "Anderes Gerät oder ausblenden"));
        _send.Click += async (_, _) => { if (Devices!() is [var first, ..]) await SendAsync(first.Id); };
        _more.Click += (_, _) => OpenMenu();
        _window = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = System.Windows.Media.Brushes.Transparent, ResizeMode = ResizeMode.NoResize,
            ShowInTaskbar = false, ShowActivated = false, Topmost = true, SizeToContent = SizeToContent.WidthAndHeight, Title = "Pairly",
            // Windows makes no window this low: what is left over stays empty below.
            Content = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, Height = 24, VerticalAlignment = VerticalAlignment.Top, HorizontalAlignment = System.Windows.HorizontalAlignment.Left, Children = { _send, _more } }
        };
        // Without this the click itself would take the other program out of the front.
        var handle = new WindowInteropHelper(_window).EnsureHandle();
        SetWindowLongPtr(handle, -20, GetWindowLongPtr(handle, -20) | 0x08000000 /* NOACTIVATE */ | 0x80 /* TOOLWINDOW */);
        _settle.Tick += async (_, _) => { _settle.Stop(); await LookAsync(); };
        _callback = Happened;
        _foregroundHook = SetWinEventHook(3, 3, IntPtr.Zero, _callback, 0, 0, 0);
        _window.Dispatcher.BeginInvoke(Refresh, DispatcherPriority.ApplicationIdle);
    }

    private static string Tr(string en, string de) => LocalizationSource.Instance.Culture.TwoLetterISOLanguageName == "de" ? de : en;

    private static Button Part(UIElement content, Thickness padding, CornerRadius corners, System.Windows.Media.Brush fill)
    {
        var chrome = new FrameworkElementFactory(typeof(Border), "Chrome");
        chrome.SetValue(Border.BackgroundProperty, fill);
        chrome.SetValue(Border.CornerRadiusProperty, corners);
        chrome.SetValue(Border.PaddingProperty, padding);
        chrome.AppendChild(new FrameworkElementFactory(typeof(ContentPresenter)));
        var template = new ControlTemplate(typeof(Button)) { VisualTree = chrome };
        var over = new Trigger { Property = UIElement.IsMouseOverProperty, Value = true };
        over.Setters.Add(new Setter(Border.BackgroundProperty, new SolidColorBrush(Color.FromRgb(0xD6, 0xCB, 0xFF)), "Chrome"));
        template.Triggers.Add(over);
        var pressed = new Trigger { Property = Button.IsPressedProperty, Value = true };
        pressed.Setters.Add(new Setter(Border.BackgroundProperty, new SolidColorBrush(Color.FromRgb(0xAC, 0x9A, 0xF0)), "Chrome"));
        template.Triggers.Add(pressed);
        return new Button { Content = content, Template = template, Focusable = false, Cursor = Cursors.Hand };
    }

    /// <summary>A device came or went, or a setting changed.</summary>
    public void Refresh() => Follow(GetForegroundWindow());

    private void Follow(IntPtr window)
    {
        if (_menuOpen || window == new WindowInteropHelper(_window).Handle) return;
        if (_target?.Handle != window) Release();
        if (Devices().Count == 0 || DesktopWindows.Describe(window) is not { } target || target.ProcessId == Environment.ProcessId || !ShowsPdf(target) || !Wanted(target.ProcessName))
        {
            Release();
            return;
        }

        if (_target is null)
        {
            var thread = GetWindowThreadProcessId(window, out var process);
            _windowHook = SetWinEventHook(0x800B, 0x800B, IntPtr.Zero, _callback, process, thread, 0);
            _nameHook = SetWinEventHook(0x800C, 0x800C, IntPtr.Zero, _callback, process, thread, 0);
        }

        _target = target;
        Soon();
    }

    /// <summary>Cheap enough for every change of window; which file it is comes later.</summary>
    private static bool ShowsPdf(WindowInfo window) =>
        window.Title.Contains(".pdf", StringComparison.OrdinalIgnoreCase) || window.ProcessName.StartsWith("Acro", StringComparison.OrdinalIgnoreCase);

    private void Release()
    {
        _look++;
        _settle.Stop();
        if (_windowHook != IntPtr.Zero) UnhookWinEvent(_windowHook);
        if (_nameHook != IntPtr.Zero) UnhookWinEvent(_nameHook);
        (_windowHook, _nameHook, _target, _path) = (IntPtr.Zero, IntPtr.Zero, null, null);
        _window.Hide();
    }

    private void Soon() { _settle.Stop(); _settle.Start(); }

    private void Happened(IntPtr hook, uint what, IntPtr window, int item, int child, uint thread, uint time)
    {
        if (what == 3) { Follow(window); return; }
        if (item != 0 || _target is not { } target || window != target.Handle || _menuOpen) return;
        if (what == 0x800C)
        {
            // Another tab. Until it is clear which file that is, the button must not promise the old one.
            if (DesktopWindows.Describe(window) is not { } now) return;
            _target = now;
            if (_path is null || !DocumentFinder.Names(now.Title, _path)) { _path = null; _window.Hide(); }
            Soon();
            return;
        }

        var frame = FrameOf(window);
        if (frame == _frame) return;
        if (_window.IsVisible && frame.Width == _frame.Width && frame.Height == _frame.Height)
        {
            GetWindowRect(new WindowInteropHelper(_window).Handle, out var here);
            SetWindowPos(new WindowInteropHelper(_window).Handle, IntPtr.Zero, here.Left + frame.Left - _frame.Left, here.Top + frame.Top - _frame.Top, 0, 0, 0x1 | 0x4 | 0x10);
            _frame = frame;
            return;
        }

        _window.Hide();
        Soon();
    }

    private async Task LookAsync()
    {
        if (_target is not { } target || _busy) return;
        var look = ++_look;
        if (DesktopWindows.Describe(target.Handle) is not { } now) { Release(); return; }
        _target = target = now;
        string? path = null;
        if (ShowsPdf(target))
        {
            try { path = await Task.Run(() => DocumentFinder.Find(target)); }
            catch (Exception ex) { System.Diagnostics.Debug.WriteLine(ex); }
        }

        if (look != _look || _menuOpen) return;
        _path = path is not null && System.IO.Path.GetExtension(path).Equals(".pdf", StringComparison.OrdinalIgnoreCase) ? path : null;
        if (_path is null || Devices() is not [var first, ..] || GetForegroundWindow() != target.Handle) { _window.Hide(); return; }
        Name(first.Name);
        if (_window.IsVisible && FrameOf(target.Handle) == _frame) return;
        await PlaceAsync(target, look);
    }

    private void Name(string device)
    {
        _label.Text = device;
        var tip = Tr("Write on it on ", "Darauf schreiben auf ") + device;
        _send.ToolTip = tip;
        System.Windows.Automation.AutomationProperties.SetName(_send, tip);
    }

    private async Task PlaceAsync(WindowInfo target, int look)
    {
        // The picture of the title bar must not have the button in it.
        if (_window.IsVisible) { _window.Hide(); await Task.Delay(60); }
        if (look != _look || IsIconic(target.Handle)) return;
        _frame = FrameOf(target.Handle);
        var scale = GetDpiForWindow(target.Handle) / 96.0;
        GetWindowRect(target.Handle, out var outer);
        // Left of minimize, maximize and close. Without a caption there are none: full screen.
        if ((GetWindowLongPtr(target.Handle, -16) & 0x00C00000) != 0x00C00000) return;
        var has = DwmGetWindowAttribute(target.Handle, 5, out Rect buttons, 16) == 0 && buttons.Right > buttons.Left;
        var right = has ? outer.Left + buttons.Left : _frame.Left + _frame.Width - (int)(3 * 46 * scale);
        var bar = has ? Math.Clamp(buttons.Bottom - buttons.Top, (int)(28 * scale), (int)(48 * scale)) : (int)(32 * scale);
        var top = Math.Max(_frame.Top, has ? outer.Top + buttons.Top : _frame.Top);
        var content = (FrameworkElement)_window.Content;
        // A new name reaches the outer parts only with the next layout pass, which a hidden window has not had.
        for (DependencyObject? part = _label; part is UIElement element && part != _window; part = VisualTreeHelper.GetParent(part)) element.InvalidateMeasure();
        content.Measure(new System.Windows.Size(double.PositiveInfinity, double.PositiveInfinity));
        var (width, height) = ((int)Math.Ceiling(content.DesiredSize.Width * scale), (int)Math.Ceiling(24 * scale));
        var left = _frame.Left + _frame.Width / 4;
        var gap = (int)(6 * scale);
        var band = (int)(20 * scale);
        if (right - left < width + 2 * gap) return;
        int x;
        try
        {
            using var strip = new System.Drawing.Bitmap(right - left, band, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
            using (var draw = System.Drawing.Graphics.FromImage(strip)) draw.CopyFromScreen(left, top + (bar - band) / 2, 0, 0, strip.Size);
            var bits = strip.LockBits(new System.Drawing.Rectangle(0, 0, strip.Width, strip.Height), System.Drawing.Imaging.ImageLockMode.ReadOnly, strip.PixelFormat);
            var pixels = new int[strip.Width * strip.Height];
            Marshal.Copy(bits.Scan0, pixels, 0, pixels.Length);
            strip.UnlockBits(bits);
            x = TitleBarSpace.Find(pixels, strip.Width, strip.Height, width + 2 * gap);
        }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or ArgumentException or ExternalException) { return; }

        if (x < 0 || GetForegroundWindow() != target.Handle) return;
        var handle = new WindowInteropHelper(_window).Handle;
        SetWindowPos(handle, new IntPtr(-1), left + x + gap, top + (bar - height) / 2, 0, 0, 0x1 | 0x10);
        _window.Show();
        // Showing it on a monitor with another scale may move it.
        SetWindowPos(handle, new IntPtr(-1), left + x + gap, top + (bar - height) / 2, 0, 0, 0x1 | 0x10);
    }

    private void OpenMenu()
    {
        if (_target is not { } target) return;
        var menu = new ContextMenu { PlacementTarget = _more, Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom, VerticalOffset = 4 };
        var devices = Devices();
        foreach (var (id, name) in devices)
        {
            var item = new MenuItem { Header = new TextBlock { Text = name }, Icon = id == devices[0].Id ? CheckIcon.ToString() : " " };
            item.Click += async (_, _) => await SendAsync(id);
            menu.Items.Add(item);
        }

        menu.Items.Add(new Separator());
        var hide = new MenuItem { Header = new TextBlock { Text = Tr("Hide in ", "Ausblenden in ") + ProgramName(target.ProcessName) }, Icon = " " };
        hide.Click += (_, _) => HideIn(target.ProcessName);
        menu.Items.Add(hide);
        _menuOpen = true;
        menu.Closed += (_, _) =>
        {
            _menuOpen = false;
            if (GetForegroundWindow() == new WindowInteropHelper(_window).Handle) SetForegroundWindow(target.Handle);
            // The click on an entry comes after this.
            _window.Dispatcher.BeginInvoke(Refresh, DispatcherPriority.Background);
        };
        // A menu only closes on a click elsewhere when its window is the one in front.
        SetForegroundWindow(new WindowInteropHelper(_window).Handle);
        menu.IsOpen = true;
    }

    public static string ProgramName(string process) => process.StartsWith("Acro", StringComparison.OrdinalIgnoreCase) ? "Acrobat" : process;

    private async Task SendAsync(string device)
    {
        if (_target is not { } target || _busy) return;
        _busy = true;
        try
        {
            if (!await Send(target, device)) return;
            _label.MinWidth = _label.ActualWidth;
            _label.Text = Tr("Sent", "Gesendet");
            await Task.Delay(1800);
        }
        finally
        {
            _busy = false;
            _label.MinWidth = 0;
            _window.Hide();
            Refresh();
        }
    }

    public void Dispose()
    {
        Release();
        UnhookWinEvent(_foregroundHook);
        _window.Close();
    }

    private static Frame FrameOf(IntPtr window)
    {
        if (DwmGetWindowAttribute(window, 9, out Rect frame, 16) != 0) GetWindowRect(window, out frame);
        return new Frame(frame.Left, frame.Top, frame.Right - frame.Left, frame.Bottom - frame.Top);
    }

    private readonly record struct Frame(int Left, int Top, int Width, int Height);

    [StructLayout(LayoutKind.Sequential)]
    private struct Rect { public int Left, Top, Right, Bottom; }

    private delegate void WinEventProc(IntPtr hook, uint what, IntPtr window, int item, int child, uint thread, uint time);
    [DllImport("user32.dll")] private static extern IntPtr SetWinEventHook(uint from, uint to, IntPtr module, WinEventProc callback, uint process, uint thread, uint flags);
    [DllImport("user32.dll")] private static extern bool UnhookWinEvent(IntPtr hook);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint process);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr window, out Rect rect);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern long GetWindowLongPtr(IntPtr window, int index);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")] private static extern long SetWindowLongPtr(IntPtr window, int index, long value);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr window, int attribute, out Rect value, int size);
}
