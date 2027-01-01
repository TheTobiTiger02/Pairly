using System.Diagnostics;
using System.Text.RegularExpressions;
using Pairly.Continuity.Media;
using Pairly.Continuity.MediaEngine;

namespace Pairly.Continuity.Documents;

/// <summary>A document that was opened on this PC, and when.</summary>
public sealed record RecentDocument(string Path, DateTime OpenedUtc);

/// <summary>
/// Which file a window shows. Changes come back into that file, so a likely match is not enough:
/// with any doubt the answer is none, and the user picks from the recent documents.
/// </summary>
public static partial class DocumentFinder
{
    private static readonly System.Collections.Concurrent.ConcurrentDictionary<(string Link, DateTime At), string?> Targets = new();

    public static string? Find(WindowInfo window)
    {
        if (OfficeDocuments.Handles(window.ProcessName)) return OfficeDocuments.Find(window)?.Path;
        var named = Recent(200).Where(item => Names(window.Title, item.Path)).ToList();
        if (window.ProcessName.StartsWith("Acro", StringComparison.OrdinalIgnoreCase))
            named.AddRange(AcrobatRecent().Where(path => Names(window.Title, path) && !named.Any(item => item.Path.Equals(path, StringComparison.OrdinalIgnoreCase))).Select(path => new RecentDocument(path, DateTime.MinValue)));
        var started = Started(window.ProcessId);
        if (FromCommandLine(window.ProcessId) is { } given && Names(window.Title, given)) named.Add(new RecentDocument(given, started ?? DateTime.MaxValue));
        return Certain(named, path => FileUsers.Of(path).Contains(window.ProcessId),
            // One process hosts the windows of many Store apps.
            window.ProcessName.Equals("ApplicationFrameHost", StringComparison.OrdinalIgnoreCase) ? null : started);
    }

    /// <summary>
    /// The one file all candidates agree on, if its program has it open now or opened it since it
    /// started. Two files of the same name leave it open which one is shown.
    /// </summary>
    public static string? Certain(IEnumerable<RecentDocument> named, Func<string, bool> isOpen, DateTime? startedUtc)
    {
        var files = named.GroupBy(item => item.Path, StringComparer.OrdinalIgnoreCase).ToArray();
        var open = files.Where(file => isOpen(file.Key)).ToArray();
        if (open.Length > 0) return open.Length == 1 ? open[0].Key : null;
        return files.Length == 1 && startedUtc is { } start && files[0].Max(item => item.OpenedUtc) >= start.AddSeconds(-10) ? files[0].Key : null;
    }

    /// <summary>
    /// Programs put the name first ("Report.pdf - Adobe Acrobat", "Report - Word") or last, seldom
    /// behind other words: those belong to another file's name.
    /// </summary>
    public static bool Names(string title, string path)
    {
        title = title.Trim(' ', '*', '●', '•');
        var name = Path.GetFileName(path);
        var stem = Path.GetFileNameWithoutExtension(path);
        return title.StartsWith(name, StringComparison.OrdinalIgnoreCase) && (title.Length == name.Length || !char.IsLetterOrDigit(title[name.Length]))
            || title.StartsWith(stem, StringComparison.OrdinalIgnoreCase) && (title.Length == stem.Length || Separator().IsMatch(title[stem.Length..]))
            || LastPart().Match(title).Groups[1].Value is { Length: > 0 } last && (last.Equals(name, StringComparison.OrdinalIgnoreCase) || last.Equals(stem, StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>What Windows lists as recently opened, newest first, as far as it is still there.</summary>
    public static IReadOnlyList<RecentDocument> Recent(int links = 60)
    {
        var folder = Environment.GetFolderPath(Environment.SpecialFolder.Recent);
        if (!Directory.Exists(folder)) return [];
        return new DirectoryInfo(folder).EnumerateFiles("*.lnk").OrderByDescending(link => link.LastWriteTimeUtc).Take(links)
            .Select(link => (link.LastWriteTimeUtc, Target: Targets.GetOrAdd((link.FullName, link.LastWriteTimeUtc), key => LocalFiles.ShortcutTarget(key.Link))))
            .Where(item => item.Target is { Length: > 0 } target && DocumentStore.IsDocument(target) && File.Exists(target))
            .Select(item => new RecentDocument(Path.GetFullPath(item.Target!), item.LastWriteTimeUtc))
            .DistinctBy(item => item.Path, StringComparer.OrdinalIgnoreCase).ToArray();
    }

    /// <summary>Acrobat's own list of recent files. It also has those that Windows does not list.</summary>
    private static IEnumerable<string> AcrobatRecent()
    {
        foreach (var product in new[] { "Adobe Acrobat", "Acrobat Reader" })
        {
            using var list = Microsoft.Win32.Registry.CurrentUser.OpenSubKey($@"Software\Adobe\{product}\DC\AVGeneral\cRecentFiles");
            foreach (var entry in list?.GetSubKeyNames() ?? [])
            {
                using var file = list!.OpenSubKey(entry);
                if (file?.GetValue("tDIText") is string text && FromAcrobat(text) is { } path && DocumentStore.IsDocument(path) && File.Exists(path)) yield return path;
            }
        }
    }

    /// <summary>"/C/Notes/Sheet 4.pdf" is how Acrobat writes C:\Notes\Sheet 4.pdf.</summary>
    public static string? FromAcrobat(string text) => text is ['/', var drive, '/', ..] && char.IsAsciiLetter(drive) ? $"{drive}:{text[2..].Replace('/', '\\')}" : null;

    private static string? FromCommandLine(int processId) =>
        LocalFiles.SplitArguments(LocalFiles.CommandLine(processId)).Skip(1)
            .LastOrDefault(part => DocumentStore.IsDocument(part) && Path.IsPathFullyQualified(part) && File.Exists(part));

    private static DateTime? Started(int processId)
    {
        try { using var process = Process.GetProcessById(processId); return process.StartTime.ToUniversalTime(); }
        catch (Exception ex) when (ex is ArgumentException or InvalidOperationException or System.ComponentModel.Win32Exception) { return null; }
    }

    [GeneratedRegex(@"^\s[-–—|]\s")]
    private static partial Regex Separator();

    [GeneratedRegex(@".*\s[-–—|]\s(.+)$")]
    private static partial Regex LastPart();
}
