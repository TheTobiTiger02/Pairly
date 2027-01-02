using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Threading;
using Button = System.Windows.Controls.Button;
using HorizontalAlignment = System.Windows.HorizontalAlignment;

namespace Pairly.Windows;

/// <summary>
/// Lies over the program that still holds a PDF and says to close it there. In the live window
/// nobody would read it: that one is behind the program by then.
/// </summary>
internal sealed class CloseTabHint
{
    private readonly Window _window;
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromMilliseconds(150) };
    private readonly IntPtr _target;
    private readonly Func<bool> _needed;

    public event Action? Closed;

    /// <param name="needed">Whether the file is still held. Once it is not, this goes by itself.</param>
    public CloseTabHint(IntPtr target, string title, string text, string dismiss, Func<bool> needed)
    {
        (_target, _needed) = (target, needed);
        var heading = new TextBlock { Text = title, FontSize = 14, FontWeight = FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap };
        heading.SetResourceReference(TextBlock.ForegroundProperty, "TextPrimaryBrush");
        var body = new TextBlock { Text = text, FontSize = 12.5, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 3, 0, 0) };
        body.SetResourceReference(TextBlock.ForegroundProperty, "TextSecondaryBrush");
        var close = new Button { Content = dismiss, Focusable = false, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(14, 0, 0, 0) };
        close.SetResourceReference(FrameworkElement.StyleProperty, "SubtleButton");
        close.Click += (_, _) => Close();
        DockPanel.SetDock(close, Dock.Right);
        var card = new Border
        {
            CornerRadius = new CornerRadius(8), BorderThickness = new Thickness(1), Padding = new Thickness(16, 11, 10, 12), MaxWidth = 470,
            Child = new DockPanel { Children = { close, new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { heading, body } } } }
        };
        card.SetResourceReference(Border.BackgroundProperty, "FlyoutBrush");
        card.SetResourceReference(Border.BorderBrushProperty, "AccentBrush");
        _window = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = System.Windows.Media.Brushes.Transparent, ResizeMode = ResizeMode.NoResize,
            ShowInTaskbar = false, ShowActivated = false, Topmost = true, SizeToContent = SizeToContent.WidthAndHeight, Title = title, Content = card,
            HorizontalContentAlignment = HorizontalAlignment.Center
        };
        // A click on it must not take the program out of the front.
        var handle = new WindowInteropHelper(_window).EnsureHandle();
        SetWindowLongPtr(handle, -20, GetWindowLongPtr(handle, -20) | 0x08000000 /* NOACTIVATE */ | 0x80 /* TOOLWINDOW */);
        _timer.Tick += (_, _) => Follow();
        _timer.Start();
        Follow();
    }

    /// <summary>Only while the program is in front, so that it never covers anything else.</summary>
    private void Follow()
    {
        if (!_needed() || !IsWindow(_target)) { Close(); return; }
        if (GetForegroundWindow() != _target || IsIconic(_target)) { _window.Hide(); return; }
        if (!_window.IsVisible) _window.Show();
        if (DwmGetWindowAttribute(_target, 9, out var frame, 16) != 0) GetWindowRect(_target, out frame);
        var handle = new WindowInteropHelper(_window).Handle;
        GetWindowRect(handle, out var here);
        // Below the tabs and the toolbar, where the page begins.
        var x = frame.Left + (frame.Right - frame.Left - (here.Right - here.Left)) / 2;
        var y = frame.Top + (int)(92 * GetDpiForWindow(_target) / 96.0);
        if (here.Left != x || here.Top != y) SetWindowPos(handle, new IntPtr(-1), x, y, 0, 0, 0x1 | 0x10);
    }

    public void Close()
    {
        if (!_timer.IsEnabled) return;
        _timer.Stop();
        _window.Close();
        Closed?.Invoke();
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct Rect { public int Left, Top, Right, Bottom; }

    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool IsWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr window);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(IntPtr window);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr window, out Rect rect);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern long GetWindowLongPtr(IntPtr window, int index);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")] private static extern long SetWindowLongPtr(IntPtr window, int index, long value);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr window, int attribute, out Rect value, int size);
}
