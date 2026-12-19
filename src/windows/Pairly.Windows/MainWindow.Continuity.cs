using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Pairly.Continuity;
using Pairly.Continuity.Handoff;
using Pairly.Continuity.Net;
using Pairly.Continuity.Protocol;
using Pairly.Continuity.Streaming;
using Pairly.Windows.Localization;
using Button = System.Windows.Controls.Button;
using CheckBox = System.Windows.Controls.CheckBox;
using ComboBox = System.Windows.Controls.ComboBox;
using Orientation = System.Windows.Controls.Orientation;
using Panel = System.Windows.Controls.Panel;
using MessageBox = System.Windows.MessageBox;

namespace Pairly.Windows;

public partial class MainWindow
{
    private ContinuityRuntime? _continuity;
    private HotkeyManager? _continueKeys;
    private bool _showAccess;
    private static string Tr(string en, string de) => LocalizationSource.Instance.Culture.TwoLetterISOLanguageName == "de" ? de : en;

    private void InitializeContinuity(Pairly.Server.ContinuityLink link)
    {
        if (_continuity != null) return;
        try
        {
            var runtime = _continuity = new(link);
            runtime.Host.DeviceSounds.Changed += (id, playing) => Dispatcher.BeginInvoke(() =>
            {
                if (playing && _activeMirrorWindow is MirrorWindow mirror && mirror.DeviceId == id)
                    mirror.Close();
                UpdatePhoneAudio();
            });
            runtime.DefaultPhone = () => runtime.Host.Options.DefaultPhone;
            runtime.Coordinator.DevicesChanged += () => Dispatcher.BeginInvoke(() =>
            {
                if (MainTabs.SelectedIndex == 9 && !_showAccess && !ContinueContent.IsKeyboardFocusWithin && !ContinueContent.IsMouseOver) RenderContinue();
            });
            runtime.Coordinator.HandoffUpdated += item => Dispatcher.BeginInvoke(() => ContinueStatus.Text = item.Title + " · " + (item.Detail ?? item.Status?.ToString() ?? "…"));
            runtime.Coordinator.PhoneStreamOffered += (id, _, _) => Dispatcher.BeginInvoke(() =>
            {
                if (!runtime.Host.Allows(id, Access.Handoff) || _devices.FirstOrDefault(x => x.DeviceId == id) is not { } phone) return;
                DevicesList.SelectedItem = phone;
                StartMirror_Click(this, new RoutedEventArgs());
            });
            runtime.WelcomeBack += (phone, activity) => Dispatcher.BeginInvoke(() =>
            {
                if (runtime.Host.Options.Suggestions) ShowPcNotification(Tr("Continue from ", "Fortsetzen von ") + phone.Name, activity.Title, ["continue", phone.DeviceId]);
            });
            runtime.Browser.ApprovalRequested += (id, name) => Dispatcher.BeginInvoke(() =>
            {
                ContinueStatus.Text = Tr("Browser approval requested by ", "Browserfreigabe angefragt von ") + name;
                if (MainTabs.SelectedIndex == 9) RenderContinue();
            });
            _ = StartActivitySourcesAsync(runtime);
            RegisterContinueKeys();
        }
        catch (Exception ex) { ContinueStatus.Text = ex.Message; }
    }

    private void PhoneAudio_Click(object sender, RoutedEventArgs e)
    {
        if (GetSelectedDevice() is not { Connected: true } device)
        {
            StatusText.Text = L.T("select_a_connected_phone_before_starting_mir");
            return;
        }
        RequestPhoneAudio(device.DeviceId, _continuity?.Host.DeviceSounds.IsPlaying(device.DeviceId) != true);
    }

    private async void RequestPhoneAudio(string id, bool on)
    {
        if (_continuity?.Host is not { } host || !host.Allows(id, Access.Audio))
        {
            StatusText.Text = Tr("Allow audio for this phone in Continue settings.", "Audio für dieses Gerät in den Continue-Einstellungen erlauben.");
            return;
        }
        try
        {
            if (!await host.SendAsync(id, MessageTypes.DeviceSound, new DeviceSoundPayload(on)))
                StatusText.Text = Tr("Phone unavailable", "Telefon nicht erreichbar");
            else if (on && !host.DeviceSounds.IsPlaying(id))
                StatusText.Text = Tr("Approve audio sharing on your phone. Both apps must be up to date.", "Audiofreigabe am Telefon bestätigen. Beide Apps müssen aktuell sein.");
        }
        catch (Exception ex) { StatusText.Text = ex.Message; }
    }

    private void UpdatePhoneAudio()
    {
        if (PhoneAudioLabel == null) return;
        var id = GetSelectedDevice()?.DeviceId;
        var playing = id != null && _continuity?.Host.DeviceSounds.IsPlaying(id) == true;
        PhoneAudioLabel.Text = playing ? Tr("Stop audio", "Audio stoppen") : L.T("audio_only");
        NavAudioButton.ToolTip = PhoneAudioLabel.Text;
        System.Windows.Automation.AutomationProperties.SetName(NavAudioButton, PhoneAudioLabel.Text);
        PhoneAudioVolume.Visibility = playing ? Visibility.Visible : Visibility.Collapsed;
        if (playing) _continuity!.Host.DeviceSounds.SetVolume(id!, (float)PhoneAudioVolume.Value);
    }

    private void PhoneAudioVolume_Changed(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_continuity != null && GetSelectedDevice() is { } device)
            _continuity.Host.DeviceSounds.SetVolume(device.DeviceId, (float)e.NewValue);
    }

    private async Task StartActivitySourcesAsync(ContinuityRuntime runtime)
    {
        try { await runtime.StartAsync(); }
        catch (Exception ex) { ContinueStatus.Text = ex.Message; }
    }

    private void OpenContinue_Click(object sender, RoutedEventArgs e) => OpenContinue();

    private void OpenContinue()
    {
        ShowDashboard();
        _showAccess = false;
        SelectPage(9);
        RenderContinue();
    }

    private void ContinueSettings_Click(object sender, RoutedEventArgs e)
    {
        _showAccess = !_showAccess;
        RenderContinue();
    }

    private void RegisterContinueKeys()
    {
        _continueKeys?.Clear();
        if (_continuity is not { } runtime || !runtime.Host.Options.Hotkeys) return;
        _continueKeys ??= new();
        foreach (var action in Enum.GetValues<HotkeyAction>())
        {
            var key = Shortcut(action);
            if (!_continueKeys.Register(key.Modifiers, key.VirtualKey, () => RunContinueKey(action)))
                ContinueStatus.Text = Tr("Shortcut already in use: ", "Tastenkürzel bereits belegt: ") + key;
        }
    }

    private Hotkey Shortcut(HotkeyAction action) =>
        _continuity!.Host.Options.Shortcuts.TryGetValue(action.ToString(), out var packed) ? Hotkey.FromPacked(packed) : HotkeyDefaults.For(action);

    private DateTime _lastSend;
    private async void RunContinueKey(HotkeyAction action)
    {
        if (_continuity is not { } runtime) return;
        var phones = runtime.Coordinator.GetDevices().Skip(1).Where(d => d.Online)
            .OrderByDescending(d => d.DeviceId == runtime.DefaultPhone?.Invoke()).ToArray();
        if (action == HotkeyAction.Choose || phones.Length == 0) { OpenContinue(); return; }
        try
        {
            if (action == HotkeyAction.SendToPhone)
            {
                var other = phones.Length > 1 && DateTime.UtcNow - _lastSend < TimeSpan.FromSeconds(2);
                _lastSend = DateTime.UtcNow;
                await runtime.Coordinator.SendAsync(phones[other ? 1 : 0].DeviceId);
            }
            else await runtime.Coordinator.PullAsync(phones[0].DeviceId);
        }
        catch (Exception ex) { ContinueStatus.Text = ex.Message; }
    }

    private static void CopyVerificationCode(string text)
    {
        if (!System.Text.RegularExpressions.Regex.IsMatch(text, @"(?i)\b(code|otp|pin|tan|einmalcode|bestätigungscode|verification)\b")) return;
        var digits = System.Text.RegularExpressions.Regex.Matches(text, @"(?<!\d)\d{4,8}(?!\d)");
        if (digits.Count != 1) return;
        try
        {
            var data = new System.Windows.DataObject();
            data.SetText(digits[0].Value);
            data.SetData("Pairly.LocalOnly", "1");
            data.SetData("ExcludeClipboardContentFromMonitorProcessing", new MemoryStream(new byte[4]));
            System.Windows.Clipboard.SetDataObject(data, true);
        }
        catch (System.Runtime.InteropServices.ExternalException) { }
    }

    private StackPanel ContinueCard(string title)
    {
        var card = new StackPanel();
        card.Children.Add(new TextBlock { Text = title, FontSize = 17, FontWeight = FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0,0,0,8) });
        ContinueContent.Children.Add(new Border { Style = (Style)FindResource("PageCard"), Padding = new Thickness(16), Margin = new Thickness(0,0,0,12), Child = card });
        return card;
    }

    private Button ActionButton(Panel panel, string title, Func<Task> run)
    {
        var button = new Button { Content = title, Style = (Style)FindResource("SubtleButton"), Margin = new Thickness(0,2,8,2) };
        button.Click += async (_, _) =>
        {
            button.IsEnabled = false;
            try { await run(); }
            catch (Exception ex) { ContinueStatus.Text = ex.Message; }
            finally { button.IsEnabled = true; }
        };
        panel.Children.Add(button);
        return button;
    }

    private void Toggle(Panel panel, string label, bool active, Action<bool> change)
    {
        var box = new CheckBox { Content = label, IsChecked = active, Margin = new Thickness(0,5,0,5), Style = (Style)FindResource("ToggleSwitch") };
        box.Click += (_, _) =>
        {
            try { change(box.IsChecked == true); _continuity!.Host.Save(); }
            catch (Exception ex) { ContinueStatus.Text = ex.Message; RenderContinue(); }
        };
        panel.Children.Add(box);
    }

    private void RenderContinue()
    {
        if (_continuity is not { } runtime || ContinueContent is null) return;
        var host = runtime.Host;
        var coordinator = runtime.Coordinator;
        var options = host.Options;
        ContinueContent.Children.Clear();
        foreach (var request in runtime.Browser.PendingApprovals)
            ActionButton(ContinueCard(request.Browser), Tr("Allow browser", "Browser erlauben"), async () => { await runtime.Browser.ApproveAsync(request.ConnectionId); RenderContinue(); });

        if (_showAccess) { RenderContinueSettings(runtime); return; }
        var phones = coordinator.GetDevices().Skip(1).Where(x => x.Online).ToArray();
        if (phones.Length == 0)
        {
            var card = ContinueCard(Tr("Choose what each device can do", "Zugriff je Gerät festlegen"));
            card.Children.Add(new TextBlock { Text = Tr("Enable handoff here and on Android under Continue. Existing pairing and phone features stay unchanged.", "Aktiviere die Übergabe hier und auf Android unter Fortsetzen. Die bisherige Kopplung bleibt erhalten."), TextWrapping = TextWrapping.Wrap });
            ActionButton(card, L.T("settings"), () => { _showAccess = true; RenderContinue(); return Task.CompletedTask; });
        }
        foreach (var phone in phones)
        {
            void ActivityRows(IEnumerable<Activity> items, bool incoming)
            {
                var card = ContinueCard((incoming ? Tr("From ", "Von ") : Tr("Send to ", "Senden an ")) + phone.Name);
                foreach (var activity in items)
                {
                    var row = new WrapPanel { Margin = new Thickness(0,2,0,6) };
                    card.Children.Add(row);
                    row.Children.Add(new TextBlock { Text = activity.Title, Width = 260, TextTrimming = TextTrimming.CharacterEllipsis, ToolTip = activity.Title, VerticalAlignment = VerticalAlignment.Center });
                    var from = incoming ? phone.DeviceId : coordinator.LocalDeviceId;
                    var to = incoming ? coordinator.LocalDeviceId : phone.DeviceId;
                    Task Send(HandoffChoice? choice, string mode = HandoffModes.Auto) => incoming
                        ? coordinator.PullAsync(from, activity.Id, mode: mode, choice: choice)
                        : coordinator.SendAsync(to, activity.Id, mode, choice);
                    var choices = coordinator.Options(activity, from, to);
                    var saved = coordinator.Remembered(activity, from, to);
                    var picker = new ComboBox { MinWidth = 120, DisplayMemberPath = "Label", ItemsSource = choices, SelectedItem = saved ?? choices.FirstOrDefault() };
                    if (choices.Count > 1) row.Children.Add(picker);
                    ActionButton(row, incoming ? L.T("continue_title") : Tr("Send", "Senden"), () =>
                        Send(picker.SelectedItem is HandoffChoice chosen ? chosen with { Remember = true } : saved));
                    if (incoming || HandoffCoordinator.CanStream(activity) && host.Allows(phone.DeviceId, Access.Stream))
                        ActionButton(row, incoming ? Tr("Mirror", "Spiegeln") : "Stream", () => Send(null, HandoffModes.Stream));
                }
            }
            ActivityRows(phone.Activities, true);
            ActivityRows(coordinator.LocalActivities, false);
        }
        if (host.WindowStreams.IsStreaming)
            ActionButton(ContinueContent, Tr("Stop streaming", "Stream beenden"), () => { host.WindowStreams.StopAll(); return Task.CompletedTask; });
        var history = ContinueCard(Tr("Recent handoffs", "Letzte Übergaben"));
        foreach (var record in coordinator.History.Recent)
        {
            var row = new WrapPanel();
            history.Children.Add(row);
            row.Children.Add(new TextBlock { Text = record.Event.Title + " · " + record.Outcome, VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.Wrap });
            var recovery = coordinator.Recovery(record);
            if (recovery.Retry) ActionButton(row, Tr("Retry", "Wiederholen"), async () =>
            {
                if (!record.Event.Unconfirmed || MessageBox.Show(this, Tr("It may have opened already. Retry?", "Möglicherweise bereits geöffnet. Erneut versuchen?"), "Pairly", MessageBoxButton.YesNo) == MessageBoxResult.Yes)
                    await coordinator.RecoverAsync(record.Event.RequestId);
            });
            if (recovery.Stream) ActionButton(row, Tr("Stream instead", "Stattdessen streamen"), () => coordinator.RecoverAsync(record.Event.RequestId, true));
        }
        ActionButton(history, Tr("Clear history on all devices", "Verlauf auf allen Geräten löschen"), () => { coordinator.History.Clear(); RenderContinue(); return Task.CompletedTask; });
    }

    private void RenderContinueSettings(ContinuityRuntime runtime)
    {
        var host = runtime.Host;
        var options = host.Options;
        foreach (var device in host.Devices.GetDevices())
        {
            var id = device.DeviceId;
            var name = host.DeviceNames.Get(id) ?? device.DisplayName;
            var card = ContinueCard(name);
            foreach (var (permission, label) in new[] {
                (Access.Handoff, Tr("Share activities, open apps and links", "Aktivitäten teilen, Apps und Links öffnen")),
                (Access.History, Tr("Share handoff history", "Übergabeverlauf teilen")),
                (Access.Remote, Tr("Control PC input, apps and media", "Eingabe, Apps und Medien steuern")),
                (Access.Stream, Tr("Stream and control PC windows", "PC-Fenster streamen und steuern")),
                (Access.Library, Tr("Watch recordings and edit player highlights", "Aufnahmen ansehen und Highlights bearbeiten")),
                (Access.SignIn, Tr("Offer Windows sign-in over Remote Desktop (NLA)", "Windows-Anmeldung über Remotedesktop anbieten (NLA)")),
                (Access.Desktop, Tr("Show full desktop with PC control", "Gesamten Desktop mit PC-Steuerung anzeigen")),
                (Access.Audio, Tr("Stream audio in either direction", "Audio in beide Richtungen übertragen")),
                (Access.Power, Tr("Lock, sleep and shut down PC", "PC sperren, Energiesparmodus und Herunterfahren")),
                (Access.Folders, Tr("Read shared PC folders", "Freigegebene Ordner lesen")),
                (Access.Wake, Tr("Wake PC and use wake relays", "PC über Netzwerk wecken")),
                (Access.Hotspot, Tr("Request phone hotspot", "Hotspot anfordern")) })
                Toggle(card, label, host.Allows(id, permission), on => host.Grant(id, on ? host.Granted(id) | permission : host.Granted(id) & ~permission));
            if (host.Coordinator is { } endpoint)
                Toggle(card, Tr("Share public IP for discovery via ", "Öffentliche IP zur Suche teilen über ") + endpoint.Host,
                    host.Allows(id, Access.Discovery), on => host.Grant(id, on ? host.Granted(id) | Access.Discovery : host.Granted(id) & ~Access.Discovery));
            var buttons = new WrapPanel();
            card.Children.Add(buttons);
            ActionButton(buttons, Tr("Rename", "Umbenennen"), async () =>
            {
                if (await PromptAsync(Tr("Device name", "Gerätename"), name, "OK") is { } updated) host.DeviceNames.Set(id, updated);
                RenderContinue();
            });
            ActionButton(buttons, options.DefaultPhone == id ? Tr("Default phone", "Standardgerät") : Tr("Make default", "Als Standard festlegen"),
                () => { options.DefaultPhone = id; host.Save(); runtime.PublishDevicesToBrowsers(); RenderContinue(); return Task.CompletedTask; });
            if (host.Allows(id, Access.Hotspot)) ActionButton(buttons, "Hotspot", async () =>
            {
                var profile = await PromptAsync(Tr("Saved Wi-Fi profile", "Gespeichertes WLAN-Profil"), name, "OK");
                if (profile == null || !HotspotJoin.SavedNetworks().Contains(profile)) return;
                if (await host.SendAsync(id, MessageTypes.HotspotOpen, new { }))
                    ContinueStatus.Text = await HotspotJoin.JoinAsync(profile, TimeSpan.FromSeconds(45), _cts.Token) ? "Connected" : "Hotspot unavailable";
            });
        }
        var general = ContinueCard(L.T("settings"));
        Toggle(general, Tr("Allow browser extension", "Browser-Erweiterung erlauben"), options.Browser, on => { options.Browser = on; if (!on) runtime.Browser.DisconnectAll(); });
        ActionButton(general, Tr("Open extension folder", "Erweiterungsordner öffnen"), () => { StartShell(Path.Combine(AppContext.BaseDirectory, "browser-extension")); return Task.CompletedTask; });
        foreach (var item in runtime.Browser.Approvals!.Approved)
            ActionButton(general, Tr("Remove ", "Entfernen: ") + item.Browser, () => { runtime.Browser.Approvals.Revoke(item.Id); runtime.Browser.DisconnectAll(); RenderContinue(); return Task.CompletedTask; });
        Toggle(general, Tr("Look up media titles on YouTube and Cinemeta", "Medientitel bei YouTube und Cinemeta suchen"), options.Lookups, on => options.Lookups = on);
        Toggle(general, Tr("Offer to continue on return", "Beim Zurückkehren Fortsetzen anbieten"), options.Suggestions, on => options.Suggestions = on);
        Toggle(general, Tr("Bluetooth proximity suggestions", "Vorschläge über Bluetooth-Nähe"), options.Nearby, on => { options.Nearby = on; if (on) runtime.Nearby.Start(); else runtime.Nearby.Dispose(); });
        Toggle(general, Tr("Copy verification codes locally", "Bestätigungscodes lokal kopieren"), options.CopyCodes, on => options.CopyCodes = on);
        Toggle(general, Tr("Open received media and PDFs", "Empfangene Medien und PDFs öffnen"), options.AutoOpen, on => options.AutoOpen = on);
        Toggle(general, Tr("Also play streamed apps on PC speakers", "Übertragene Apps auch am PC wiedergeben"), options.PlayOnBoth, on => options.PlayOnBoth = on);
        Toggle(general, Tr("Stream window audio", "Fensterton übertragen"), options.StreamAudio, on => options.StreamAudio = on);
        general.Children.Add(new TextBlock { Text = Tr("Stream quality", "Streamingqualität"), Margin = new Thickness(0,6,0,4) });
        var quality = new ComboBox { ItemsSource = Enum.GetValues<StreamQuality>(), SelectedItem = options.Quality };
        quality.SelectionChanged += (_, _) => { options.Quality = (StreamQuality)quality.SelectedItem; host.Save(); };
        general.Children.Add(quality);
        Toggle(general, Tr("Global shortcuts", "Globale Tastenkürzel"), options.Hotkeys, on => { options.Hotkeys = on; RegisterContinueKeys(); });
        foreach (var action in Enum.GetValues<HotkeyAction>())
        {
            var label = action switch
            {
                HotkeyAction.SendToPhone => Tr("Send to phone", "An Handy senden"),
                HotkeyAction.ContinueHere => Tr("Continue here", "Hier fortsetzen"),
                _ => Tr("Choose activity", "Aktivität auswählen")
            };
            var key = ActionButton(general, label + " · " + Shortcut(action), () => Task.CompletedTask);
            key.PreviewKeyDown += (_, e) =>
            {
                if (Hotkey.FromKeyEvent(e.Key == Key.System ? e.SystemKey : e.Key, Keyboard.Modifiers) is not { } next) return;
                e.Handled = true;
                options.Shortcuts[action.ToString()] = next.Packed;
                host.Save();
                RegisterContinueKeys();
                key.Content = label + " · " + next;
            };
        }
        var folders = ContinueCard(Tr("Read-only shared folders", "Schreibgeschützte Freigaben"));
        ActionButton(folders, Tr("Add folder", "Ordner hinzufügen"), () =>
        {
            var choose = new Microsoft.Win32.OpenFolderDialog();
            if (choose.ShowDialog(this) == true)
            {
                options.Folders = options.Folders.Append(choose.FolderName).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
                host.Save();
                RenderContinue();
            }
            return Task.CompletedTask;
        });
        foreach (var path in options.Folders)
            ActionButton(folders, Tr("Remove ", "Entfernen: ") + path, () => { options.Folders = options.Folders.Where(x => x != path).ToArray(); host.Save(); RenderContinue(); return Task.CompletedTask; });
        foreach (var app in runtime.Apps.Preferences)
            ActionButton(general, Tr("Forget choice for ", "Auswahl vergessen für ") + app.SourceName, () => { runtime.Apps.Forget(app.Key); RenderContinue(); return Task.CompletedTask; });
        ActionButton(ContinueContent, L.T("continue_title"), () => { _showAccess = false; RenderContinue(); return Task.CompletedTask; });
    }
}
