namespace Pairly.Continuity.MediaEngine;

/// <summary>Between a picture the phone sees and the screen it shows. Also part of Pairly Remote.</summary>
public static class FrameMap
{
    /// <summary>The smallest box around all of them.</summary>
    public static (int Left, int Top, int Width, int Height) Around(IEnumerable<(int Left, int Top, int Width, int Height)> boxes)
    {
        var all = boxes.ToArray();
        var (left, top) = (all.Min(box => box.Left), all.Min(box => box.Top));
        return (left, top, all.Max(box => box.Left + box.Width) - left, all.Max(box => box.Top + box.Height) - top);
    }

    /// <summary>
    /// Maps a point in the video frame to the screen. The window sits letterboxed inside the frame
    /// with the shape of <paramref name="content"/>; <paramref name="window"/> is where it is now.
    /// </summary>
    public static (int X, int Y) ToScreen(int x, int y, int frameWidth, int frameHeight,
        (int Width, int Height) content, (int Left, int Top, int Width, int Height) window)
    {
        var scale = Math.Min((double)frameWidth / content.Width, (double)frameHeight / content.Height);
        var fitWidth = content.Width * scale;
        var fitHeight = content.Height * scale;
        var fx = Math.Clamp((x - (frameWidth - fitWidth) / 2) / fitWidth, 0, 1);
        var fy = Math.Clamp((y - (frameHeight - fitHeight) / 2) / fitHeight, 0, 1);
        return ((int)Math.Round(window.Left + fx * (window.Width - 1)), (int)Math.Round(window.Top + fy * (window.Height - 1)));
    }
}
