using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using QRCoder;

namespace Pairly.Remote;

/// <summary>Which phones may unlock this PC, and adding one: the Windows password once, then a code for the phone to scan.</summary>
internal sealed class SetupWindow : Window
{
    private static readonly bool German = CultureInfo.CurrentUICulture.TwoLetterISOLanguageName == "de";
    private static string Tr(string english, string german) => German ? german : english;

    private readonly StackPanel _page = new() { Margin = new Thickness(28, 20, 28, 24) };
    private CancellationTokenSource _step = new();

    private SetupWindow()
    {
        Title = "Pairly";
        Icon = BitmapFrame.Create(new Uri("pack://application:,,,/Pairly.ico"));
        Width = 460;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.CanMinimize;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Content = _page;
        // The password and the code stay out of screenshots, recordings and remote views.
        SourceInitialized += (_, _) => SetWindowDisplayAffinity(new WindowInteropHelper(this).Handle, 0x11);
        SizeChanged += (_, _) => { var area = SystemParameters.WorkArea; if (Top + ActualHeight > area.Bottom) Top = Math.Max(area.Top, area.Bottom - ActualHeight - 12); };
        // In front and with the keyboard, or the password would be typed into something else.
        Loaded += (_, _) => { Topmost = true; Activate(); Topmost = false; Go(ShowPhonesAsync); };
        Closed += (_, _) => _step.Cancel();
    }

    public static void Open()
    {
        var ui = new Thread(() => new Application { ThemeMode = ThemeMode.System }.Run(new SetupWindow()));
        ui.SetApartmentState(ApartmentState.STA);
        ui.Start();
        ui.Join();
    }

    // ---- Pages ----

    private async Task ShowPhonesAsync(CancellationToken stop)
    {
        var phones = (await AskAsync(new("list"), stop)).Phones ?? [];
        if (phones.Length == 0) { await ShowPasswordAsync(stop); return; }
        Page(Tr("Phones that can unlock this PC", "Handys, die diesen PC entsperren"), Tr("With their owner's fingerprint, at home and over Tailscale. They can also answer Windows' questions for administrator rights.", "Mit dem Fingerabdruck ihres Besitzers, zu Hause und über Tailscale. Sie können auch Fragen von Windows nach Administratorrechten beantworten."));
        foreach (var phone in phones)
        {
            var row = new DockPanel { Margin = new Thickness(0, 0, 0, 12) };
            var remove = Button(Tr("Remove", "Entfernen"), async token => { await AskAsync(new("remove", Id: phone.Id), token); await ShowPhonesAsync(token); });
            AutomationProperties.SetName(remove, Tr("Remove ", "Entfernen: ") + phone.Name);
            DockPanel.SetDock(remove, Dock.Right);
            row.Children.Add(remove);
            var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            text.Children.Add(new TextBlock { Text = phone.Name, FontWeight = FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(Quiet(Tr("Since ", "Seit ") + phone.Added.LocalDateTime.ToString("d MMMM yyyy", CultureInfo.CurrentUICulture) + " · " + Short(phone.User)));
            row.Children.Add(text);
            _page.Children.Add(row);
        }

        Buttons(Button(Tr("Add a phone", "Handy hinzufügen"), ShowPasswordAsync), Close(Tr("Done", "Fertig")));
    }

    private Task ShowPasswordAsync(CancellationToken stop)
    {
        var user = Native.ConsoleUser ?? throw new InvalidOperationException(Tr("Nobody is signed in at this PC.", "An diesem PC ist niemand angemeldet."));
        Page(Tr("Unlock this PC with your phone", "Diesen PC mit dem Handy entsperren"),
            Tr($"Enter the Windows password of {Short(user.Name)}. With a Microsoft account, that is the password of the Microsoft account. Your PIN doesn't work here, and it stays as it is.",
               $"Gib das Windows-Passwort von {Short(user.Name)} ein. Bei einem Microsoft-Konto ist das dessen Passwort. Deine PIN geht hier nicht, und sie bleibt, wie sie ist."),
            Tr("Step 1 of 2", "Schritt 1 von 2"));
        var box = new PasswordBox { Margin = new Thickness(0, 0, 0, 8) };
        AutomationProperties.SetName(box, Tr("Windows password", "Windows-Passwort"));
        _page.Children.Add(box);
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 8), Visibility = Visibility.Collapsed };
        AutomationProperties.SetLiveSetting(problem, AutomationLiveSetting.Assertive);
        _page.Children.Add(problem);
        _page.Children.Add(Quiet(Tr("It is stored encrypted on this PC. Only the key in your phone opens it, and only with your fingerprint. With it, the phone can also use programs with administrator rights.", "Es liegt verschlüsselt auf diesem PC. Nur der Schlüssel in deinem Handy öffnet es, und nur mit deinem Fingerabdruck. Damit kann das Handy auch Programme mit Administratorrechten bedienen.")));
        var next = Button(Tr("Continue", "Weiter"), async token =>
        {
            if (box.SecurePassword.Length == 0) { box.Focus(); return; }
            var password = Bytes(box);
            try
            {
                if (await AddAsync(user, password, token) is not { } code) return;
                box.Clear();
                box.Focus();
                problem.Text = code switch
                {
                    1327 => Tr("This account has no password, or Windows restricts it. Pairly can only unlock accounts with a password.", "Dieses Konto hat kein Passwort, oder Windows schränkt es ein. Pairly kann nur Konten mit Passwort entsperren."),
                    1909 => Tr("Windows has locked this account for a while after too many wrong passwords. Try again later.", "Windows hat dieses Konto nach zu vielen falschen Passwörtern eine Zeit lang gesperrt. Versuch es später noch einmal."),
                    _ => Tr("Windows didn't accept this password.", "Windows hat dieses Passwort nicht angenommen.") + (code == 1326 ? "" : $" ({code})")
                };
                problem.Visibility = Visibility.Visible;
            }
            finally { CryptographicOperations.ZeroMemory(password); }
        }, accent: true);
        next.IsDefault = true;
        Buttons(next, Close(Tr("Cancel", "Abbrechen")));
        box.Focus();
        return Task.CompletedTask;
    }

    /// <summary>Gives Windows' error when it refuses the password; otherwise stays until a phone has answered.</summary>
    private async Task<int?> AddAsync((string Sid, string Name) user, byte[] password, CancellationToken stop)
    {
        await using var pipe = await SetupPipe.ConnectAsync(stop);
        await SetupPipe.WriteAsync(pipe, new SetupRequest("add", user.Sid, user.Name, password), stop);
        var answer = await SetupPipe.ReadAsync<SetupAnswer>(pipe, stop);
        if (answer.Link is null) return answer.Code;

        ShowCode(answer.Link);
        var added = await SetupPipe.ReadAsync<SetupAnswer>(pipe, stop);
        if (added.Added is { } name)
        {
            Page(Tr($"{name} can unlock this PC", $"{name} kann diesen PC entsperren"),
                Tr("Open the Remote tab on the phone when the PC is locked or has just started. If you change your Windows password, do this again.", "Öffne auf dem Handy den Tab „Fernbedienung“, wenn der PC gesperrt ist oder gerade gestartet hat. Wenn du dein Windows-Passwort änderst, mach das hier noch einmal."));
            Buttons(Close(Tr("Done", "Fertig")));
            Activate();
        }
        else
        {
            Page(Tr("No phone scanned the code", "Kein Handy hat den Code gescannt"), Tr("The code was valid for five minutes.", "Der Code galt fünf Minuten."));
            Buttons(Button(Tr("Start again", "Neu anfangen"), ShowPasswordAsync, accent: true), Close(Tr("Close", "Schließen")));
        }

        return null;
    }

    private void ShowCode(string link)
    {
        Page(Tr("Scan this with your phone", "Scanne das mit deinem Handy"),
            Tr("In Pairly on the phone, open the Remote tab and tap “Unlock with your fingerprint”.", "Öffne in Pairly auf dem Handy den Tab „Fernbedienung“ und tippe auf „Mit Fingerabdruck entsperren“."), Tr("Step 2 of 2", "Schritt 2 von 2"));
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(link, QRCodeGenerator.ECCLevel.L);
        var picture = new BitmapImage();
        picture.BeginInit();
        picture.StreamSource = new MemoryStream(new PngByteQRCode(data).GetGraphic(8));
        picture.CacheOption = BitmapCacheOption.OnLoad;
        picture.EndInit();
        var image = new Image { Source = picture, Width = 260, Height = 260, HorizontalAlignment = HorizontalAlignment.Left };
        RenderOptions.SetBitmapScalingMode(image, BitmapScalingMode.NearestNeighbor);
        AutomationProperties.SetName(image, Tr("QR code for the phone", "QR-Code für das Handy"));
        _page.Children.Add(image);
        var left = Quiet("");
        left.Margin = new Thickness(0, 12, 0, 0);
        _page.Children.Add(left);
        var until = DateTime.UtcNow + Enrollment.Lasts;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        void Tick() { var rest = until - DateTime.UtcNow; left.Text = Tr("Valid for ", "Gültig noch ") + (rest > TimeSpan.Zero ? rest : TimeSpan.Zero).ToString(@"m\:ss"); }
        timer.Tick += (_, _) => Tick();
        left.Unloaded += (_, _) => timer.Stop();
        Tick();
        timer.Start();
        Buttons(Close(Tr("Cancel", "Abbrechen")));
    }

    // ---- Building blocks ----

    private void Page(string title, string text, string? step = null)
    {
        _page.Children.Clear();
        if (step is not null) _page.Children.Add(Quiet(step));
        var heading = new TextBlock { Text = title, FontSize = 20, FontWeight = FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 6) };
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level1);
        _page.Children.Add(heading);
        _page.Children.Add(new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap, LineHeight = 20, Margin = new Thickness(0, 0, 0, 16) });
    }

    private static TextBlock Quiet(string text) => new() { Text = text, FontSize = 12, Opacity = 0.72, TextWrapping = TextWrapping.Wrap };

    private void Buttons(params Button[] buttons)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 20, 0, 0) };
        foreach (var button in buttons) { button.MinWidth = 96; button.Margin = new Thickness(8, 0, 0, 0); row.Children.Add(button); }
        _page.Children.Add(row);
    }

    private Button Button(string text, Func<CancellationToken, Task> action, bool accent = false)
    {
        var button = new Button { Content = text };
        if (accent) button.SetResourceReference(StyleProperty, "AccentButtonStyle");
        button.Click += (_, _) => { button.IsEnabled = false; Go(async stop => { try { await action(stop); } finally { button.IsEnabled = true; } }); };
        return button;
    }

    private Button Close(string text)
    {
        var button = new Button { Content = text, IsCancel = true };
        button.Click += (_, _) => Close();
        return button;
    }

    private async void Go(Func<CancellationToken, Task> action)
    {
        _step.Cancel();
        _step = new();
        var stop = _step.Token;
        try { await action(stop); }
        catch (Exception) when (stop.IsCancellationRequested) { }
        catch (Exception ex)
        {
            Page(Tr("That didn't work", "Das hat nicht geklappt"), ex is TimeoutException or IOException
                ? Tr("The Pairly Remote service didn't answer. Restart the PC, or remove it in Pairly and set it up again.", "Der Dienst Pairly Remote hat nicht geantwortet. Starte den PC neu, oder entferne ihn in Pairly und richte ihn neu ein.") : ex.Message);
            Buttons(Button(Tr("Try again", "Noch einmal"), ShowPhonesAsync, accent: true), Close(Tr("Close", "Schließen")));
        }
    }

    private static async Task<SetupAnswer> AskAsync(SetupRequest request, CancellationToken stop)
    {
        await using var pipe = await SetupPipe.ConnectAsync(stop);
        await SetupPipe.WriteAsync(pipe, request, stop);
        return await SetupPipe.ReadAsync<SetupAnswer>(pipe, stop);
    }

    private static string Short(string user) => user[(user.IndexOf('\\') + 1)..];

    private static byte[] Bytes(PasswordBox box)
    {
        using var secure = box.SecurePassword;
        var text = Marshal.SecureStringToGlobalAllocUnicode(secure);
        try { var bytes = new byte[secure.Length * 2]; Marshal.Copy(text, bytes, 0, bytes.Length); return bytes; }
        finally { Marshal.ZeroFreeGlobalAllocUnicode(text); }
    }

    [DllImport("user32.dll")] private static extern bool SetWindowDisplayAffinity(nint window, uint affinity);
}
