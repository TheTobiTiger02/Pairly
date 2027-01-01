namespace Pairly.Continuity.Documents;

/// <summary>Where a title bar has room for a small button: programs put tabs, search fields and icons there.</summary>
public static class TitleBarSpace
{
    private const int Tolerance = 6;

    /// <summary>
    /// The left edge of the rightmost stretch of <paramref name="need"/> columns that are nothing
    /// but background, or -1. Pixels are 0xAARRGGBB, row by row; the background may change slowly
    /// from left to right, as Mica does.
    /// </summary>
    public static int Find(ReadOnlySpan<int> pixels, int width, int height, int need)
    {
        if (need <= 0 || height <= 0 || pixels.Length < width * height) return -1;
        var run = 0;
        for (var x = width - 1; x >= 0; x--)
        {
            var plain = true;
            for (var y = 1; y < height && plain; y++) plain = Near(pixels[y * width + x], pixels[(y - 1) * width + x]);
            if (!plain) { run = 0; continue; }
            run = run > 0 && Near(pixels[x], pixels[x + 1]) ? run + 1 : 1;
            if (run >= need) return x;
        }

        return -1;
    }

    private static bool Near(int a, int b) =>
        Math.Abs((a >> 16 & 255) - (b >> 16 & 255)) <= Tolerance && Math.Abs((a >> 8 & 255) - (b >> 8 & 255)) <= Tolerance && Math.Abs((a & 255) - (b & 255)) <= Tolerance;
}
