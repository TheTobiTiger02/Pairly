using System.Windows;
using Microsoft.Win32;
using System.Security.Principal;

namespace Pairly.Windows;

public partial class App : System.Windows.Application
{
    private readonly CancellationTokenSource _activation = new();
    private Mutex? _instanceMutex;
    private bool _ownsInstanceMutex;

    internal static bool StartHidden { get; private set; }
    internal static WindowsClipboardSync ClipboardSync { get; private set; } = null!;
    internal static DesktopPreferences Preferences { get; } = DesktopPreferences.Load();

    /// <summary>Set by --render-screenshots &lt;folder&gt;: render every page to PNG and exit (CI).</summary>
    internal static string? ScreenshotDirectory { get; private set; }

    /// <summary>Set by --render-store-screenshots &lt;folder&gt;: demo content for the Store listing, then exit.</summary>
    internal static string? StoreScreenshotDirectory { get; private set; }

    /// <summary>Demo content only: no host, no phone, nothing saved.</summary>
    internal static bool DemoMode => StoreScreenshotDirectory is not null;

    protected override void OnStartup(StartupEventArgs e)
    {
        var storeIndex = Array.FindIndex(e.Args, argument => string.Equals(argument, "--render-store-screenshots", StringComparison.OrdinalIgnoreCase));
        if (storeIndex >= 0 && storeIndex + 1 < e.Args.Length)
        {
            // Store renders behave like the CI renders (no setup, own instance) plus demo content.
            StoreScreenshotDirectory = System.IO.Path.GetFullPath(e.Args[storeIndex + 1]);
            ScreenshotDirectory = StoreScreenshotDirectory;
        }
        var screenshotIndex = Array.FindIndex(e.Args, argument => string.Equals(argument, "--render-screenshots", StringComparison.OrdinalIgnoreCase));
        if (screenshotIndex >= 0 && screenshotIndex + 1 < e.Args.Length)
        {
            ScreenshotDirectory = System.IO.Path.GetFullPath(e.Args[screenshotIndex + 1]);
        }

        if (ScreenshotDirectory is not null)
        {
            // CI: a page that fails to load must fail the run with the reason, not hang on a dialog.
            DispatcherUnhandledException += (_, args) =>
            {
                System.IO.Directory.CreateDirectory(ScreenshotDirectory);
                System.IO.File.WriteAllText(System.IO.Path.Combine(ScreenshotDirectory, "result.txt"), args.Exception.ToString());
                args.Handled = true;
                Shutdown(1);
            };
        }

        Localization.LocalizationSource.Instance.SetLanguage(Preferences.Language);
        ThemeManager.Preference = Preferences.Theme;
        // Rendered images look the same on every PC, whatever accent Windows has there.
        if (ScreenshotDirectory is not null) Preferences.Accent = "Blue";
        ThemeManager.Accent = Preferences.Accent ?? "System";

        var startup = ScreenshotDirectory is null && (e.Args.Any(argument =>
            string.Equals(argument, "--background", StringComparison.OrdinalIgnoreCase)) || StartupRegistration.LaunchedByStartupTask());
        StartHidden = startup && Preferences.StartMinimized;
        var userIdentity = WindowsIdentity.GetCurrent().User?.Value ?? Environment.UserName;
        _instanceMutex = new Mutex(false, ScreenshotDirectory is null ? $@"Local\Pairly.Host.{userIdentity}" : $@"Local\Pairly.Screenshots.{userIdentity}");
        try
        {
            _ownsInstanceMutex = _instanceMutex.WaitOne(TimeSpan.Zero);
        }
        catch (AbandonedMutexException)
        {
            _ownsInstanceMutex = true;
        }

        // "Send to phone or tablet" in the Explorer. Anything but an existing PDF is dropped.
        var sending = e.Args is [DocumentMenu.Argument, ..];
        var document = e.Args is [DocumentMenu.Argument, var path] ? DashboardActivation.Document(path) : null;
        if (sending) (StartHidden, Pairly.Windows.MainWindow.DocumentToSend) = (true, document);
        var pipe = $"Pairly.Dashboard.{userIdentity}.{System.Diagnostics.Process.GetCurrentProcess().SessionId}";
        if (!_ownsInstanceMutex)
        {
            if (!startup && ScreenshotDirectory is null && (!sending || document is not null)) DashboardActivation.Request(pipe, document);
            Shutdown();
            return;
        }

        if (ScreenshotDirectory is null)
        {
            _ = DashboardActivation.ListenAsync(pipe, () => Dispatcher.BeginInvoke(() =>
            {
                // A manual launch can arrive before Loaded finishes starting the host.
                StartHidden = false;
                if (MainWindow is MainWindow dashboard && dashboard.IsLoaded) dashboard.ShowDashboard();
            }), file => Dispatcher.BeginInvoke(() =>
            {
                if (MainWindow is MainWindow dashboard && dashboard.IsLoaded) _ = dashboard.SendFromExplorerAsync(file);
                else Pairly.Windows.MainWindow.DocumentToSend = file;
            }), _activation.Token);
        }

        ThemeManager.ApplySystemTheme(Resources);
        SystemEvents.UserPreferenceChanged += SystemEvents_UserPreferenceChanged;
        SystemParameters.StaticPropertyChanged += SystemParameters_StaticPropertyChanged;
        ClipboardSync = new WindowsClipboardSync(Dispatcher);
        // WPF can still process StartupUri after Shutdown() during startup.
        // Only the mutex owner has a host and clipboard service for the dashboard.
        StartupUri = new Uri("MainWindow.xaml", UriKind.Relative);
        base.OnStartup(e);
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _activation.Cancel();
        _activation.Dispose();
        ClipboardSync?.Dispose();
        SystemEvents.UserPreferenceChanged -= SystemEvents_UserPreferenceChanged;
        SystemParameters.StaticPropertyChanged -= SystemParameters_StaticPropertyChanged;
        if (_ownsInstanceMutex)
        {
            _instanceMutex?.ReleaseMutex();
        }
        _instanceMutex?.Dispose();
        base.OnExit(e);
    }

    private void SystemEvents_UserPreferenceChanged(object sender, UserPreferenceChangedEventArgs e)
    {
        Dispatcher.BeginInvoke(() => ThemeManager.ApplySystemTheme(Resources));
    }

    private void SystemParameters_StaticPropertyChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (string.IsNullOrWhiteSpace(e.PropertyName)
            || string.Equals(e.PropertyName, nameof(SystemParameters.HighContrast), StringComparison.Ordinal))
        {
            Dispatcher.BeginInvoke(() => ThemeManager.ApplySystemTheme(Resources));
        }
    }
}
