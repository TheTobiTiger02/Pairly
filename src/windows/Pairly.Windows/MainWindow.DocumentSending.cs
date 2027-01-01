using System.IO;
using Pairly.Continuity;
using Pairly.Continuity.Documents;
using Pairly.Continuity.Handoff;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Windows;

/// <summary>Sending a document from this PC: by shortcut, from the button in its title bar, or by right-click.</summary>
public partial class MainWindow
{
    private DocumentButton? _documentButton;
    private readonly Dictionary<string, DocumentWindow> _documentWindows = [];
    private readonly Dictionary<string, DateTime> _documentWindowsClosed = [];

    /// <summary>A document the Explorer passed on before this window was ready.</summary>
    internal static string? DocumentToSend { get; set; }

    private void StartDocumentSending(ContinuityRuntime runtime)
    {
        var host = runtime.Host;
        host.Documents.Window = () => host.Options.DocumentWindow;
        host.SendAccess();
        host.DeviceConnectionChanged += (_, _) => Dispatcher.BeginInvoke(() => _documentButton?.Refresh());
        runtime.Coordinator.DevicesChanged += () => Dispatcher.BeginInvoke(() => _documentButton?.Refresh());
        ApplyDocumentButton(runtime);
        ApplyDocumentMenu();
        if (DocumentToSend is { } path) { DocumentToSend = null; _ = SendFromExplorerAsync(path); }
    }

    private void ApplyDocumentButton(ContinuityRuntime runtime)
    {
        _documentButton?.Dispose();
        _documentButton = null;
        if (!runtime.Host.Options.DocumentButton || App.ScreenshotDirectory is not null) return;
        _documentButton = new DocumentButton
        {
            Devices = DocumentDevices,
            Wanted = program => !runtime.Host.Options.NoButtonIn.Contains(program, StringComparer.OrdinalIgnoreCase),
            Send = (window, device) => SendWindowAsync(window, device),
            HideIn = program => { runtime.Host.Options.NoButtonIn = [.. runtime.Host.Options.NoButtonIn, program]; runtime.Host.Save(); }
        };
    }

    private void ApplyDocumentMenu()
    {
        if (!_updater.IsEnabled || _continuity is not { } runtime) return;
        DocumentMenu.Set(runtime.Host.Options.DocumentMenu, Tr("Send to phone or tablet (Pairly)", "An Handy oder Tablet senden (Pairly)"));
    }

    private string NameOf(string device) => _continuity!.Host.DeviceNames.Get(device) ?? _continuity.Host.Devices.GetDevice(device)?.DisplayName ?? Tr("The device", "Das Gerät");

    /// <summary>Where a document can go right now, the device used last first.</summary>
    private IReadOnlyList<(string Id, string Name)> DocumentDevices()
    {
        if (_continuity?.Host is not { } host) return [];
        return [.. host.Devices.GetDevices().Where(item => host.ObstacleTo(item.DeviceId) == DocumentObstacle.None)
            .OrderByDescending(item => item.DeviceId == host.Options.LastDocumentDevice).ThenByDescending(item => item.DeviceId == host.Options.DefaultPhone)
            .Select(item => (item.DeviceId, NameOf(item.DeviceId)))];
    }

    private string ObstacleText(string device) => _continuity!.Host.ObstacleTo(device) switch
    {
        DocumentObstacle.NotSharedHere => Tr($"Turn on “Share what is open” for {NameOf(device)} under Continue, What each phone may do.", $"Schalte „Teilen, was offen ist“ für {NameOf(device)} unter Fortsetzen, Was jedes Handy darf ein."),
        DocumentObstacle.NotSharedThere => Tr($"Turn on “Share what’s open with my PC” in Pairly on {NameOf(device)}.", $"Schalte „Offenes mit meinem PC teilen“ in Pairly auf {NameOf(device)} ein."),
        DocumentObstacle.OldApp => Tr($"Update Pairly on {NameOf(device)}.", $"Aktualisiere Pairly auf {NameOf(device)}."),
        _ => Tr($"{NameOf(device)} is not connected. Open Pairly there.", $"{NameOf(device)} ist nicht verbunden. Öffne dort Pairly.")
    };

    /// <summary>From the button, which says "Sent" itself.</summary>
    private async Task<bool> SendWindowAsync(WindowInfo window, string device)
    {
        // The window may show another file by now than when the button appeared.
        var path = await Task.Run(() => DocumentService.Prepare(window));
        if (path is not null) return await SendDocumentAsync(path, device, quiet: true);
        ShowPcNotification(Tr("Nothing was sent", "Nichts wurde gesendet"), Tr("Pairly can't tell which file this window shows. Right-click the file instead.", "Pairly erkennt nicht, welche Datei dieses Fenster zeigt. Klicke stattdessen mit rechts auf die Datei."), ["continue"]);
        return false;
    }

    /// <summary>Sends a document and says what happened. Without a device it goes to the only one there is, or asks.</summary>
    private async Task<bool> SendDocumentAsync(string path, string? device, bool quiet = false)
    {
        if (_continuity is not { } runtime) return false;
        var host = runtime.Host;
        var name = Path.GetFileName(path);
        void Fail(string why) => ShowPcNotification(Tr("Not sent: ", "Nicht gesendet: ") + name, why, ["continue"]);
        try
        {
            if (!DocumentStore.IsDocument(path) || !File.Exists(path)) { Fail(Tr("This file can't be sent as a document.", "Diese Datei lässt sich nicht als Dokument senden.")); return false; }
            var devices = DocumentDevices();
            if (device is not null && devices.All(item => item.Id != device)) { Fail(ObstacleText(device)); return false; }
            if (devices.Count == 0)
            {
                // The one that is closest to working says most about what is missing.
                var paired = host.Devices.GetDevices().OrderByDescending(item => host.ObstacleTo(item.DeviceId)).ThenByDescending(item => item.DeviceId == host.Options.LastDocumentDevice).ToArray();
                Fail(paired.Length == 0 ? Tr("Add a phone or tablet first.", "Füge zuerst ein Handy oder Tablet hinzu.") : ObstacleText(paired[0].DeviceId));
                return false;
            }

            var options = device is null ? devices : [.. devices.Where(item => item.Id == device)];
            if (options.Count > 1 || host.AskAboutDocuments(options[0].Id))
            {
                if (await DocumentPicker.ShowAsync(name, options, host.AskAboutDocuments) is not { } choice) return false;
                device = choice.Device;
                if (choice.MayEdit is { } allow) host.DocumentsAnswered(device, allow);
            }
            else device = options[0].Id;

            if (host.Options.LastDocumentDevice != device) { host.Options.LastDocumentDevice = device; host.Save(); }
            if (await Task.Run(() => host.Documents.Offer(path, device)) is not { } document) { Fail(ObstacleText(device)); return false; }
            if (document.Id is { } id) _documentWindowsClosed.Remove(id);
            var request = Guid.NewGuid().ToString("N");
            WatchSending(runtime, request, device, name);
            await runtime.Coordinator.SendDocumentAsync(device, document, request);
            if (!quiet) ShowPcNotification(name, Tr("Sent to ", "Gesendet an ") + NameOf(device), ["continue"]);
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidOperationException) { Fail(ex.Message); return false; }
    }

    /// <summary>The device may still refuse or fall silent after it was sent.</summary>
    private void WatchSending(ContinuityRuntime runtime, string request, string device, string name)
    {
        void Updated(HandoffEvent item)
        {
            if (item.RequestId != request || item.Status is null && !item.Unconfirmed) return;
            runtime.Coordinator.HandoffUpdated -= Updated;
            if (item.Unconfirmed)
                Dispatcher.BeginInvoke(() => ShowPcNotification(name, NameOf(device) + Tr(" has not answered yet. Check that it is connected, then send it again.", " hat noch nicht geantwortet. Prüfe die Verbindung und sende sie dann noch einmal."), ["continue"]));
            else if (item.Status == HandoffStatus.Failed)
                Dispatcher.BeginInvoke(() => ShowPcNotification(name, Tr("Did not open on ", "Hat sich nicht geöffnet auf ") + NameOf(device), ["continue"]));
        }

        runtime.Coordinator.HandoffUpdated += Updated;
    }

    /// <summary>From the right-click menu. Pairly may just have been started for it, so the devices get a moment to connect.</summary>
    internal async Task SendFromExplorerAsync(string path)
    {
        bool AllOffline() => _continuity!.Host.Devices.GetDevices() is { Count: > 0 } devices && devices.All(item => _continuity.Host.ObstacleTo(item.DeviceId) == DocumentObstacle.Offline);
        for (var wait = 0; wait < 30 && (_continuity is null || AllOffline()); wait++) await Task.Delay(500);
        await SendDocumentAsync(path, null);
    }

    // --- The live window ------------------------------------------------------------------------

    private void ShowDocumentWindow(DocumentRecord record, bool raise, bool done = false)
    {
        if (_continuity?.Host.Documents is not { } service) return;
        if (!_documentWindows.TryGetValue(record.Id, out var window))
        {
            window = _documentWindows[record.Id] = new DocumentWindow(service, record, item => VersionsMenu(service, item)) { ShowActivated = false };
            window.Closed += (_, _) => { _documentWindows.Remove(record.Id); _documentWindowsClosed[record.Id] = DateTime.UtcNow; };
            window.Show();
        }

        window.SetDone(done);
        if (raise) window.Raise();
    }

    /// <summary>Closed while the device goes on writing: it stays closed for this sitting.</summary>
    private bool StaysClosed(string id)
    {
        if (!_documentWindowsClosed.TryGetValue(id, out var at)) return false;
        if (DateTime.UtcNow - at > TimeSpan.FromMinutes(30)) { _documentWindowsClosed.Remove(id); return false; }
        _documentWindowsClosed[id] = DateTime.UtcNow;
        return true;
    }
}
