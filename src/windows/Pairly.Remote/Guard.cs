using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;

namespace Pairly.Remote;

/// <summary>Who may talk to the service at all, and who has guessed too often.</summary>
internal sealed class Guard(TimeProvider time)
{
    public const int Tries = 5;
    public static readonly TimeSpan Pause = TimeSpan.FromMinutes(15);
    private readonly ConcurrentDictionary<IPAddress, (int Count, DateTimeOffset Last)> _failures = new();

    public bool IsBlocked(IPAddress address) =>
        _failures.TryGetValue(Plain(address), out var seen) && seen.Count >= Tries && time.GetUtcNow() - seen.Last < Pause;

    public void Failed(IPAddress address)
    {
        var now = time.GetUtcNow();
        foreach (var (key, seen) in _failures) if (now - seen.Last >= Pause) _failures.TryRemove(key, out _);
        _failures.AddOrUpdate(Plain(address), (1, now), (_, seen) => (seen.Count + 1, now));
    }

    public void Passed(IPAddress address) => _failures.TryRemove(Plain(address), out _);

    /// <summary>The home network, Tailscale (100.64.0.0/10, fd7a:…) or this PC. Never the internet.</summary>
    public static bool IsHome(IPAddress? address)
    {
        if (address is null) return false;
        address = Plain(address);
        if (IPAddress.IsLoopback(address)) return true;
        var b = address.GetAddressBytes();
        if (address.AddressFamily == AddressFamily.InterNetworkV6) return address.IsIPv6LinkLocal || (b[0] & 0xFE) == 0xFC;
        return b[0] == 10 || b[0] == 172 && b[1] is >= 16 and <= 31 || b[0] == 192 && b[1] == 168 || b[0] == 169 && b[1] == 254 || b[0] == 100 && (b[1] & 0xC0) == 64;
    }

    private static IPAddress Plain(IPAddress address) => address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;
}
