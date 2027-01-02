using System.IO;
using System.Windows;
using System.Windows.Controls;
using Pairly.Continuity;
using Pairly.Continuity.Documents;
using Pairly.Windows.Localization;
using Button = System.Windows.Controls.Button;
using ContextMenu = System.Windows.Controls.ContextMenu;
using MenuItem = System.Windows.Controls.MenuItem;

namespace Pairly.Windows;

/// <summary>Documents that are out on other devices: what came back, older versions, and what still waits.</summary>
public partial class MainWindow
{
    private void RenderDocuments(ContinuityRuntime runtime)
    {
        var service = runtime.Host.Documents;
        var documents = service.Store.Documents.Where(item => File.Exists(item.Path)).Take(8).ToArray();
        if (documents.Length == 0) return;
        var card = ContinueCard(Tr("Documents", "Dokumente"));
        foreach (var record in documents)
        {
            var right = new List<UIElement>();
            if (record.Versions.Count > 0) right.Add(VersionsButton(service, record));
            if (DocumentService.CanShowLive(record) && runtime.Host.Options.DocumentWindow)
                right.Add(MakeButton(Tr("Show", "Zeigen"), () => { ShowDocumentWindow(record, raise: true, done: true); return Task.CompletedTask; }));
            else right.Add(MakeButton(record.Pending is null ? Tr("Open", "Öffnen") : ReopenText(record), () => service.ShowAsync(record)));
            ContinueRow(card, record.Name, DocumentState(record), [.. right]);
        }
    }

    /// <summary>Pairly closes an Office file itself. A PDF program may have others in its tabs, so there it only asks.</summary>
    private static string ReopenText(DocumentRecord record) => DocumentService.CanShowLive(record)
        ? Tr("Open the new version", "Neue Version öffnen") : Tr("Close and reopen", "Schließen und neu öffnen");

    private string DocumentState(DocumentRecord record)
    {
        if (record.Pending is { } pending)
            return Tr("Open on this PC. The change from ", "An diesem PC geöffnet. Die Änderung von ") + pending.From + Tr(" goes in once it is closed.", " kommt hinein, sobald sie geschlossen ist.");
        return record.UpdatedAt is { } at
            ? Tr("Changed on ", "Geändert auf ") + record.LastFrom + " · " + at.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture)
            : Tr("Sent ", "Gesendet ") + record.UsedAt.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture);
    }

    private ContextMenu VersionsMenu(DocumentService service, DocumentRecord record)
    {
        var menu = new ContextMenu();
        foreach (var version in record.Versions.OrderByDescending(item => item.At))
        {
            var item = new MenuItem { Header = Tr("Restore the version before ", "Version wiederherstellen von vor ") + version.At.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture) };
            item.Click += (_, _) =>
            {
                var done = service.Store.Restore(record.Id, version);
                var text = done ? Tr("Restored. The version before it is kept too.", "Wiederhergestellt. Die Version davor bleibt ebenfalls erhalten.")
                    : Tr("The file is open in a program. Close it first.", "Die Datei ist in einem Programm geöffnet. Schließe sie zuerst.");
                if (_documentWindows.TryGetValue(record.Id, out var window)) window.Say(text); else ShowToast(text, done);
            };
            menu.Items.Add(item);
        }

        return menu;
    }

    private Button VersionsButton(DocumentService service, DocumentRecord record)
    {
        var button = MakeButton(Tr("Older versions", "Ältere Versionen"), () => Task.CompletedTask, "SubtleButton");
        button.Click += (_, _) => { var menu = VersionsMenu(service, record); menu.PlacementTarget = button; menu.IsOpen = true; };
        return button;
    }

    private void DocumentHappened(DocumentRecord record, DocumentEvent what)
    {
        switch (what)
        {
            case DocumentEvent.Waiting:
                ShowPcNotification(record.Name, Tr("Changed on ", "Geändert auf ") + record.LastFrom + Tr(". It is open here, so the change waits until you close it.", ". Die Datei ist hier geöffnet, deshalb wartet die Änderung, bis du sie schließt."),
                    ["continue"], ReopenText(record), ["document", record.Id]);
                break;
            case DocumentEvent.Written:
                if (_documentWindows.ContainsKey(record.Id) || !StaysClosed(record.Id)) ShowDocumentWindow(record, raise: false);
                break;
            case DocumentEvent.Show:
                ShowDocumentWindow(record, raise: true, done: true);
                break;
            case DocumentEvent.CloseFirst:
                AskToClose(record);
                break;
            case DocumentEvent.GaveUp:
                _closeTabHint?.Close();
                TellAbout(record, Tr("Still open in another program. The change goes in as soon as you close the file there.", "Noch in einem anderen Programm geöffnet. Die Änderung kommt hinein, sobald du die Datei dort schließt."));
                break;
            case DocumentEvent.SavedBeside:
                ShowPcNotification(record.Name, Tr("You changed it here too. Both versions are in the same folder.", "Du hast sie auch hier geändert. Beide Versionen liegen im selben Ordner."),
                    ["folder", Path.GetDirectoryName(record.Path)!]);
                break;
            case DocumentEvent.Conflict:
                ShowPcNotification(record.Name, Tr("Changed here and on the other device. Nothing was overwritten; choose there which version to keep.", "Hier und auf dem anderen Gerät geändert. Nichts wurde überschrieben; wähle dort, welche Version bleibt."), ["continue"]);
                break;
        }
    }

    private CloseTabHint? _closeTabHint;

    /// <summary>Over the program that holds the file, as it is in front now and covers the live window.</summary>
    private async void AskToClose(DocumentRecord record)
    {
        var text = PdfProgram.Name() is { } program
            ? Tr($"Close this file in {program}. The new version then opens by itself.", $"Schließe diese Datei in {program}. Die neue Version öffnet sich dann von selbst.")
            : Tr("Close this file in the program in front. The new version then opens by itself.", "Schließe diese Datei im Programm vorn. Die neue Version öffnet sich dann von selbst.");
        if (await Task.Run(() => FileUsers.WindowOf(record.Path)) is not { } holder || _continuity?.Host.Documents.Store is not { } store) { TellAbout(record, text); return; }
        if (_documentWindows.TryGetValue(record.Id, out var window)) window.Say(text, untilClosed: true);
        _closeTabHint?.Close();
        var from = record.Pending?.From;
        var hint = _closeTabHint = new CloseTabHint(holder.Handle,
            Tr($"Close “{record.Name}” here", $"Schließe „{record.Name}“ hier"),
            from is null ? Tr("The new version then opens by itself.", "Die neue Version öffnet sich dann von selbst.")
                : Tr($"The version with your changes from {from} then opens by itself.", $"Die Version mit deinen Änderungen von {from} öffnet sich dann von selbst."),
            Tr("Later", "Später"), () => store.Find(record.Id)?.Pending is not null);
        hint.Closed += () => { if (_closeTabHint == hint) _closeTabHint = null; };
    }

    /// <summary>The program in front covers the live window, so a notification says it too.</summary>
    private void TellAbout(DocumentRecord record, string text)
    {
        if (_documentWindows.TryGetValue(record.Id, out var window)) window.Say(text, untilClosed: true);
        ShowPcNotification(record.Name, text, ["continue"]);
    }
}
