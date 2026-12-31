using System.Net;
using Microsoft.AspNetCore.Http;

namespace Pairly.Server;

/// <summary>
/// Keeps web pages away from the host. Pairly's own clients (the desktop app and the phone) are not
/// browsers: they send neither an Origin nor Sec-Fetch headers, and they address the host by its IP.
/// The browser extension has its own endpoint, which checks for an extension origin itself.
/// </summary>
public static class LocalRequestPolicy
{
    public static bool Allows(HttpRequest request) =>
        IsAllowed(
            request.Path,
            request.IsHttps,
            request.Host.Host,
            request.Headers.Origin.ToString(),
            request.Headers["Sec-Fetch-Site"].ToString());

    public static bool IsAllowed(string? path, bool isHttps, string host, string origin, string fetchSite)
    {
        // A page can point its own domain at 127.0.0.1 (DNS rebinding). The browser then treats the
        // request as same-origin, and only the domain in the Host header gives it away. Over HTTPS the
        // certificate already stops that, and a phone may reach this PC by name (a VPN, for example).
        if (!isHttps
            && !string.Equals(host, "localhost", StringComparison.OrdinalIgnoreCase)
            && !IPAddress.TryParse(host.Trim('[', ']'), out _))
        {
            return false;
        }

        if (string.Equals(path?.TrimEnd('/'), "/continuity/browser", StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        // "none" is an address typed by the user, which no page can cause.
        return origin.Length == 0
            && (fetchSite.Length == 0 || string.Equals(fetchSite, "none", StringComparison.OrdinalIgnoreCase));
    }
}
