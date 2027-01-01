using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace Pairly.Continuity.MediaEngine;

/// <summary>Icons and small still pictures of windows, for the phone's list of what is open.</summary>
public static class WindowPictures
{
    private const int IconSize = 48;

    /// <summary>The window's own icon as a PNG, or null when it has none.</summary>
    public static byte[]? Icon(WindowInfo window)
    {
        try
        {
            var handle = AskWindow(window.Handle, 0x7F /* WM_GETICON */, 1 /* ICON_BIG */);
            if (handle == IntPtr.Zero) handle = GetClassLongPtr(window.Handle, -14 /* GCLP_HICON */);
            using var icon = handle != IntPtr.Zero ? (Icon)System.Drawing.Icon.FromHandle(handle).Clone() : FileIcon(window.ProcessId);
            if (icon is null) return null;
            using var source = icon.ToBitmap();
            using var target = new Bitmap(IconSize, IconSize, PixelFormat.Format32bppArgb);
            Draw(source, new Rectangle(0, 0, source.Width, source.Height), target);
            return Encode(target, ImageFormat.Png);
        }
        catch (Exception ex) when (IsPictureProblem(ex))
        {
            return null;
        }
    }

    /// <summary>
    /// What the window shows now as a small JPEG, or null when it is minimised, not responding or
    /// will not draw itself.
    /// </summary>
    public static byte[]? Preview(IntPtr window, int maxWidth = 360, int maxHeight = 270)
    {
        if (IsIconic(window) || IsHungAppWindow(window) || !GetWindowRect(window, out var bounds)) return null;
        var width = bounds.Right - bounds.Left;
        var height = bounds.Bottom - bounds.Top;
        if (width < 40 || height < 40 || width > 16384 || height > 16384) return null;
        try
        {
            using var full = new Bitmap(width, height, PixelFormat.Format32bppRgb);
            using (var graphics = Graphics.FromImage(full))
            {
                var hdc = graphics.GetHdc();
                try
                {
                    // 2 = PW_RENDERFULLCONTENT: also windows that are covered or drawn by the GPU.
                    if (!PrintWindow(window, hdc, 2)) return null;
                }
                finally { graphics.ReleaseHdc(hdc); }
            }

            // The invisible resize border around a window would show up as a black edge.
            var visible = new Rectangle(0, 0, width, height);
            if (DwmGetWindowAttribute(window, 9 /* DWMWA_EXTENDED_FRAME_BOUNDS */, out var frame, Marshal.SizeOf<Rect>()) == 0)
            {
                visible.Intersect(Rectangle.FromLTRB(
                    frame.Left - bounds.Left, frame.Top - bounds.Top, frame.Right - bounds.Left, frame.Bottom - bounds.Top));
            }

            return visible.Width < 40 || visible.Height < 40 ? null : Shrink(full, visible, maxWidth, maxHeight);
        }
        catch (Exception ex) when (IsPictureProblem(ex))
        {
            return null;
        }
    }

    /// <summary>The main screen as a small JPEG.</summary>
    public static byte[]? Desktop(int maxWidth = 360, int maxHeight = 270)
    {
        return Screen((0, 0, GetSystemMetrics(0), GetSystemMetrics(1)), maxWidth, maxHeight);
    }

    /// <summary>A part of the desktop, usually one monitor, as a small JPEG.</summary>
    public static byte[]? Screen((int Left, int Top, int Width, int Height) bounds, int maxWidth, int maxHeight)
    {
        var (left, top, width, height) = bounds;
        if (width <= 0 || height <= 0) return null;
        try
        {
            using var full = new Bitmap(width, height, PixelFormat.Format32bppRgb);
            using (var graphics = Graphics.FromImage(full)) graphics.CopyFromScreen(left, top, 0, 0, full.Size);
            return Shrink(full, new Rectangle(0, 0, width, height), maxWidth, maxHeight);
        }
        catch (Exception ex) when (IsPictureProblem(ex))
        {
            return null;
        }
    }

    private static byte[] Shrink(Bitmap source, Rectangle part, int maxWidth, int maxHeight)
    {
        var scale = Math.Min(1, Math.Min((double)maxWidth / part.Width, (double)maxHeight / part.Height));
        using var target = new Bitmap(Math.Max(1, (int)(part.Width * scale)), Math.Max(1, (int)(part.Height * scale)), PixelFormat.Format24bppRgb);
        Draw(source, part, target);
        return Encode(target, ImageFormat.Jpeg);
    }

    private static void Draw(Bitmap source, Rectangle part, Bitmap target)
    {
        using var graphics = Graphics.FromImage(target);
        graphics.InterpolationMode = InterpolationMode.HighQualityBicubic;
        graphics.PixelOffsetMode = PixelOffsetMode.HighQuality;
        graphics.DrawImage(source, new Rectangle(0, 0, target.Width, target.Height), part, GraphicsUnit.Pixel);
    }

    private static byte[] Encode(Bitmap bitmap, ImageFormat format)
    {
        using var stream = new MemoryStream();
        if (format.Equals(ImageFormat.Jpeg))
        {
            var codec = ImageCodecInfo.GetImageEncoders().First(encoder => encoder.FormatID == ImageFormat.Jpeg.Guid);
            using var options = new EncoderParameters(1);
            options.Param[0] = new EncoderParameter(Encoder.Quality, 72L);
            bitmap.Save(stream, codec, options);
        }
        else bitmap.Save(stream, format);
        return stream.ToArray();
    }

    private static Icon? FileIcon(int processId)
    {
        using var process = System.Diagnostics.Process.GetProcessById(processId);
        return process.MainModule?.FileName is { } path ? System.Drawing.Icon.ExtractAssociatedIcon(path) : null;
    }

    private static bool IsPictureProblem(Exception ex) =>
        ex is ExternalException or ArgumentException or InvalidOperationException or IOException or System.ComponentModel.Win32Exception or OutOfMemoryException;

    private static IntPtr AskWindow(IntPtr window, uint message, nint parameter) =>
        SendMessageTimeout(window, message, parameter, 0, 2 /* SMTO_ABORTIFHUNG */, 100, out var result) != IntPtr.Zero ? result : IntPtr.Zero;

    [StructLayout(LayoutKind.Sequential)]
    private struct Rect { public int Left, Top, Right, Bottom; }

    [DllImport("user32.dll")] private static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr hWnd, out Rect rect);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern bool IsHungAppWindow(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern int GetSystemMetrics(int index);
    [DllImport("user32.dll", EntryPoint = "GetClassLongPtrW")] private static extern IntPtr GetClassLongPtr(IntPtr hWnd, int index);
    [DllImport("user32.dll", EntryPoint = "SendMessageTimeoutW")]
    private static extern IntPtr SendMessageTimeout(IntPtr hWnd, uint message, nint wParam, nint lParam, uint flags, uint timeout, out IntPtr result);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr hWnd, int attribute, out Rect value, int size);
}
