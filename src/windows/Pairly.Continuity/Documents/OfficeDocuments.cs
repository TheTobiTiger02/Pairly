using System.Runtime.InteropServices;
using Microsoft.Win32;
using Pairly.Continuity.MediaEngine;

namespace Pairly.Continuity.Documents;

/// <summary>Word, Excel and PowerPoint say themselves which file a window shows, and can save it first.</summary>
public static class OfficeDocuments
{
    private static readonly Dictionary<string, (string ProgId, string List, Func<dynamic, nint> Window)> Apps = new(StringComparer.OrdinalIgnoreCase)
    {
        ["WINWORD"] = ("Word.Application", "Documents", document => (nint)(int)document.ActiveWindow.Hwnd),
        ["EXCEL"] = ("Excel.Application", "Workbooks", book => (nint)(int)book.Windows[1].Hwnd),
        ["POWERPNT"] = ("PowerPoint.Application", "Presentations", slides => (nint)(int)slides.Windows[1].HWND)
    };

    public static bool Handles(string processName) => Apps.ContainsKey(processName);

    /// <summary>The file and whether it has changes that are not saved yet.</summary>
    public static (string Path, bool Unsaved)? Find(WindowInfo window) =>
        With(window, document => LocalPath((string)document.FullName) is { } path && DocumentStore.IsDocument(path)
            ? ((string, bool)?)(path, !IsSaved(document)) : null);

    public static void Save(WindowInfo window) => With<object>(window, document => { if (!IsSaved(document)) document.Save(); return null; });

    // Excel and Word answer with a boolean, PowerPoint with -1 or 0.
    private static bool IsSaved(dynamic document) => Convert.ToBoolean((object)document.Saved);

    private static T? With<T>(WindowInfo window, Func<dynamic, T?> use)
    {
        try
        {
            var (id, list, handle) = Apps[window.ProcessName];
            if (CLSIDFromProgID(id, out var type) != 0 || GetActiveObject(ref type, 0, out var found) != 0) return default;
            dynamic app = found;
            dynamic documents = list switch { "Documents" => app.Documents, "Workbooks" => app.Workbooks, _ => app.Presentations };
            foreach (dynamic document in documents)
                if (handle(document) == window.Handle) return use(document);
        }
        // Busy with a dialog, protected view, or a version that answers differently.
        catch (Exception ex) when (ex is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException or InvalidOperationException) { }
        return default;
    }

    /// <summary>Office names a synced file by its address on OneDrive or SharePoint; the registry says which folder that is here.</summary>
    private static string? LocalPath(string name)
    {
        if (!name.StartsWith("http", StringComparison.OrdinalIgnoreCase)) return File.Exists(name) ? name : null;
        using var providers = Registry.CurrentUser.OpenSubKey(@"Software\SyncEngines\Providers\OneDrive");
        return providers is null ? null : providers.GetSubKeyNames().Select(key =>
        {
            using var mount = providers.OpenSubKey(key);
            return Mounted(name, mount?.GetValue("UrlNamespace") as string, mount?.GetValue("MountPoint") as string);
        }).FirstOrDefault(path => path is not null && File.Exists(path));
    }

    public static string? Mounted(string address, string? root, string? folder)
    {
        if (string.IsNullOrEmpty(root) || string.IsNullOrEmpty(folder)) return null;
        root = root.TrimEnd('/') + "/";
        if (!address.StartsWith(root, StringComparison.OrdinalIgnoreCase)) return null;
        var rest = Uri.UnescapeDataString(address[root.Length..]);
        // A personal OneDrive puts the account's id in front.
        if (root.Contains("d.docs.live.net", StringComparison.OrdinalIgnoreCase) && root.Count(c => c == '/') < 4) rest = rest[(rest.IndexOf('/') + 1)..];
        return Path.Combine(folder, rest.Replace('/', Path.DirectorySeparatorChar));
    }

    [DllImport("ole32.dll", CharSet = CharSet.Unicode)]
    private static extern int CLSIDFromProgID(string id, out Guid type);
    [DllImport("oleaut32.dll")]
    private static extern int GetActiveObject(ref Guid type, nint reserved, [MarshalAs(UnmanagedType.IUnknown)] out object found);
}
