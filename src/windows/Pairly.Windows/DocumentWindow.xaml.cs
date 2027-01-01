using System.IO;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Pairly.Continuity.Documents;
using Pairly.Windows.Localization;
using Windows.Data.Pdf;
using Windows.Storage.Streams;
using Brushes = System.Windows.Media.Brushes;
using Image = System.Windows.Controls.Image;
using KeyEventArgs = System.Windows.Input.KeyEventArgs;

namespace Pairly.Windows;

/// <summary>
/// A PDF as the phone or tablet has it right now, also while another program here still holds the
/// old file. It only reads: every new state is loaded beside the old one and takes its place page
/// by page, so nothing jumps or flickers.
/// </summary>
public partial class DocumentWindow : Window
{
    private const double ThumbWidth = 86;
    private const int MaxThumbs = 400;

    private sealed class Page
    {
        public required double Width, Height;
        public required Border Sheet;
        public required Image Picture;
        public required ListBoxItem Item;
        public required Border Frame;
        public required Image Thumb;
        public required TextBlock Number;
        public int Shown = -1, ShownWidth;
        public int ThumbShown = -1;
        public bool Changed;
    }

    private static Rect? _last;
    private readonly DocumentService _service;
    private readonly string _id;
    private readonly Func<DocumentRecord, ContextMenu> _versions;
    private readonly string? _program = PdfProgram.Name();
    private readonly DispatcherTimer _settle = new() { Interval = TimeSpan.FromMilliseconds(90) };
    private PdfDocument? _pdf;
    private PdfDocument? _before;
    private byte[]?[] _beforePixels = [];
    private Page[] _pages = [];
    private string? _content;
    private int _state, _note;
    private bool _untilClosed;
    private double _zoom = 1;
    private bool _done, _loading, _again, _drawing, _choosing, _placed, _moved;

    /// <param name="versions">The menu with the older versions of a document.</param>
    public DocumentWindow(DocumentService service, DocumentRecord record, Func<DocumentRecord, ContextMenu> versions)
    {
        InitializeComponent();
        (_service, _id, _versions) = (service, record.Id, versions);
        Title = record.Name;
        VersionsButton.Content = Tr("Older versions", "Ältere Versionen");
        OpenButton.Content = _program is null ? Tr("Open", "Öffnen") : Tr("Open in " + _program, "In " + _program + " öffnen");
        System.Windows.Automation.AutomationProperties.SetName(Strip, Tr("Pages", "Seiten"));
        if (_last is { } place) { WindowStartupLocation = WindowStartupLocation.Manual; (Left, Top, Width, Height) = (place.X, place.Y, place.Width, place.Height); }
        WindowBackdrop.Attach(this, frameOnly: true);
        _settle.Tick += (_, _) => { _settle.Stop(); _ = DrawAsync(); };
        void Changed() => Dispatcher.BeginInvoke(Refresh);
        service.Store.Changed += Changed;
        // A second document must not cover the first exactly.
        Loaded += (_, _) =>
        {
            while (System.Windows.Application.Current.Windows.OfType<DocumentWindow>().Any(other => other != this && Math.Abs(other.Left - Left) < 8 && Math.Abs(other.Top - Top) < 8))
                (Left, Top) = (Left + 32, Top + 32);
        };
        Closed += (_, _) =>
        {
            service.Store.Changed -= Changed;
            _settle.Stop();
            _state++;
            if (WindowState == WindowState.Normal) _last = new Rect(Left, Top, Width, Height);
        };
        Refresh();
    }

    public string DocumentPath => _service.Store.Find(_id)?.Path ?? "";

    /// <summary>The device writes, or is done with it.</summary>
    public void SetDone(bool done)
    {
        _done = done;
        Describe();
    }

    /// <summary>In front of the other windows, without taking the keyboard from whoever types there.</summary>
    public void Raise()
    {
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Topmost = true;
        Topmost = false;
    }

    /// <param name="untilClosed">It is about the program that holds the file, so it goes once that is settled. Anything else goes after a moment.</param>
    public async void Say(string? text, bool untilClosed = false)
    {
        var note = ++_note;
        _untilClosed = untilClosed;
        NoteText.Text = text ?? "";
        NoteBar.Visibility = text is null ? Visibility.Collapsed : Visibility.Visible;
        if (text is null || untilClosed) return;
        await Task.Delay(8000);
        if (note == _note) Say(null);
    }

    private static string Tr(string en, string de) => LocalizationSource.Instance.Culture.TwoLetterISOLanguageName == "de" ? de : en;

    private void Describe()
    {
        if (_service.Store.Find(_id) is not { } record) return;
        var device = record.LastFrom;
        DeviceRun.Text = device is null ? Tr("Sent to your device", "An dein Gerät gesendet") : _done ? Tr("Done on ", "Fertig auf ") + device : Tr("Open on ", "Offen auf ") + device;
        ChangeRun.Text = (record.UpdatedAt is { } at ? Tr("  ·  last change ", "  ·  letzte Änderung ") + at.LocalDateTime.ToString("t", LocalizationSource.Instance.Culture) : Tr("  ·  no change yet", "  ·  noch keine Änderung"))
            + (record.Pending is null ? "" : Tr("  ·  waits until the open file is closed", "  ·  wartet, bis die offene Datei geschlossen ist"));
        StateText.ToolTip = DeviceRun.Text + ChangeRun.Text;
        VersionsButton.Visibility = record.Versions.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (record.Pending is null && _untilClosed) Say(null);
    }

    private async void Refresh()
    {
        if (_loading) { _again = true; return; }
        _loading = true;
        try
        {
            do
            {
                _again = false;
                if (_service.Store.Find(_id) is not { } record) { Close(); return; }
                Describe();
                await LoadAsync(record);
            }
            while (_again);
        }
        catch (Exception ex)
        {
            // Protected or damaged: the PDF program may still manage.
            System.Diagnostics.Debug.WriteLine(ex);
            if (_pdf is null)
            {
                EmptyText.Text = Tr("Pairly can't show this PDF here. Open it in your PDF program.", "Pairly kann diese PDF hier nicht zeigen. Öffne sie in deinem PDF-Programm.");
                EmptyText.Visibility = Visibility.Visible;
            }
        }
        finally { _loading = false; }
    }

    private async Task LoadAsync(DocumentRecord record)
    {
        var bytes = await Task.Run(() => Read(_service.Store.Newest(record) ?? throw new FileNotFoundException(null, record.Path)));
        var content = Convert.ToHexString(SHA256.HashData(bytes));
        if (content == _content) return;
        var pdf = await OpenAsync(bytes);
        var sizes = await Task.Run(() => Sizes(pdf));
        if (_content is null && _service.Store.Before(record) is { } before)
        {
            try { _before = await OpenAsync(await Task.Run(() => Read(before))); _beforePixels = new byte[]?[_before.PageCount]; }
            catch (Exception) { _before = null; /* Without it no page is marked as new. */ }
        }

        (_pdf, _content) = (pdf, content);
        _state++;
        EmptyText.Visibility = Visibility.Collapsed;
        if (_pages.Length != sizes.Length || _pages.Where((page, i) => page.Width != sizes[i].Width || page.Height != sizes[i].Height).Any()) Build(sizes);
        _ = DrawAsync();
        _ = DrawThumbsAsync(_state);
    }

    /// <summary>The whole file at once: nothing here may hold it while a program wants to save.</summary>
    private static byte[] Read(string path)
    {
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
                var bytes = new byte[file.Length];
                file.ReadExactly(bytes);
                return bytes;
            }
            catch (IOException) when (attempt < 5) { Thread.Sleep(150); }
        }
    }

    private static async Task<PdfDocument> OpenAsync(byte[] bytes) => await PdfDocument.LoadFromStreamAsync(new MemoryStream(bytes).AsRandomAccessStream());

    private static System.Windows.Size[] Sizes(PdfDocument pdf)
    {
        var sizes = new System.Windows.Size[pdf.PageCount];
        for (uint i = 0; i < sizes.Length; i++)
        {
            using var page = pdf.GetPage(i);
            sizes[i] = new System.Windows.Size(page.Size.Width, page.Size.Height);
        }

        return sizes;
    }

    private void Build(System.Windows.Size[] sizes)
    {
        var at = Position();
        PageList.Children.Clear();
        Strip.Items.Clear();
        _pages = new Page[sizes.Length];
        for (var i = 0; i < sizes.Length; i++)
        {
            var picture = new Image { Stretch = Stretch.Fill };
            RenderOptions.SetBitmapScalingMode(picture, BitmapScalingMode.HighQuality);
            var sheet = new Border { Background = Brushes.White, Child = picture, Margin = new Thickness(0, 0, 0, 14), HorizontalAlignment = System.Windows.HorizontalAlignment.Center, SnapsToDevicePixels = true };
            var thumb = new Image { Stretch = Stretch.Fill, Width = ThumbWidth, Height = Math.Clamp(ThumbWidth * sizes[i].Height / sizes[i].Width, 30, 180) };
            RenderOptions.SetBitmapScalingMode(thumb, BitmapScalingMode.HighQuality);
            // White on a light strip needs an edge.
            var page = new Border { Background = Brushes.White, BorderThickness = new Thickness(1), Child = thumb };
            page.SetResourceReference(Border.BorderBrushProperty, "DividerBrush");
            var frame = new Border { BorderThickness = new Thickness(2), CornerRadius = new CornerRadius(3), BorderBrush = Brushes.Transparent, Child = page };
            var number = new TextBlock { HorizontalAlignment = System.Windows.HorizontalAlignment.Center, FontSize = 12, Margin = new Thickness(0, 4, 0, 0) };
            var item = new ListBoxItem { Content = new StackPanel { Children = { frame, number } } };
            _pages[i] = new Page { Width = sizes[i].Width, Height = sizes[i].Height, Sheet = sheet, Picture = picture, Item = item, Frame = frame, Thumb = thumb, Number = number };
            PageList.Children.Add(sheet);
            Strip.Items.Add(item);
            Label(i);
        }

        Arrange(at);
    }

    private void Label(int index)
    {
        var page = _pages[index];
        var text = (index + 1).ToString();
        page.Number.Text = page.Changed ? text + Tr("  new", "  neu") : text;
        page.Number.SetResourceReference(TextBlock.ForegroundProperty, page.Changed ? "SuccessBrush" : page.Item.IsSelected ? "TextPrimaryBrush" : "TextSecondaryBrush");
        page.Number.FontWeight = page.Changed ? FontWeights.SemiBold : FontWeights.Normal;
        if (page.Item.IsSelected) page.Frame.SetResourceReference(Border.BorderBrushProperty, "AccentBrush"); else page.Frame.BorderBrush = Brushes.Transparent;
        System.Windows.Automation.AutomationProperties.SetName(page.Item, Tr("Page ", "Seite ") + page.Number.Text);
    }

    // --- Place on the page -----------------------------------------------------------------

    private double TopOf(int index) => _pages.Take(index).Sum(page => page.Sheet.Height + page.Sheet.Margin.Bottom) + PageList.Margin.Top;

    /// <summary>The page at the top edge and how far it is scrolled, in parts of its height.</summary>
    private (int Page, double Part) Position()
    {
        var y = View.VerticalOffset;
        var top = PageList.Margin.Top;
        for (var i = 0; i < _pages.Length; i++)
        {
            var height = _pages[i].Sheet.Height + _pages[i].Sheet.Margin.Bottom;
            if (y < top + height || i == _pages.Length - 1) return (i, (y - top) / height);
            top += height;
        }

        return (0, 0);
    }

    private void Arrange((int Page, double Part) keep)
    {
        if (_pages.Length == 0 || View.ActualWidth <= 0) return;
        var widest = _pages.Max(page => page.Width);
        var room = Math.Min(Math.Max(View.ActualWidth - PageList.Margin.Left - PageList.Margin.Right - 14, 200), 900) * _zoom;
        foreach (var page in _pages)
        {
            page.Sheet.Width = Math.Round(room * page.Width / widest);
            page.Sheet.Height = Math.Round(page.Sheet.Width * page.Height / page.Width);
        }

        UpdateLayout();
        keep.Page = Math.Min(keep.Page, _pages.Length - 1);
        View.ScrollToVerticalOffset(TopOf(keep.Page) + keep.Part * (_pages[keep.Page].Sheet.Height + _pages[keep.Page].Sheet.Margin.Bottom));
        UpdateLayout();
        _placed = true;
        Soon();
    }

    private void Zoom(double factor)
    {
        var at = Position();
        _zoom = factor == 0 ? 1 : Math.Clamp(_zoom * factor, 0.3, 5);
        Arrange(at);
    }

    private void GoTo(int index)
    {
        if (index < 0 || index >= _pages.Length) return;
        View.ScrollToVerticalOffset(index == 0 ? 0 : TopOf(index) - 8);
    }

    private void Soon() { _settle.Stop(); _settle.Start(); }

    private void View_SizeChanged(object sender, SizeChangedEventArgs e) => Arrange(Position());

    private void View_ScrollChanged(object sender, ScrollChangedEventArgs e)
    {
        if (e.VerticalChange == 0 && e.ViewportHeightChange == 0 || _pages.Length == 0 || !_placed) return;
        if (e.VerticalChange != 0 && (Mouse.LeftButton == MouseButtonState.Pressed || View.IsMouseOver || View.IsKeyboardFocusWithin)) _moved = true;
        var middle = View.VerticalOffset + View.ViewportHeight / 2;
        var (index, bottom) = (0, TopOf(0) + _pages[0].Sheet.Height);
        while (index < _pages.Length - 1 && middle > bottom) bottom += _pages[++index].Sheet.Height + _pages[index].Sheet.Margin.Bottom;
        if (Strip.SelectedIndex != index)
        {
            _choosing = true;
            Strip.SelectedIndex = index;
            _choosing = false;
            Strip.ScrollIntoView(_pages[index].Item);
        }

        Soon();
    }

    private void Strip_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        foreach (var item in e.RemovedItems.Cast<ListBoxItem>().Concat(e.AddedItems.Cast<ListBoxItem>()))
            if (Array.FindIndex(_pages, page => page.Item == item) is >= 0 and var index) Label(index);
        if (!_choosing && Strip.SelectedIndex >= 0) { _moved = true; GoTo(Strip.SelectedIndex); }
    }

    private void View_PreviewMouseWheel(object sender, MouseWheelEventArgs e)
    {
        if (Keyboard.Modifiers != ModifierKeys.Control) return;
        Zoom(e.Delta > 0 ? 1.15 : 1 / 1.15);
        e.Handled = true;
    }

    private void Window_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (Keyboard.Modifiers == ModifierKeys.Control && (e.Key is Key.OemPlus or Key.Add or Key.OemMinus or Key.Subtract or Key.D0 or Key.NumPad0))
            Zoom(e.Key is Key.D0 or Key.NumPad0 ? 0 : e.Key is Key.OemPlus or Key.Add ? 1.15 : 1 / 1.15);
        else if (e.Key == Key.Escape) Close();
        else return;
        e.Handled = true;
    }

    // --- Pictures ----------------------------------------------------------------------------

    /// <summary>Draws what is in view, newest state and right size first, and lets go of what is far away.</summary>
    private async Task DrawAsync()
    {
        if (_drawing) { Soon(); return; }
        _drawing = true;
        try
        {
            var scale = VisualTreeHelper.GetDpi(this).DpiScaleX;
            while (_pdf is { } pdf)
            {
                var state = _state;
                var (from, to) = (View.VerticalOffset - View.ViewportHeight * 0.5, View.VerticalOffset + View.ViewportHeight * 1.5);
                var top = PageList.Margin.Top;
                var next = -1;
                for (var i = 0; i < _pages.Length; i++)
                {
                    var page = _pages[i];
                    var bottom = top + page.Sheet.Height;
                    var near = bottom >= from && top <= to;
                    if (near && next < 0 && (page.Shown != state || page.ShownWidth != Pixels(page, scale))) next = i;
                    if (!near && page.Shown >= 0 && (bottom < from - View.ViewportHeight * 3 || top > to + View.ViewportHeight * 3)) { page.Picture.Source = null; page.Shown = -1; }
                    top = bottom + page.Sheet.Margin.Bottom;
                }

                if (next < 0) return;
                var drawn = _pages[next];
                var width = Pixels(drawn, scale);
                var picture = await RenderAsync(pdf, next, width);
                if (next >= _pages.Length || _pages[next] != drawn) continue;
                drawn.Picture.Source = picture;
                (drawn.Shown, drawn.ShownWidth) = (state, width);
            }
        }
        catch (Exception ex) { System.Diagnostics.Debug.WriteLine(ex); }
        finally { _drawing = false; }
    }

    private static int Pixels(Page page, double scale) => (int)Math.Clamp(page.Sheet.Width * scale, 64, 4000);

    private async Task DrawThumbsAsync(int state)
    {
        try
        {
            var width = (int)(ThumbWidth * VisualTreeHelper.GetDpi(this).DpiScaleX * 2);
            // From the page in view outwards, so that the change being made appears first.
            var middle = Math.Max(Strip.SelectedIndex, 0);
            foreach (var i in Enumerable.Range(0, _pages.Length).OrderBy(i => Math.Abs(i - middle)).Take(MaxThumbs).ToArray())
            {
                if (_state != state || _pdf is not { } pdf) return;
                var picture = await RenderAsync(pdf, i, width);
                if (_before is { } before && i < before.PageCount && _beforePixels[i] is null) _beforePixels[i] = Ink(await RenderAsync(before, i, width));
                if (_state != state) return;
                var page = _pages[i];
                page.Thumb.Source = picture;
                page.ThumbShown = state;
                var changed = _before is not null && (i >= _beforePixels.Length || Differs(_beforePixels[i]!, Ink(picture)));
                if (page.Changed == changed) continue;
                page.Changed = changed;
                Label(i);
                // The first time, the page with the change is what someone wants to see.
                if (changed && !_moved) { _moved = true; GoTo(Array.FindIndex(_pages, item => item.Changed)); }
            }
        }
        catch (Exception ex) { System.Diagnostics.Debug.WriteLine(ex); }
    }

    /// <summary>The darkest channel of every pixel: every pen and marker colour shows in it.</summary>
    private static byte[] Ink(BitmapSource picture)
    {
        var colours = new FormatConvertedBitmap(picture, PixelFormats.Bgr32, null, 0);
        var pixels = new byte[colours.PixelWidth * colours.PixelHeight * 4];
        colours.CopyPixels(pixels, colours.PixelWidth * 4, 0);
        var ink = new byte[pixels.Length / 4];
        for (var i = 0; i < ink.Length; i++) ink[i] = Math.Min(pixels[i * 4], Math.Min(pixels[i * 4 + 1], pixels[i * 4 + 2]));
        return ink;
    }

    /// <summary>A PDF that was saved again is not drawn the same to the last bit, so a little is no change yet.</summary>
    private static bool Differs(byte[] before, byte[] now)
    {
        if (before.Length != now.Length) return true;
        var different = 0;
        for (var i = 0; i < now.Length; i++) if (Math.Abs(before[i] - now[i]) > 24 && ++different > 2) return true;
        return false;
    }

    private static async Task<BitmapSource> RenderAsync(PdfDocument pdf, int index, int width)
    {
        using var page = pdf.GetPage((uint)index);
        using var stream = new InMemoryRandomAccessStream();
        await page.RenderToStreamAsync(stream, new PdfPageRenderOptions
        {
            DestinationWidth = (uint)width, IsIgnoringHighContrast = true, BitmapEncoderId = global::Windows.Graphics.Imaging.BitmapEncoder.BmpEncoderId
        });
        var bytes = new byte[stream.Size];
        stream.Seek(0);
        await stream.ReadAsync(bytes.AsBuffer(), (uint)bytes.Length, InputStreamOptions.None);
        return await Task.Run(() =>
        {
            var picture = new BitmapImage();
            picture.BeginInit();
            picture.CacheOption = BitmapCacheOption.OnLoad;
            picture.StreamSource = new MemoryStream(bytes);
            picture.EndInit();
            picture.Freeze();
            return (BitmapSource)picture;
        });
    }

    // --- Buttons -----------------------------------------------------------------------------

    private async void Open_Click(object sender, RoutedEventArgs e)
    {
        if (_service.Store.Find(_id) is not { } record) return;
        try { await _service.ShowAsync(record); }
        catch (Exception ex) { Say(ex.Message); }
    }

    private void Versions_Click(object sender, RoutedEventArgs e)
    {
        if (_service.Store.Find(_id) is not { } record) return;
        var menu = _versions(record);
        menu.PlacementTarget = VersionsButton;
        menu.Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom;
        menu.IsOpen = true;
    }
}
