using System.Diagnostics;

namespace Pairly.Continuity.Net;

/// <summary>
/// Joins a phone's hotspot from this PC, once the phone has it on: through a Wi-Fi network Windows
/// already knows (it was joined once, so Windows has its password). Android doesn't tell other
/// apps a hotspot's name or password, so which saved network it is comes from the user.
/// </summary>
public static class HotspotJoin
{
    private static readonly TimeSpan TryEvery = TimeSpan.FromSeconds(3);

    /// <summary>The Wi-Fi networks Windows has saved, by profile name.</summary>
    public static IReadOnlyList<string> SavedNetworks() => ProfileNames(Netsh("wlan show profiles").Output);

    /// <summary>
    /// The profile names in <c>netsh wlan show profiles</c>: "    All User Profile     : Home" (or
    /// "Profil für alle Benutzer : Home"). The labels change with the language, the layout doesn't.
    /// </summary>
    public static IReadOnlyList<string> ProfileNames(string output) =>
        output.Replace("\r", "")
            .Split('\n')
            .Where(line => line.StartsWith("    ", StringComparison.Ordinal) && line.Contains(" : ", StringComparison.Ordinal))
            .Select(line => line[(line.LastIndexOf(" : ", StringComparison.Ordinal) + 3)..].Trim())
            .Where(name => name.Length > 0)
            .Distinct()
            .ToArray();

    /// <summary>
    /// Keeps asking Windows to join <paramref name="profile"/> until it is connected or
    /// <paramref name="within"/> has passed: the phone takes a moment to start the hotspot.
    /// </summary>
    public static async Task<bool> JoinAsync(string profile, TimeSpan within, CancellationToken cancellation = default)
    {
        var deadline = DateTime.UtcNow + within;
        while (DateTime.UtcNow < deadline)
        {
            if (Connected(profile))
            {
                return true;
            }

            Netsh($"wlan connect name=\"{profile.Replace("\"", "")}\"");
            await Task.Delay(TryEvery, cancellation);
        }

        return Connected(profile);
    }

    /// <summary>Whether the Wi-Fi adapter is connected through <paramref name="profile"/>.</summary>
    public static bool Connected(string profile) =>
        Netsh("wlan show interfaces").Output.Split('\n')
            .Any(line => line.TrimEnd().EndsWith(" : " + profile, StringComparison.Ordinal));

    private static (int Exit, string Output) Netsh(string arguments)
    {
        try
        {
            using var process = Process.Start(new ProcessStartInfo("netsh.exe", arguments)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                StandardOutputEncoding = System.Text.Encoding.UTF8
            })!;
            var output = process.StandardOutput.ReadToEnd();
            process.WaitForExit(5_000);
            return (process.ExitCode, output.Replace("\r", ""));
        }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            return (-1, "");
        }
    }
}
