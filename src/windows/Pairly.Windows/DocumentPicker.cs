using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Pairly.Windows.Localization;
using Button = System.Windows.Controls.Button;
using ListBox = System.Windows.Controls.ListBox;

namespace Pairly.Windows;

/// <summary>
/// Asks where a document goes, and the first time whether the device may change it. Enter is
/// enough: the device used last is chosen already.
/// </summary>
internal sealed class DocumentPicker : Window
{
    internal sealed record Choice(string Device, bool? MayEdit);

    private readonly ListBox _devices = new() { BorderThickness = new Thickness(0), Background = System.Windows.Media.Brushes.Transparent, Margin = new Thickness(-4, 10, -4, 0) };
    private readonly TextBlock _question = new() { TextWrapping = TextWrapping.Wrap, TextTrimming = TextTrimming.None, Margin = new Thickness(0, 12, 0, 0) };
    private readonly Button _send, _readOnly;
    private readonly IReadOnlyList<(string Id, string Name)> _options;
    private readonly Func<string, bool> _asks;
    private static DocumentPicker? _open;
    private Choice? _choice;

    private DocumentPicker(string file, IReadOnlyList<(string Id, string Name)> options, Func<string, bool> asks)
    {
        (_options, _asks) = (options, asks);
        Title = Tr("Send document", "Dokument senden");
        Icon = System.Windows.Media.Imaging.BitmapFrame.Create(new Uri("pack://application:,,,/Assets/Pairly.ico"));
        SetResourceReference(StyleProperty, typeof(Window));
        SetResourceReference(BackgroundProperty, "SurfaceBrush");
        (Width, SizeToContent, ResizeMode, Topmost, WindowStartupLocation) = (380, SizeToContent.Height, ResizeMode.NoResize, true, WindowStartupLocation.CenterScreen);
        var title = new TextBlock { Text = file, TextTrimming = TextTrimming.CharacterEllipsis, ToolTip = file, FontWeight = FontWeights.SemiBold, FontSize = 15 };
        foreach (var (_, name) in options)
        {
            // The bar of the chosen one is drawn inside the padding, so the name needs room of its own.
            var item = new ListBoxItem { Content = new TextBlock { Text = name, Margin = new Thickness(10, 0, 0, 0) }, Padding = new Thickness(6, 8, 10, 8) };
            System.Windows.Automation.AutomationProperties.SetName(item, name);
            _devices.Items.Add(item);
        }
        System.Windows.Automation.AutomationProperties.SetName(_devices, Tr("Send to", "Senden an"));
        _devices.SelectedIndex = 0;
        _devices.Visibility = options.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        _question.SetResourceReference(StyleProperty, "BodyText");
        _send = new Button { IsDefault = true };
        _send.SetResourceReference(StyleProperty, "AccentButton");
        _send.Click += (_, _) => Finish(_asks(Selected.Id) ? true : null);
        _readOnly = new Button { Content = Tr("Read only", "Nur lesen"), Margin = new Thickness(0, 0, 8, 0) };
        _readOnly.SetResourceReference(StyleProperty, "SecondaryButton");
        _readOnly.Click += (_, _) => Finish(false);
        _devices.SelectionChanged += (_, _) => Ask();
        var buttons = new StackPanel { Orientation = System.Windows.Controls.Orientation.Horizontal, HorizontalAlignment = System.Windows.HorizontalAlignment.Right, Margin = new Thickness(0, 16, 0, 0), Children = { _readOnly, _send } };
        Content = new StackPanel { Margin = new Thickness(20, 16, 20, 18), Children = { title, _devices, _question, buttons } };
        WindowBackdrop.Attach(this, frameOnly: true);
        PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape) Close(); };
        Loaded += (_, _) =>
        {
            Activate();
            if (_devices.Items.Count > 1) ((ListBoxItem)_devices.Items[0]).Focus(); else _send.Focus();
        };
        Ask();
    }

    /// <summary>Null when it was closed.</summary>
    public static Task<Choice?> ShowAsync(string file, IReadOnlyList<(string Id, string Name)> options, Func<string, bool> asks)
    {
        // Sent again before answering: one question is enough.
        _open?.Close();
        var done = new TaskCompletionSource<Choice?>();
        var picker = new DocumentPicker(file, options, asks);
        _open = picker;
        picker.Closed += (_, _) => { if (_open == picker) _open = null; done.TrySetResult(picker._choice); };
        picker.Show();
        return done.Task;
    }

    private static string Tr(string en, string de) => LocalizationSource.Instance.Culture.TwoLetterISOLanguageName == "de" ? de : en;

    private (string Id, string Name) Selected => _options[Math.Max(_devices.SelectedIndex, 0)];

    private void Ask()
    {
        var asks = _asks(Selected.Id);
        _question.Visibility = _readOnly.Visibility = asks ? Visibility.Visible : Visibility.Collapsed;
        _question.Text = Tr($"May {Selected.Name} change documents you send there? Changes come back into the file. Older versions are kept for 30 days.",
            $"Darf {Selected.Name} Dokumente ändern, die du dorthin sendest? Änderungen kommen zurück in die Datei. Ältere Versionen bleiben 30 Tage erhalten.");
        _send.Content = asks ? Tr("Allow and send", "Erlauben und senden") : Tr("Send", "Senden");
    }

    private void Finish(bool? mayEdit)
    {
        _choice = new Choice(Selected.Id, mayEdit);
        Close();
    }
}
