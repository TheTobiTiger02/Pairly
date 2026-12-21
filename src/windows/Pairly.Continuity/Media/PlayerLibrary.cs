using System.Collections.Concurrent;
using System.IO.Pipes;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Pairly.Continuity.Media;

/// <summary>One local player per signed-in Windows session. Only file tickets cross the network.</summary>
internal sealed class PlayerLibrary
{
    private sealed record Lease(string Device, string Path, DateTime Until);
    private readonly ConcurrentDictionary<string, Lease> _leases = new();
    private readonly string _pipe = "Pairly.Player.v1." + System.Diagnostics.Process.GetCurrentProcess().SessionId;

    public void Revoke(string device)
    {
        foreach (var (key, lease) in _leases)
            if (lease.Device == device) _leases.TryRemove(key, out _);
    }

    public string? Resolve(string token, Func<string, bool> allowed) =>
        _leases.TryGetValue(token, out var lease) && lease.Until > DateTime.UtcNow &&
        allowed(lease.Device) && File.Exists(lease.Path) ? lease.Path : null;

    public async Task<JsonObject> QueryAsync(string device, JsonElement payload, Func<string, bool> allowed)
    {
        try
        {
            var operation = payload.TryGetProperty("action", out var action) ? action.GetString() : null;
            if (operation is not
                ("catalog" or "open" or "take" or "marks" or "mark" or "edit" or "preview" or "progress" or "return" or "chat" or "user" or "art" or "export" or "sync" or "audio" or "import" or "locate"))
                return new() { ["error"] = "Unsupported player request." };
            if (!allowed(operation)) return new() { ["error"] = "Playback transfer is not allowed." };
            var bytes = Encoding.UTF8.GetBytes(payload.GetRawText());
            if (bytes.Length > 16384) return new() { ["error"] = "Player request too large." };
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(16));
            var token = timeout.Token;
            using var pipe = new NamedPipeClientStream(".", _pipe, PipeDirection.InOut,
                PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly, System.Security.Principal.TokenImpersonationLevel.Identification);
            await pipe.ConnectAsync(500, token);
            if (!allowed(operation)) return new() { ["error"] = "Access ended." };
            await pipe.WriteAsync(BitConverter.GetBytes(bytes.Length), token);
            await pipe.WriteAsync(bytes, token);
            var header = new byte[4];
            await pipe.ReadExactlyAsync(header, token);
            var length = BitConverter.ToInt32(header);
            if (length is < 2 or > 2_000_000) throw new InvalidDataException();
            var response = new byte[length];
            await pipe.ReadExactlyAsync(response, token);
            var data = JsonNode.Parse(response)!.AsObject();
            if (data.Remove("localVideo", out var local))
            {
                var path = local!.GetValue<string>();
                if (operation != "open" || !allowed(operation) || !Path.IsPathFullyQualified(path) ||
                    path.StartsWith(@"\\") || !path.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase) || !File.Exists(path))
                    return new() { ["error"] = "Recording unavailable." };
                Revoke(device);
                var ticket = "player-" + Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
                _leases[ticket] = new(device, path, DateTime.UtcNow.AddHours(8));
                data["ticket"] = ticket;
            }
            return data;
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or OperationCanceledException or
            InvalidOperationException or UnauthorizedAccessException or JsonException or InvalidDataException)
        {
            return new() { ["error"] = "Open a compatible player on the PC and try again." };
        }
    }
}
