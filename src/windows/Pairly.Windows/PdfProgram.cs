using System.Runtime.InteropServices;
using System.Text;

namespace Pairly.Windows;

/// <summary>The program Windows opens PDFs with.</summary>
internal static class PdfProgram
{
    /// <summary>Its short name for a button, or null when Windows knows none.</summary>
    public static string? Name()
    {
        uint length = 256;
        var name = new StringBuilder((int)length);
        if (AssocQueryString(0, 4 /* ASSOCSTR_FRIENDLYAPPNAME */, ".pdf", "open", name, ref length) != 0 || name.Length == 0) return null;
        var text = name.ToString();
        return text.StartsWith("Adobe Acrobat", StringComparison.OrdinalIgnoreCase) ? "Acrobat" : text.Length > 24 ? null : text;
    }

    [DllImport("shlwapi.dll", CharSet = CharSet.Unicode)]
    private static extern int AssocQueryString(uint flags, int what, string assoc, string? extra, StringBuilder result, ref uint length);
}
