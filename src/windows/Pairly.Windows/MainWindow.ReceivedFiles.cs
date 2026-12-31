using System.Diagnostics;
using System.IO;
using System.Windows;
using Pairly.Protocol;
using Pairly.Windows.Localization;

namespace Pairly.Windows;

/// <summary>Files the phone shared with this PC (Android share sheet or the phone's Home → Send).</summary>
public partial class MainWindow
{
    private string? _lastReceivedFolder;

    private void ShowReceivedFile(FileShareReceivedPayload received)
    {
        _lastReceivedFolder = Path.GetDirectoryName(received.FilePath);

        if (_continuity?.Host.Options.AutoOpen == true && _continuity.Host.Sharing(received.DeviceId) && Path.GetExtension(received.FilePath).ToLowerInvariant() is
            ".png" or ".jpg" or ".jpeg" or ".webp" or ".mp4" or ".mp3" or ".wav" or ".pdf")
            StartShell(received.FilePath);
        string[] openFolder = ["folder", _lastReceivedFolder ?? string.Empty];
        ShowPcNotification(L.T("file_received"), L.F("file_received_detail", received.FileName), openFolder, L.T("open_folder"), openFolder);
    }

    private void OpenReceivedFolder_Click(object sender, RoutedEventArgs e)
    {
        var folder = _lastReceivedFolder ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "Pairly");
        Directory.CreateDirectory(folder);
        StartShell(folder);
    }

    private static void StartShell(string target, string? arguments = null)
    {
        try
        {
            Process.Start(new ProcessStartInfo(target) { Arguments = arguments ?? string.Empty, UseShellExecute = true });
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Could not open {target}: {ex.Message}");
        }
    }
}
