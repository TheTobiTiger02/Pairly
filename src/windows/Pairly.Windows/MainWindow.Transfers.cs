using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Windows;
using Pairly.Server;
using Pairly.Windows.Localization;

namespace Pairly.Windows;

/// <summary>Every file on its way between the phone and this PC, with cancel and try again.</summary>
public partial class MainWindow
{
    private const int MaxTransfers = 30;
    private readonly ObservableCollection<TransferViewModel> _transfers = new();

    private void InitializeTransfers()
    {
        TransfersList.ItemsSource = _transfers;
        if (_embeddedServer.FileShares is { } shares)
        {
            shares.Changed += progress => Dispatcher.BeginInvoke(() => OnFileFromPhone(progress));
        }
    }

    private void OnFileFromPhone(FileShareProgress progress)
    {
        var item = _transfers.FirstOrDefault(entry => entry.TransferId == progress.TransferId);
        if (item is null)
        {
            item = AddTransfer(new TransferViewModel(progress.FileName, toPhone: false) { TransferId = progress.TransferId });
            item.Cancel = () => _embeddedServer.FileShares?.Cancel(progress.TransferId);
        }

        item.Fraction = progress.ByteCount > 0 ? (double)progress.Received / progress.ByteCount : 0;
        switch (progress.State)
        {
            case FileShareState.Saved:
                item.SavedPath = progress.SavedPath;
                item.Finish(TransferState.Done);
                break;
            case FileShareState.Failed:
                item.Finish(TransferState.Failed, progress.Reason);
                break;
            case FileShareState.Cancelled:
                item.Finish(TransferState.Cancelled);
                break;
        }

        UpdateTransfers();
    }

    private TransferViewModel AddTransfer(TransferViewModel item)
    {
        _transfers.Insert(0, item);
        while (_transfers.Count > MaxTransfers && _transfers.LastOrDefault(entry => !entry.IsRunning) is { } oldest)
        {
            _transfers.Remove(oldest);
        }

        UpdateTransfers();
        return item;
    }

    private void UpdateTransfers()
    {
        var running = _transfers.Count(item => item.IsRunning);
        TransfersHost.Visibility = _transfers.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        TransfersBadge.Visibility = running == 0 ? Visibility.Collapsed : Visibility.Visible;
        TransfersBadgeText.Text = running.ToString();
        HomeTransfersSection.Visibility = _transfers.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        var newest = _transfers.Take(3).ToArray();
        if (HomeTransfersList.ItemsSource is not TransferViewModel[] shown || !shown.SequenceEqual(newest))
        {
            HomeTransfersList.ItemsSource = newest;
        }
    }

    private void ShowTransfers_Click(object sender, RoutedEventArgs e) => TransfersToggle.IsChecked = true;

    private void ClearTransfers_Click(object sender, RoutedEventArgs e)
    {
        foreach (var item in _transfers.Where(item => !item.IsRunning).ToArray())
        {
            _transfers.Remove(item);
        }

        if (_transfers.Count == 0) TransfersToggle.IsChecked = false;
        UpdateTransfers();
    }

    private void TransferAction_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { Tag: TransferViewModel item })
        {
            return;
        }

        if (item.IsRunning)
        {
            item.Cancel?.Invoke();
        }
        else if (item.State == TransferState.Done && item.SavedPath is { } path)
        {
            // Selects the file in Explorer rather than running whatever was shared.
            if (System.IO.File.Exists(path)) StartShell("explorer.exe", $"/select,\"{path}\"");
        }
        else if (item.Retry is { } retry)
        {
            _transfers.Remove(item);
            UpdateTransfers();
            retry();
        }
    }
}

public enum TransferState { Waiting, Running, Done, Failed, Cancelled }

public sealed class TransferViewModel(string fileName, bool toPhone) : INotifyPropertyChanged
{
    private double _fraction;
    private string? _reason;

    public string? TransferId { get; init; }
    public string FileName { get; } = fileName;
    public string? SavedPath { get; set; }
    public Action? Cancel { get; set; }
    public Action? Retry { get; set; }
    public TransferState State { get; private set; } = TransferState.Running;
    public bool IsRunning => State is TransferState.Waiting or TransferState.Running;

    /// <summary>Upload or download (Segoe Fluent Icons).</summary>
    public string Glyph => toPhone ? "\xE898" : "\xE896";
    public string DirectionText => L.T(toPhone ? "transfer_to_phone" : "transfer_from_phone");

    public double Fraction
    {
        get => _fraction;
        set
        {
            _fraction = Math.Clamp(value, 0, 1);
            Changed();
        }
    }

    public string StatusText => State switch
    {
        TransferState.Waiting => L.T("transfer_waiting"),
        TransferState.Running => L.F("transfer_running", (int)(_fraction * 100)),
        TransferState.Done => L.T("transfer_done"),
        TransferState.Cancelled => L.T("transfer_cancelled"),
        _ => L.F("transfer_failed", _reason ?? string.Empty)
    };

    public string ActionText => IsRunning ? L.T("transfer_cancel")
        : State == TransferState.Done ? L.T("transfer_show") : L.T("transfer_retry");

    public string ActionName => ActionText + ": " + FileName;
    public bool HasAction => IsRunning ? Cancel is not null : State == TransferState.Done ? SavedPath is not null : Retry is not null;

    public void Wait() => Set(TransferState.Waiting);
    public void Start() => Set(TransferState.Running);
    public void Finish(TransferState state, string? reason = null) => Set(state, reason);

    /// <summary>Reads every text again, after progress, a new state or a new language.</summary>
    public void Changed() => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(null));

    private void Set(TransferState state, string? reason = null)
    {
        State = state;
        _reason = reason;
        Changed();
    }

    public event PropertyChangedEventHandler? PropertyChanged;
}
