using System.IO;
using System.Windows;
using DragEventArgs = System.Windows.DragEventArgs;
using DataFormats = System.Windows.DataFormats;
using DragDropEffects = System.Windows.DragDropEffects;

using Pairly.Windows.Localization;

namespace Pairly.Windows;

/// <summary>
/// PC-to-phone file sending: the "Send files..." button and drag and drop onto the main window or
/// a mirror window. Files land in the phone's Downloads/Pairly folder.
/// </summary>
public partial class MainWindow
{
    private readonly SemaphoreSlim _sendGate = new(1, 1);

    private void SendFiles_Click(object sender, RoutedEventArgs e)
    {
        if (DevicesList.SelectedItem is not DeviceViewModel device)
        {
            StatusText.Text = L.T("select_a_phone_first");
            return;
        }

        var dialog = new Microsoft.Win32.OpenFileDialog
        {
            Title = L.F("send_files_to", device.DisplayName),
            Multiselect = true,
            CheckFileExists = true
        };
        if (dialog.ShowDialog(this) == true)
        {
            _ = SendFilesAsync(device.DeviceId, device.DisplayName, dialog.FileNames);
        }
    }

    private void MainWindow_DragOver(object sender, DragEventArgs e)
    {
        // Files dragged out of this window come from the phone; they are not sent back to it.
        var accepts = !_draggingOut && e.Data.GetDataPresent(DataFormats.FileDrop) && DevicesList.SelectedItem is DeviceViewModel;
        e.Effects = accepts ? DragDropEffects.Copy : DragDropEffects.None;
        // Says where the files will go before they are let go.
        DropOverlay.Visibility = accepts ? Visibility.Visible : Visibility.Collapsed;
        if (accepts && DevicesList.SelectedItem is DeviceViewModel target)
        {
            DropOverlayText.Text = L.F("drop_to_send", target.DisplayName);
            DropOverlayDetail.Text = DropsIntoOpenFolder ? L.F("drop_into_folder_detail", _currentStoragePath) : L.T("drop_to_send_detail");
        }
        e.Handled = true;
    }

    private void MainWindow_DragLeave(object sender, DragEventArgs e) => DropOverlay.Visibility = Visibility.Collapsed;

    private void MainWindow_Drop(object sender, DragEventArgs e)
    {
        DropOverlay.Visibility = Visibility.Collapsed;
        if (!_draggingOut && e.Data.GetData(DataFormats.FileDrop) is string[] { Length: > 0 } files
            && DevicesList.SelectedItem is DeviceViewModel device)
        {
            _ = DropsIntoOpenFolder ? UploadToOpenFolderAsync(device.DeviceId, device.DisplayName, files) : SendFilesAsync(device.DeviceId, device.DisplayName, files);
        }
    }

    /// <param name="targetPath">A folder in the phone's storage; null sends to its Downloads.</param>
    private async Task SendFilesAsync(string deviceId, string deviceName, IReadOnlyList<string> paths, string? targetPath = null)
    {
        var push = _embeddedServer.FilePush;
        if (push is null)
        {
            StatusText.Text = L.T("the_host_is_not_running_so_files_cannot_be_s");
            return;
        }

        // Folders are skipped rather than walked: sending a whole tree by accident is worse than
        // asking the user to pick the files.
        var files = paths.Where(File.Exists).ToArray();
        var skipped = paths.Count - files.Length;
        if (files.Length == 0)
        {
            StatusText.Text = L.T("only_files_can_be_sent_not_folders");
            return;
        }

        // One file at a time; what is picked meanwhile waits in the list.
        var queue = files.Select(path =>
        {
            var stop = new CancellationTokenSource();
            var item = new TransferViewModel(Path.GetFileName(path), toPhone: true) { Cancel = stop.Cancel };
            item.Retry = () => _ = SendFilesAsync(deviceId, deviceName, [path], targetPath);
            item.Wait();
            return (Path: path, Stop: stop, Item: item);
        }).ToArray();
        foreach (var entry in Enumerable.Reverse(queue)) AddTransfer(entry.Item);

        var sent = 0;
        var failures = new List<string>();
        foreach (var (path, stop, item) in queue)
        {
            var entered = false;
            try
            {
                await _sendGate.WaitAsync(stop.Token);
                entered = true;
                item.Start();
                var progress = new Progress<double>(fraction =>
                {
                    if (item.IsRunning) item.Fraction = fraction;
                });
                var outcome = await Task.Run(() => push.PushAsync(deviceId, path, progress, stop.Token, targetPath), stop.Token);
                if (outcome.Succeeded) sent++;
                else failures.Add(outcome.Message);
                item.Finish(outcome.Succeeded ? TransferState.Done : stop.IsCancellationRequested ? TransferState.Cancelled : TransferState.Failed, outcome.Message);
                if (files.Length == 1)
                {
                    StatusText.Text = !outcome.Succeeded ? outcome.Message
                        : targetPath is null ? L.F("file_sent_to_downloads", item.FileName, deviceName) : L.F("file_uploaded_to", item.FileName, targetPath);
                }
            }
            catch (OperationCanceledException)
            {
                failures.Add(L.T("transfer_cancelled"));
                item.Finish(TransferState.Cancelled);
            }
            catch (Exception ex)
            {
                failures.Add(ex.Message);
                item.Finish(TransferState.Failed, ex.Message);
            }
            finally
            {
                if (entered) _sendGate.Release();
                item.Cancel = null;
                stop.Dispose();
                UpdateTransfers();
            }
        }

        if (files.Length > 1)
        {
            StatusText.Text = failures.Count == 0
                ? (targetPath is null ? L.F("sent_files_to_s_downloads_folder", sent, deviceName) : L.F("files_uploaded_to", sent, targetPath))
                : L.F("sent_of_files", sent, files.Length, failures[0]);
        }

        if (skipped > 0)
        {
            StatusText.Text += L.F("skipped_folder_s", skipped);
        }
    }
}
