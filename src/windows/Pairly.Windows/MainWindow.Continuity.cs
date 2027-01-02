using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Pairly.Continuity;
using Pairly.Continuity.Documents;
using Pairly.Continuity.MediaEngine;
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
            runtime.Host.Documents.Store.Changed += () => Dispatcher.BeginInvoke(() =>
            {
                if (MainTabs.SelectedIndex == 9 && !_showAccess) RenderContinue();
            });
            runtime.Host.Documents.Happened += (record, what) => Dispatcher.BeginInvoke(() => DocumentHappened(record, what));
            StartDocumentSending(runtime);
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
            PhoneAudioHint.Text = L.T("audio_not_allowed");
            PhoneAudioHint.Visibility = PhoneAudioAllow.Visibility = Visibility.Visible;
            SelectPage(HomeTabIndex);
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

    /// <summary>The permission, right where it was missing.</summary>
    private void PhoneAudioAllow_Click(object sender, RoutedEventArgs e)
    {
        if (_continuity?.Host is not { } host || GetSelectedDevice() is not { } device) return;
        host.Grant(device.DeviceId, host.Granted(device.DeviceId) | Access.Audio);
        PhoneAudioHint.Visibility = PhoneAudioAllow.Visibility = Visibility.Collapsed;
        RequestPhoneAudio(device.DeviceId, true);
    }

    private void UpdatePhoneAudio()
    {
        if (PhoneAudioLabel == null) return;
        PhoneAudioHint.Visibility = PhoneAudioAllow.Visibility = Visibility.Collapsed;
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
        if (action == HotkeyAction.SendToPhone && await SendDocumentInFrontAsync()) return;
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

    /// <summary>A document in front goes first: music playing somewhere is not what the shortcut means then.</summary>
    private async Task<bool> SendDocumentInFrontAsync()
    {
        if (_documentWindows.Values.FirstOrDefault(item => item.IsActive) is { } live) { await SendDocumentAsync(live.DocumentPath, null); return true; }
        if (DesktopWindows.Foreground() is not { } window || window.ProcessId == Environment.ProcessId) return false;
        try
        {
            if (await Task.Run(() => DocumentService.Prepare(window)) is not { } path) return false;
            await SendDocumentAsync(path, null);
        }
        catch (Exception ex) { ContinueStatus.Text = ex.Message; }

        return true;
    }

    private static void CopyVerificationCode(string text)
    {
        if (OneTimeCode.Find(text) is { Length: > 0 } code) OneTimeCode.Copy(code);
    }


    private StackPanel ContinueCard(string title)
    {
        ContinueContent.Children.Add(new TextBlock { Text = title, Style = (Style)FindResource("SectionTitle"), TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 14, 0, 6) });
        var card = new StackPanel();
        ContinueContent.Children.Add(new Border { Style = (Style)FindResource("PageCard"), Padding = new Thickness(16, 6, 12, 6), Child = card });
        return card;
    }

    /// <summary>A row in a card: text on the left, what can be done on the right, a hairline to the row above.</summary>
    private static DockPanel ContinueRow(Panel card, string title, string? detail, params UIElement[] right)
    {
        if (card.Children.Count > 0)
        {
            var line = new Border { Height = 1, Margin = new Thickness(0, 4, 0, 4) };
            line.SetResourceReference(Border.BackgroundProperty, "DividerBrush");
            card.Children.Add(line);
        }

        var row = new DockPanel { MinHeight = 38 };
        var actions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(16, 0, 0, 0) };
        foreach (var item in right) actions.Children.Add(item);
        DockPanel.SetDock(actions, Dock.Right);
        row.Children.Add(actions);
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        text.Children.Add(new TextBlock { Text = title, TextTrimming = TextTrimming.CharacterEllipsis, ToolTip = title });
        if (detail is not null)
        {
            var caption = new TextBlock { Text = detail, TextWrapping = TextWrapping.Wrap, TextTrimming = TextTrimming.None, Margin = new Thickness(0, 1, 0, 0) };
            caption.SetResourceReference(StyleProperty, "CaptionText");
            text.Children.Add(caption);
        }
        row.Children.Add(text);
        card.Children.Add(row);
        return row;
    }

    private static void ContinueNote(Panel card, string text)
    {
        var note = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap, TextTrimming = TextTrimming.None, Margin = new Thickness(0, 8, 0, 8) };
        note.SetResourceReference(StyleProperty, "BodyText");
        card.Children.Add(note);
    }

    /// <summary>What most people never need, one click away.</summary>
    private StackPanel ContinueMore(Panel card, string title)
    {
        var inner = new StackPanel { Margin = new Thickness(8, 4, 0, 4) };
        card.Children.Add(new System.Windows.Controls.Expander { Header = title, Content = inner, Margin = new Thickness(-8, 4, 0, 4) });
        return inner;
    }

    private Button ActionButton(Panel panel, string title, Func<Task> run)
    {
        var button = MakeButton(title, run);
        panel.Children.Add(button);
        return button;
    }

    private Button MakeButton(string title, Func<Task> run, string style = "SecondaryButton")
    {
        var button = new Button { Content = title, Style = (Style)FindResource(style), Margin = new Thickness(0, 2, 8, 2), HorizontalAlignment = System.Windows.HorizontalAlignment.Left };
        button.Click += async (_, _) =>
        {
            button.IsEnabled = false;
            try { await run(); }
            catch (Exception ex) { ContinueStatus.Text = ex.Message; }
            finally { button.IsEnabled = true; }
        };
        return button;
    }

    private void Toggle(Panel panel, string label, string? detail, bool active, Action<bool> change)
    {
        var box = new CheckBox { IsChecked = active, Style = (Style)FindResource("ToggleSwitch") };
        System.Windows.Automation.AutomationProperties.SetName(box, label);
        if (detail is not null) System.Windows.Automation.AutomationProperties.SetHelpText(box, detail);
        void Save(object sender, RoutedEventArgs e)
        {
            try { change(box.IsChecked == true); _continuity!.Host.Save(); }
            catch (Exception ex) { ContinueStatus.Text = ex.Message; RenderContinue(); }
        }

        box.Checked += Save;
        box.Unchecked += Save;
        ContinueRow(panel, label, detail, box);
    }

    private void RenderContinue()
    {
        if (_continuity is not { } runtime || ContinueContent is null) return;
        var host = runtime.Host;
        var coordinator = runtime.Coordinator;
        ContinueContent.Children.Clear();
        ContinueTitle.Text = L.T(_showAccess ? "continue_access" : "continue_title");
        ContinueSettingsButton.Content = L.T(_showAccess ? "action_back" : "continue_access");
        ContinueStatus.Text = _showAccess
            ? Tr("Everything is off until you turn it on. Changes apply at once.", "Alles ist aus, bis du es einschaltest. Änderungen gelten sofort.")
            : Tr("Pick up on this PC what is open on your phone, and the other way round.", "Mach an diesem PC weiter, wo du am Handy aufgehört hast, und umgekehrt.");
        foreach (var request in runtime.Browser.PendingApprovals)
            ContinueRow(ContinueCard(Tr("A browser wants to connect", "Ein Browser möchte sich verbinden")), request.Browser, null,
                MakeButton(Tr("Allow browser", "Browser erlauben"), async () => { await runtime.Browser.ApproveAsync(request.ConnectionId); RenderContinue(); }, "AccentButton"));

        if (_showAccess) { RenderContinueSettings(runtime); return; }
        var phones = coordinator.GetDevices().Skip(1).Where(x => x.Online).ToArray();
        if (phones.Length == 0)
        {
            var card = ContinueCard(Tr("On your phone", "Auf deinem Handy"));
            ContinueNote(card, host.Devices.GetDevices().Count == 0
                ? Tr("Add your phone first. What is open on it then appears here.", "Füge zuerst dein Handy hinzu. Was dort offen ist, erscheint dann hier.")
                : Tr("Nothing is shared yet. Turn on “Share what is open” here and under Continue on your phone.", "Es wird noch nichts geteilt. Schalte „Teilen, was offen ist“ hier und auf dem Handy unter Fortsetzen ein."));
            if (host.Devices.GetDevices().Count > 0)
                ActionButton(card, L.T("continue_access"), () => { _showAccess = true; RenderContinue(); return Task.CompletedTask; });
        }
        foreach (var phone in phones)
        {
            void ActivityRows(IEnumerable<Activity> items, bool incoming)
            {
                var card = ContinueCard(incoming ? Tr("On ", "Auf ") + phone.Name : Tr("On this PC", "Auf diesem PC"));
                foreach (var activity in items)
                {
                    var from = incoming ? phone.DeviceId : coordinator.LocalDeviceId;
                    var to = incoming ? coordinator.LocalDeviceId : phone.DeviceId;
                    Task Send(HandoffChoice? choice, string mode = HandoffModes.Auto) => incoming
                        ? coordinator.PullAsync(from, activity.Id, mode: mode, choice: choice)
                        : coordinator.SendAsync(to, activity.Id, mode, choice);
                    var choices = coordinator.Options(activity, from, to)
                        .Select(choice => choice.Kind == ChoiceKinds.Document ? choice with { Label = Tr("Open the file", "Datei öffnen") } : choice).ToArray();
                    var saved = coordinator.Remembered(activity, from, to);
                    var picker = new ComboBox { MinWidth = 130, Margin = new Thickness(0, 0, 8, 0), DisplayMemberPath = "Label", ItemsSource = choices, SelectedItem = saved ?? choices.FirstOrDefault() };
                    System.Windows.Automation.AutomationProperties.SetName(picker, Tr("Open with", "Öffnen mit"));
                    var right = new List<UIElement>();
                    if (choices.Length > 1) right.Add(picker);
                    if (incoming || HandoffCoordinator.CanStream(activity) && host.Allows(phone.DeviceId, Access.Stream))
                        right.Add(MakeButton(incoming ? Tr("Show phone screen", "Handybildschirm zeigen") : Tr("Show on phone", "Auf dem Handy zeigen"), () => Send(null, HandoffModes.Stream), "SubtleButton"));
                    right.Add(MakeButton(incoming ? Tr("Continue here", "Hier fortsetzen") : Tr("Continue on phone", "Auf dem Handy fortsetzen"), () =>
                        Send(picker.SelectedItem is HandoffChoice chosen ? chosen with { Remember = true } : saved)));
                    ContinueRow(card, activity.Title, null, [.. right]);
                }

                if (card.Children.Count == 0)
                    ContinueNote(card, incoming ? Tr("Nothing open that this PC can continue.", "Nichts offen, was dieser PC fortsetzen kann.")
                        : Tr("Nothing open that your phone can continue.", "Nichts offen, was dein Handy fortsetzen kann."));
            }
            ActivityRows(phone.Activities, true);
            ActivityRows(coordinator.LocalActivities, false);
        }
        if (host.WindowStreams.IsStreaming)
            ContinueRow(ContinueCard(Tr("Showing on your phone", "Wird auf dem Handy gezeigt")), Tr("A window of this PC", "Ein Fenster dieses PCs"), null,
                MakeButton(Tr("Stop", "Beenden"), () => { host.WindowStreams.StopAll(); return Task.CompletedTask; }));
        RenderDocuments(runtime);
        if (coordinator.History.Recent.Any())
        {
            var history = ContinueCard(Tr("Recent", "Zuletzt"));
            foreach (var record in coordinator.History.Recent)
            {
                var recovery = coordinator.Recovery(record);
                var right = new List<UIElement>();
                if (recovery.Stream) right.Add(MakeButton(Tr("Show its window instead", "Stattdessen das Fenster zeigen"), () => coordinator.RecoverAsync(record.Event.RequestId, true), "SubtleButton"));
                if (recovery.Retry) right.Add(MakeButton(Tr("Try again", "Erneut versuchen"), async () =>
                {
                    if (!record.Event.Unconfirmed || await ConfirmAsync("Pairly", Tr("It may have opened already. Try again?", "Es wurde möglicherweise schon geöffnet. Erneut versuchen?"), Tr("Try again", "Erneut versuchen")))
                        await coordinator.RecoverAsync(record.Event.RequestId);
                }));
                ContinueRow(history, record.Event.Title, OutcomeText(record), [.. right]);
            }
            ContinueContent.Children.Add(MakeButton(Tr("Clear on all devices", "Auf allen Geräten löschen"), () => { coordinator.History.Clear(); RenderContinue(); return Task.CompletedTask; }, "TextLinkButton"));
        }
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
            void Allow(Panel panel, Access permission, string label, string detail) =>
                Toggle(panel, label, detail, host.Allows(id, permission), on => host.Grant(id, on ? host.Granted(id) | permission : host.Granted(id) & ~permission));
            Allow(card, Access.Handoff, Tr("Share what is open", "Teilen, was offen ist"),
                Tr("Links, media and apps can be continued on the other device.", "Links, Medien und Apps lassen sich auf dem anderen Gerät fortsetzen."));
            Allow(card, Access.Remote, Tr("Use the phone as a remote", "Handy als Fernbedienung"),
                Tr("Mouse, keyboard, media keys and starting apps on this PC.", "Maus, Tastatur, Medientasten und Apps an diesem PC starten."));
            Allow(card, Access.Desktop, Tr("Show and control the whole desktop", "Ganzen Desktop zeigen und steuern"),
                Tr("Everything on this screen becomes visible on the phone.", "Alles auf diesem Bildschirm wird auf dem Handy sichtbar."));
            Allow(card, Access.Stream, Tr("Show and control single windows", "Einzelne Fenster zeigen und steuern"),
                Tr("The phone picks one window of this PC.", "Das Handy wählt ein Fenster dieses PCs."));
            Allow(card, Access.Audio, Tr("Play sound on the other device", "Ton auf dem anderen Gerät abspielen"),
                Tr("Phone sound on this PC and PC sound on the phone.", "Handyton an diesem PC und PC-Ton auf dem Handy."));
            Allow(card, Access.Folders, Tr("Read shared folders", "Freigegebene Ordner lesen"),
                Tr("Only the folders listed below, and nothing in them can be changed.", "Nur die Ordner unten, und darin lässt sich nichts ändern."));
            Allow(card, Access.Documents, Tr("Edit documents I send", "Dokumente ändern, die ich sende"),
                Tr("Changes come back into the file. Older versions are kept for 30 days. The device also needs \"Share what’s open with my PC\" turned on.", "Änderungen kommen zurück in die Datei. Ältere Versionen bleiben 30 Tage erhalten. Auf dem Gerät muss auch „Offenes mit meinem PC teilen“ an sein."));
            Allow(card, Access.Power, Tr("Lock, sleep and turn off", "Sperren, Energie sparen und ausschalten"),
                Tr("The phone can turn this PC off.", "Das Handy kann diesen PC ausschalten."));
            var more = ContinueMore(card, Tr("More", "Mehr"));
            Allow(more, Access.History, Tr("Share the history", "Verlauf teilen"),
                Tr("Both devices show what was continued lately.", "Beide Geräte zeigen, was zuletzt fortgesetzt wurde."));
            Allow(more, Access.Library, Tr("Watch recordings", "Aufnahmen ansehen"),
                Tr("Recordings of the player on this PC, and their highlights.", "Aufnahmen des Players auf diesem PC und ihre Highlights."));
            Allow(more, Access.Wake, Tr("Wake this PC", "Diesen PC aufwecken"),
                Tr("Over your network, also through another paired device.", "Über dein Netzwerk, auch mit Hilfe eines anderen gekoppelten Geräts."));
            Allow(more, Access.Hotspot, Tr("Ask for the phone's hotspot", "Hotspot des Handys anfordern"),
                Tr("This PC can use the phone's internet when it has none.", "Dieser PC kann das Internet des Handys nutzen, wenn er keins hat."));
            if (host.Coordinator is { } endpoint)
                Toggle(more, Tr("Find each other over the internet", "Einander über das Internet finden"),
                    Tr("Shares this PC's public address through ", "Teilt die öffentliche Adresse dieses PCs über ") + endpoint.Host + ".",
                    host.Allows(id, Access.Discovery), on => host.Grant(id, on ? host.Granted(id) | Access.Discovery : host.Granted(id) & ~Access.Discovery));
            var buttons = new WrapPanel { Margin = new Thickness(0, 6, 0, 4) };
            card.Children.Add(buttons);
            ActionButton(buttons, Tr("Rename", "Umbenennen"), async () =>
            {
                if (await PromptAsync(Tr("Device name", "Gerätename"), name, "OK") is { } updated) host.DeviceNames.Set(id, updated);
                RenderContinue();
            });
            if (options.DefaultPhone != id && host.Devices.GetDevices().Count > 1)
                ActionButton(buttons, Tr("Use as default phone", "Als Standardhandy verwenden"),
                    () => { options.DefaultPhone = id; host.Save(); runtime.PublishDevicesToBrowsers(); RenderContinue(); return Task.CompletedTask; });
            if (host.Allows(id, Access.Hotspot)) ActionButton(buttons, Tr("Join hotspot", "Mit Hotspot verbinden"), async () =>
            {
                var profile = await PromptAsync(Tr("Saved Wi-Fi profile", "Gespeichertes WLAN-Profil"), name, "OK");
                if (profile == null) return;
                if (!HotspotJoin.SavedNetworks().Contains(profile))
                {
                    ContinueStatus.Text = Tr("Windows has no saved Wi-Fi with that name.", "Windows kennt kein gespeichertes WLAN mit diesem Namen.");
                    return;
                }
                if (await host.SendAsync(id, MessageTypes.HotspotOpen, new { }))
                    ContinueStatus.Text = await HotspotJoin.JoinAsync(profile, TimeSpan.FromSeconds(45), _cts.Token)
                        ? L.T("connected") : Tr("The hotspot did not appear.", "Der Hotspot ist nicht erschienen.");
            });
        }

        var (installed, offered) = (RemoteHelper.Installed is not null, RemoteHelper.Bundled is not null);
        Button Helper(string text, Func<Task> act, string style = "SecondaryButton") => MakeButton(text, async () => { await act(); RenderContinue(); }, style);
        var unlock = ContinueCard(Tr("Unlock this PC from the phone", "Diesen PC vom Handy entsperren"));
        ContinueRow(unlock, Tr("With your fingerprint, also right after turning it on. Includes questions for administrator rights.", "Mit deinem Fingerabdruck, auch gleich nach dem Einschalten. Auch für Fragen nach Administratorrechten."),
            RemoteHelper.IsOutdated ? Tr("This version of Pairly brings an update for it.", "Diese Pairly-Version bringt ein Update dafür mit.")
                : installed ? Tr("On. Windows asks for your permission before it shows the phones.", "An. Windows fragt um Erlaubnis, bevor es die Handys zeigt.")
                : offered ? Tr("Off. Installs a Windows service that runs before you sign in. Windows asks for your permission.", "Aus. Installiert einen Windows-Dienst, der schon vor der Anmeldung läuft. Windows fragt um Erlaubnis.")
                : Tr("Not in the Store version of Pairly. The one from GitHub has it.", "Nicht in der Store-Version von Pairly. Die von GitHub hat es."),
            installed || offered ? Helper(RemoteHelper.IsOutdated ? Tr("Update", "Aktualisieren") : installed ? Tr("Phones", "Handys") : Tr("Set up", "Einrichten"), RemoteHelper.OpenAsync)
                : MakeButton(Tr("Open page", "Seite öffnen"), () => { RemoteHelper.OpenPage(); return Task.CompletedTask; }));
        if (installed) ContinueRow(unlock, Tr("Turn this off", "Das ausschalten"), Tr("Removes the service and the saved password.", "Entfernt den Dienst und das gespeicherte Passwort."),
            Helper(Tr("Remove", "Entfernen"), RemoteHelper.RemoveAsync, "SubtleButton"));

        var documents = ContinueCard(Tr("Documents", "Dokumente"));
        Toggle(documents, Tr("Show PDFs here while a device writes on them", "PDFs hier zeigen, während ein Gerät darauf schreibt"),
            Tr("A window opens with the first change and follows along, also while another program has the PDF open.", "Mit der ersten Änderung öffnet sich ein Fenster, das mitgeht, auch wenn ein anderes Programm die PDF offen hat."),
            options.DocumentWindow, on => { options.DocumentWindow = on; host.SendAccess(); });
        Toggle(documents, Tr("Button in the title bar of PDF programs", "Knopf in der Titelleiste von PDF-Programmen"),
            Tr("Sends the PDF in front with one click.", "Sendet die PDF im Vordergrund mit einem Klick."), options.DocumentButton, on => { options.DocumentButton = on; ApplyDocumentButton(runtime); });
        foreach (var program in options.NoButtonIn)
            ContinueRow(documents, DocumentButton.ProgramName(program), Tr("The button is hidden there.", "Dort ist der Knopf ausgeblendet."),
                MakeButton(Tr("Show", "Anzeigen"), () => { options.NoButtonIn = options.NoButtonIn.Where(item => item != program).ToArray(); host.Save(); _documentButton?.Refresh(); RenderContinue(); return Task.CompletedTask; }, "SubtleButton"));
        if (_updater.IsEnabled)
            Toggle(documents, Tr("Entry in the right-click menu of PDFs", "Eintrag im Rechtsklickmenü von PDFs"),
                Tr("On Windows 11 under Show more options, or with Shift and a right-click.", "Unter Windows 11 bei „Weitere Optionen anzeigen“ oder mit Umschalttaste und Rechtsklick."), options.DocumentMenu, on => { options.DocumentMenu = on; ApplyDocumentMenu(); });

        var folders = ContinueCard(Tr("Shared folders", "Freigegebene Ordner"));
        foreach (var path in options.Folders)
            ContinueRow(folders, path, null, MakeButton(Tr("Remove", "Entfernen"), () => { options.Folders = options.Folders.Where(x => x != path).ToArray(); host.Save(); RenderContinue(); return Task.CompletedTask; }, "SubtleButton"));
        ContinueRow(folders, options.Folders.Length == 0 ? Tr("No folder is shared.", "Kein Ordner ist freigegeben.") : Tr("Phones can read these, not change them.", "Handys können sie lesen, aber nicht ändern."), null,
            MakeButton(Tr("Add folder", "Ordner hinzufügen"), () =>
            {
                var choose = new Microsoft.Win32.OpenFolderDialog();
                if (choose.ShowDialog(this) == true)
                {
                    options.Folders = options.Folders.Append(choose.FolderName).Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
                    host.Save();
                    RenderContinue();
                }
                return Task.CompletedTask;
            }));

        var suggestions = ContinueCard(Tr("Suggestions and shortcuts", "Vorschläge und Tastenkürzel"));
        Toggle(suggestions, Tr("Offer to continue when you come back", "Beim Zurückkehren Fortsetzen anbieten"),
            Tr("A Windows notification with what was open on your phone.", "Eine Windows-Benachrichtigung mit dem, was auf dem Handy offen war."), options.Suggestions, on => options.Suggestions = on);
        Toggle(suggestions, Tr("Suggest when the phone is nearby", "Vorschlagen, wenn das Handy in der Nähe ist"),
            Tr("Uses Bluetooth on this PC.", "Nutzt Bluetooth an diesem PC."), options.Nearby, on => { options.Nearby = on; if (on) runtime.Nearby.Start(); else runtime.Nearby.Dispose(); });
        Toggle(suggestions, Tr("Copy one-time codes by themselves", "Einmalcodes automatisch kopieren"),
            Tr("From new phone notifications. They stay out of the clipboard history.", "Aus neuen Benachrichtigungen des Handys. Sie landen nicht im Zwischenablageverlauf."), options.CopyCodes, on => options.CopyCodes = on);
        Toggle(suggestions, Tr("Open received files", "Empfangene Dateien öffnen"),
            Tr("Pictures, videos, music and PDFs open as soon as they arrive.", "Bilder, Videos, Musik und PDFs öffnen sich, sobald sie ankommen."), options.AutoOpen, on => options.AutoOpen = on);
        Toggle(suggestions, Tr("Shortcuts in every app", "Tastenkürzel in jeder App"),
            Tr("Click a shortcut below and press new keys to change it.", "Klicke unten auf ein Kürzel und drücke neue Tasten, um es zu ändern."), options.Hotkeys, on => { options.Hotkeys = on; RegisterContinueKeys(); });
        foreach (var action in Enum.GetValues<HotkeyAction>())
        {
            var label = action switch
            {
                HotkeyAction.SendToPhone => Tr("Continue on phone", "Auf dem Handy fortsetzen"),
                HotkeyAction.ContinueHere => Tr("Continue here", "Hier fortsetzen"),
                _ => Tr("Open the Continue page", "Seite „Fortsetzen“ öffnen")
            };
            var key = MakeButton(Shortcut(action).ToString() ?? string.Empty, () => Task.CompletedTask);
            System.Windows.Automation.AutomationProperties.SetName(key, label + ": " + key.Content);
            key.PreviewKeyDown += (_, e) =>
            {
                if (Hotkey.FromKeyEvent(e.Key == Key.System ? e.SystemKey : e.Key, Keyboard.Modifiers) is not { } next) return;
                e.Handled = true;
                options.Shortcuts[action.ToString()] = next.Packed;
                host.Save();
                RegisterContinueKeys();
                key.Content = next.ToString();
            };
            ContinueRow(suggestions, label, null, key);
        }

        var streaming = ContinueCard(Tr("PC windows on the phone", "PC-Fenster auf dem Handy"));
        var quality = new ComboBox { MinWidth = 150, ItemsSource = Enum.GetValues<StreamQuality>().Select(QualityText).ToArray(), SelectedIndex = Array.IndexOf(Enum.GetValues<StreamQuality>(), options.Quality) };
        System.Windows.Automation.AutomationProperties.SetName(quality, Tr("Picture quality", "Bildqualität"));
        quality.SelectionChanged += (_, _) => { if (quality.SelectedIndex >= 0) { options.Quality = Enum.GetValues<StreamQuality>()[quality.SelectedIndex]; host.Save(); } };
        ContinueRow(streaming, Tr("Picture quality", "Bildqualität"), Tr("Lower it when the picture stutters.", "Senke sie, wenn das Bild ruckelt."), quality);
        Toggle(streaming, Tr("Send the window's sound", "Ton des Fensters übertragen"), null, options.StreamAudio, on => options.StreamAudio = on);
        Toggle(streaming, Tr("Keep playing on this PC too", "Auch an diesem PC weiter abspielen"), null, options.PlayOnBoth, on => options.PlayOnBoth = on);

        var away = new ComboBox { MinWidth = 150, ItemsSource = new[] { Tr("When I'm away", "Wenn ich weg bin"), Tr("Always", "Immer"), Tr("Never", "Nie") }, SelectedIndex = (int)options.AwayScreen };
        System.Windows.Automation.AutomationProperties.SetName(away, Tr("Black screen", "Schwarzer Bildschirm"));
        away.SelectionChanged += (_, _) => { if (away.SelectedIndex >= 0) { options.AwayScreen = (AwayScreen)away.SelectedIndex; host.Save(); } };
        ContinueRow(streaming, Tr("Black screen and lock while a phone uses this PC", "Schwarzer Bildschirm und Sperre, während ein Handy diesen PC nutzt"),
            Tr("Nobody here sees what you do. Using the PC's own keyboard or mouse ends it and locks Windows. Away means over Tailscale.", "Niemand hier sieht, was du tust. Tastatur oder Maus am PC beenden es und sperren Windows. Weg heißt: über Tailscale."), away);

        var browser = ContinueCard("Browser");
        Toggle(browser, Tr("Connect the browser extension", "Browser-Erweiterung verbinden"),
            Tr("Needed to continue a page or video at the same spot.", "Nötig, um eine Seite oder ein Video an derselben Stelle fortzusetzen."), options.Browser, on => { options.Browser = on; if (!on) runtime.Browser.DisconnectAll(); });
        foreach (var item in runtime.Browser.Approvals!.Approved)
            ContinueRow(browser, item.Browser, Tr("Allowed", "Erlaubt"), MakeButton(Tr("Remove", "Entfernen"), () => { runtime.Browser.Approvals.Revoke(item.Id); runtime.Browser.DisconnectAll(); RenderContinue(); return Task.CompletedTask; }, "SubtleButton"));
        Toggle(browser, Tr("Look up titles online", "Titel online nachschlagen"),
            Tr("Sends the title of a film or video to YouTube and Cinemeta to find it in the other app.", "Sendet den Titel eines Films oder Videos an YouTube und Cinemeta, um ihn in der anderen App zu finden."), options.Lookups, on => options.Lookups = on);
        ContinueRow(browser, Tr("Files of the extension", "Dateien der Erweiterung"), Tr("Load this folder in your browser under Extensions, developer mode.", "Lade diesen Ordner im Browser unter Erweiterungen, Entwicklermodus."),
            MakeButton(L.T("open_folder"), () => { StartShell(Path.Combine(AppContext.BaseDirectory, "browser-extension")); return Task.CompletedTask; }));
        foreach (var app in runtime.Apps.Preferences)
            ContinueRow(browser, app.SourceName, Tr("Always opens with the same app", "Öffnet sich immer mit derselben App"), MakeButton(Tr("Forget", "Vergessen"), () => { runtime.Apps.Forget(app.Key); RenderContinue(); return Task.CompletedTask; }, "SubtleButton"));
    }

    private static string OutcomeText(HandoffRecord record) => record.Event.Unconfirmed
        ? Tr("Not confirmed by the other device", "Vom anderen Gerät nicht bestätigt")
        : record.Event.Status switch
        {
            HandoffStatus.Opened => Tr("Continued", "Fortgesetzt"),
            HandoffStatus.Fallback => Tr("Opened, but not at the exact spot", "Geöffnet, aber nicht an der genauen Stelle"),
            HandoffStatus.Failed => Tr("Did not open", "Wurde nicht geöffnet"),
            _ => record.Outcome
        };

    private static string QualityText(StreamQuality quality) => quality switch
    {
        StreamQuality.Auto => Tr("Automatic", "Automatisch"),
        StreamQuality.High => Tr("Sharp", "Scharf"),
        StreamQuality.DataSaver => Tr("Save data", "Daten sparen"),
        _ => Tr("Fast reaction", "Schnelle Reaktion")
    };
}
