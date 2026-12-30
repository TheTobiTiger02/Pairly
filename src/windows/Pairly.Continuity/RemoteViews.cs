using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Microsoft.Win32;
using Pairly.Continuity.Apps;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity;

/// <summary>Offers short-lived choices. The peer never supplies a shell command or a window handle.</summary>
internal sealed class RemoteViews(ContinuityHost host, PcApps apps)
{
    private sealed record Choice(string Name, WindowInfo? Window, CatalogApp? App);
    private sealed record Menu(DateTimeOffset Until, Dictionary<string, Choice> Choices);
    // Previews is absent from older phones; only those that ask get icons and pictures.
    private sealed record Request(string RequestId, string Target, bool Previews = false);
    private const int MaxPreviews = 16;
    private readonly ConcurrentDictionary<string, Menu> _menus = new();

    private static string? LogonPin()
    {
        const string terminal = @"HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Control\Terminal Server";
        const string listener = terminal + @"\WinStations\RDP-Tcp";
        if (Registry.GetValue(terminal, "fDenyTSConnections", null) is not 0 ||
            Registry.GetValue(listener, "UserAuthentication", null) is not 1 ||
            Registry.GetValue(listener, "PortNumber", null) is not 3389) return null;
        using var store = new X509Store("Remote Desktop", StoreLocation.LocalMachine);
        store.Open(OpenFlags.ReadOnly | OpenFlags.OpenExistingOnly);
        var certs = store.Certificates;
        try
        {
            var valid = certs.Cast<X509Certificate2>().Where(cert =>
                cert.NotBefore <= DateTime.Now && cert.NotAfter > DateTime.Now).ToArray();
            return valid.Length == 1 ? Convert.ToBase64String(valid[0].GetCertHash(HashAlgorithmName.SHA256)) : null;
        }
        finally { foreach (var cert in certs) cert.Dispose(); }
    }

    /// <summary>Follows the list with one small picture per open window, so the list itself appears at once.</summary>
    private async Task SendPreviewsAsync(string id, string requestId, bool desktop, Dictionary<string, Choice> entries)
    {
        try
        {
            if (desktop && await Task.Run(() => WindowPictures.Desktop()) is { } screen)
                await host.SendAsync(id, "pc.view.preview", new { requestId, key = "desktop", image = Convert.ToBase64String(screen) });
            foreach (var (key, choice) in entries.Where(pair => pair.Value.Window != null).Take(MaxPreviews))
            {
                if (!host.IsConnected(id) || !host.Allows(id, Access.Remote | Access.Stream) || PresenceMonitor.IsLocked()
                    || !_menus.TryGetValue(id, out var menu) || menu.Choices != entries) return;
                if (await Task.Run(() => WindowPictures.Preview(choice.Window!.Handle)) is { } picture)
                    await host.SendAsync(id, "pc.view.preview", new { requestId, key, image = Convert.ToBase64String(picture) });
            }
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            host.Diagnostics.Record(DiagnosticsCategory.Stream, "view.preview_failed", ex.GetType().Name, id);
        }
    }

    public async Task ReceiveAsync(string id, Envelope envelope)
    {
        if (envelope.Type != "pc.view" || !host.Allows(id, Access.Remote)) return;
        var request = envelope.ReadRequired<Request>();
        if (!Guid.TryParseExact(request.RequestId, "N", out _) || request.Target is not { Length: <= 64 }) return;
        var requestId = request.RequestId;
        Task Reply(string error) => host.SendAsync(id, "pc.views", new { requestId, error });
        try
        {
            if (PresenceMonitor.IsLocked())
            {
                if (request.Target == "list" && host.Allows(id, Access.SignIn) &&
                    (host.Allows(id, Access.Desktop) || host.Allows(id, Access.Stream)) && LogonPin() is { } pin)
                    await host.SendAsync(id, "pc.views", new { requestId, pin, machine = Environment.MachineName });
                else await Reply("Windows is locked. Sign-in requires Remote Desktop, NLA and Pairly sign-in permission.");
                return;
            }
            var desktop = host.Allows(id, Access.Desktop);
            var windows = host.Allows(id, Access.Stream);
            if (request.Target == "list")
            {
                var entries = new Dictionary<string, Choice>();
                if (windows)
                {
                    foreach (var item in DesktopWindows.OpenWindows())
                        entries[Guid.NewGuid().ToString("N")] = new(item.Title, item, null);
                    if (host.Allows(id, Access.Handoff))
                        foreach (var app in apps.Apps.Take(512))
                            entries[Guid.NewGuid().ToString("N")] = new(app.Name, null, app);
                }
                _menus[id] = new(DateTimeOffset.UtcNow.AddMinutes(2), entries);
                var icons = new Dictionary<string, string>();
                if (request.Previews)
                {
                    foreach (var window in entries.Values.Select(choice => choice.Window).OfType<WindowInfo>().DistinctBy(window => window.ProcessName))
                        if (WindowPictures.Icon(window) is { } icon) icons[window.ProcessName] = Convert.ToBase64String(icon);
                }
                var targets = entries.Select(pair => new
                {
                    key = pair.Key,
                    name = pair.Value.Name[..Math.Min(120, pair.Value.Name.Length)],
                    running = pair.Value.Window != null,
                    app = request.Previews ? pair.Value.Window?.ProcessName : null
                });
                await host.SendAsync(id, "pc.views", new { requestId, targets, desktop, icons = request.Previews ? icons : null });
                if (request.Previews) _ = SendPreviewsAsync(id, requestId, desktop, entries);
                return;
            }

            if (!host.MediaChannels.IsOpen(id)) { await Reply("Media link unavailable. Retry when connected."); return; }
            StreamOffer offer;
            string profile;
            if (request.Target == "desktop" && desktop)
            {
                offer = host.WindowStreams.StartDesktop(id, requestId);
                profile = "desktop";
            }
            else if (windows && _menus.TryRemove(id, out var menu) && menu.Until > DateTimeOffset.UtcNow &&
                menu.Choices.TryGetValue(request.Target, out var choice))
            {
                var window = choice.Window;
                if (choice.App is { } app && host.Allows(id, Access.Handoff) && apps.Apps.Contains(app))
                {
                    AppDirectory.Launch(app.Id);
                    for (int attempt = 0; attempt < 12 && window == null; attempt++)
                    {
                        await Task.Delay(250);
                        if (!host.IsConnected(id) || !host.Allows(id, Access.Remote | Access.Stream | Access.Handoff)) return;
                        window = DesktopWindows.MainWindowOf(app.BrowserExe ?? app.Id);
                    }
                }
                if (window == null || DesktopWindows.Describe(window.Handle)?.ProcessId != window.ProcessId)
                {
                    await Reply("Refresh and select the running window.");
                    return;
                }
                if (PresenceMonitor.IsLocked()) { await Reply("Windows is locked."); return; }
                offer = host.WindowStreams.Start(id, window.Handle, window.Title, requestId);
                profile = window.ProcessName;
            }
            else { await Reply("View unavailable. Check PC permissions and refresh."); return; }
            await host.SendAsync(id, "pc.views", new { requestId, offer, profile });
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            host.Diagnostics.Record(DiagnosticsCategory.Stream, "view.failed", ex.GetType().Name, id);
            await Reply("Could not open this view. Check the PC and try again.");
        }
    }
}
