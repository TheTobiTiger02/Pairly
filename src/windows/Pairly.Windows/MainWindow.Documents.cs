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
            right.Add(record.Pending is not null
                ? MakeButton(Tr("Close and reopen", "Schließen und neu öffnen"), () => service.ShowAsync(record))
                : MakeButton(Tr("Open", "Öffnen"), () => service.ShowAsync(record)));
            ContinueRow(card, record.Name, DocumentState(record), [.. right]);
        }
    }

    private string DocumentState(DocumentRecord record)
    {
        if (record.Pending is { } pending)
            return Tr("Open on this PC. The change from ", "An diesem PC geöffnet. Die Änderung von ") + pending.From + Tr(" goes in once it is closed.", " kommt hinein, sobald sie geschlossen ist.");
        return record.UpdatedAt is { } at
            ? Tr("Changed on ", "Geändert auf ") + record.LastFrom + " · " + at.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture)
            : Tr("Sent ", "Gesendet ") + record.UsedAt.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture);
    }

    private Button VersionsButton(DocumentService service, DocumentRecord record)
    {
        var menu = new ContextMenu();
        foreach (var version in record.Versions.OrderByDescending(item => item.At))
        {
            var item = new MenuItem { Header = Tr("Restore the version before ", "Version wiederherstellen von vor ") + version.At.LocalDateTime.ToString("g", LocalizationSource.Instance.Culture) };
            item.Click += (_, _) =>
            {
                var done = service.Store.Restore(record.Id, version);
                ShowToast(done ? Tr("Restored. The version before it is kept too.", "Wiederhergestellt. Die Version davor bleibt ebenfalls erhalten.")
                    : Tr("The file is open in a program. Close it first.", "Die Datei ist in einem Programm geöffnet. Schließe sie zuerst."), done);
            };
            menu.Items.Add(item);
        }

        var button = MakeButton(Tr("Older versions", "Ältere Versionen"), () => Task.CompletedTask, "SubtleButton");
        button.Click += (_, _) => { menu.PlacementTarget = button; menu.IsOpen = true; };
        return button;
    }

    private void DocumentHappened(DocumentRecord record, DocumentEvent what)
    {
        switch (what)
        {
            case DocumentEvent.Waiting:
                ShowPcNotification(record.Name, Tr("Changed on ", "Geändert auf ") + record.LastFrom + Tr(". It is open here, so the change waits until you close it.", ". Die Datei ist hier geöffnet, deshalb wartet die Änderung, bis du sie schließt."),
                    ["continue"], Tr("Close and reopen", "Schließen und neu öffnen"), ["document", record.Id]);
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
}
