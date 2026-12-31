using System.Net.NetworkInformation;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Pairly.Server;
using Pairly.Windows.Localization;
using Button = System.Windows.Controls.Button;

namespace Pairly.Windows;

/// <summary>Help: what usually keeps a phone from reaching this PC, checked one by one.</summary>
public partial class MainWindow
{
    private const int DiscoveryPort = 7817;
    private static readonly int[] PhoneTcpPorts = [HostIdentity.SecureLanPort, Pairly.Server.Streaming.StreamListener.Port];

    private enum Verdict { Good, Unsure, Bad }

    private sealed record CheckResult(Verdict Verdict, string Text, string? Action = null, string? Target = null);

    private async void ConnectionCheck_Click(object sender, RoutedEventArgs e)
    {
        ConnectionCheckButton.IsEnabled = false;
        ConnectionCheckResults.Children.Clear();
        try
        {
            var results = await Task.Run(CheckThisPc);
            foreach (var device in _devices)
            {
                results.Add(new CheckResult(device.Connected ? Verdict.Good : Verdict.Bad,
                    L.F(device.Connected ? "check_phone_ok" : "check_phone_bad", device.DisplayName)));
            }

            foreach (var result in results) ConnectionCheckResults.Children.Add(CheckRow(result));
        }
        finally
        {
            ConnectionCheckButton.IsEnabled = true;
        }
    }

    private static List<CheckResult> CheckThisPc()
    {
        var results = new List<CheckResult>();
        var network = IPGlobalProperties.GetIPGlobalProperties();
        var tcp = network.GetActiveTcpListeners().Select(endpoint => endpoint.Port).ToHashSet();
        var closed = PhoneTcpPorts.Where(port => !tcp.Contains(port)).ToList();
        if (network.GetActiveUdpListeners().All(endpoint => endpoint.Port != DiscoveryPort)) closed.Add(DiscoveryPort);
        results.Add(closed.Count == 0
            ? new CheckResult(Verdict.Good, L.T("check_host_ok"))
            : new CheckResult(Verdict.Bad, L.F("check_host_bad", closed[0])));

        var addresses = GetLocalIPv4Addresses();
        results.Add(addresses.Length > 0
            ? new CheckResult(Verdict.Good, L.F("check_address_ok", string.Join(", ", addresses)))
            : new CheckResult(Verdict.Bad, L.T("check_address_bad")));

        if (IsNetworkPublic() is { } isPublic)
        {
            results.Add(isPublic
                ? new CheckResult(Verdict.Unsure, L.T("check_network_bad"), L.T("check_network_open"), "ms-settings:network-status")
                : new CheckResult(Verdict.Good, L.T("check_network_ok")));
        }

        results.Add(FirewallVerdict() switch
        {
            Verdict.Good => new CheckResult(Verdict.Good, L.T("check_firewall_ok")),
            Verdict.Bad => new CheckResult(Verdict.Bad, L.T("check_firewall_bad"), L.T("check_firewall_open"), "firewall.cpl"),
            _ => new CheckResult(Verdict.Unsure, L.T("check_firewall_unknown"), L.T("check_firewall_open"), "firewall.cpl")
        });
        return results;
    }

    /// <summary>Asks Windows' network list; null when it cannot say.</summary>
    private static bool? IsNetworkPublic()
    {
        try
        {
            var type = Type.GetTypeFromCLSID(new Guid("DCB00C01-570F-4A9B-8D69-199FDBA5723B"));
            if (type is null || Activator.CreateInstance(type) is not { } instance) return null;
            dynamic manager = instance;
            var any = false;
            foreach (dynamic network in manager.GetNetworks(1)) // connected ones
            {
                any = true;
                if ((int)network.GetCategory() != 0) return false; // private or domain
            }

            return any ? true : null;
        }
        catch (Exception ex) when (ex is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException)
        {
            return null;
        }
    }

    /// <summary>Reads the firewall rules for this program; nothing is changed.</summary>
    private static Verdict FirewallVerdict()
    {
        try
        {
            var type = Type.GetTypeFromProgID("HNetCfg.FwPolicy2");
            if (type is null || Environment.ProcessPath is not { } program || Activator.CreateInstance(type) is not { } instance) return Verdict.Unsure;
            dynamic policy = instance;
            int profile = policy.CurrentProfileTypes;
            var allowed = false;
            foreach (dynamic rule in policy.Rules)
            {
                if (!(bool)rule.Enabled || (int)rule.Direction != 1 || ((int)rule.Profiles & profile) == 0) continue;
                if (!string.Equals((string?)rule.ApplicationName, program, StringComparison.OrdinalIgnoreCase)) continue;
                if ((int)rule.Action == 0) return Verdict.Bad; // a block wins over every allow
                allowed = true;
            }

            return allowed ? Verdict.Good : Verdict.Unsure;
        }
        catch (Exception ex) when (ex is COMException or UnauthorizedAccessException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException)
        {
            return Verdict.Unsure;
        }
    }

    private DockPanel CheckRow(CheckResult result)
    {
        var row = new DockPanel { Margin = new Thickness(0, 10, 0, 0) };
        var mark = new TextBlock
        {
            Text = result.Verdict switch { Verdict.Good => "\xE73E", Verdict.Bad => "\xE783", _ => "\xE7BA" },
            Style = (Style)FindResource("IconGlyph"),
            FontSize = 14,
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 2, 10, 0)
        };
        mark.SetResourceReference(TextBlock.ForegroundProperty, result.Verdict switch { Verdict.Good => "SuccessBrush", Verdict.Bad => "DangerBrush", _ => "CautionBrush" });
        row.Children.Add(mark);
        if (result is { Action: { } action, Target: { } target })
        {
            var button = new Button { Content = action, Style = (Style)FindResource("TextLinkButton"), VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(12, -4, 0, 0) };
            button.Click += (_, _) => StartShell(target);
            DockPanel.SetDock(button, Dock.Right);
            row.Children.Add(button);
        }

        row.Children.Add(new TextBlock { Text = result.Text, TextWrapping = TextWrapping.Wrap, TextTrimming = TextTrimming.None });
        AutomationProperties.SetName(row, result.Text);
        return row;
    }
}
