using System.Security.Cryptography;
using System.Text;

namespace Pairly.Remote;

/// <summary>
/// One phone at a time, started by an administrator at the PC: the password waits in memory for the phone that scanned the
/// code, for five minutes and one use.
/// </summary>
internal sealed class Enrollment(Vault vault, TimeProvider time)
{
    public static readonly TimeSpan Lasts = TimeSpan.FromMinutes(5);
    private sealed record Open(string Secret, string Sid, string User, byte[] Password, DateTimeOffset Until, TaskCompletionSource<string?> Done) { public int Wrong; }
    private readonly object _gate = new();
    private Open? _open;

    /// <summary>Takes over <paramref name="password"/> and wipes it when done. The task gives the phone's name, or null when nothing came.</summary>
    public (string Secret, Task<string?> Done) Start(string sid, string user, byte[] password)
    {
        lock (_gate)
        {
            Close(null);
            _open = new(Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant(), sid, user, password, time.GetUtcNow() + Lasts,
                new(TaskCreationOptions.RunContinuationsAsynchronously));
            return (_open.Secret, _open.Done.Task);
        }
    }

    public void Cancel() { lock (_gate) Close(null); }

    public (Phone Phone, string Token)? Finish(string secret, string name, byte[] publicKey, string? replaces)
    {
        lock (_gate)
        {
            if (_open is not { } open) return null;
            if (time.GetUtcNow() >= open.Until) { Close(null); return null; }
            if (!CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(secret), Encoding.UTF8.GetBytes(open.Secret)))
            {
                if (++open.Wrong >= Guard.Tries) Close(null);
                return null;
            }

            if (!Vault.IsUsableKey(publicKey)) return null;
            var added = vault.Add(name, publicKey, open.Sid, open.User, open.Password, replaces);
            Close(added.Phone.Name);
            return added;
        }
    }

    private void Close(string? result)
    {
        if (_open is not { } open) return;
        _open = null;
        CryptographicOperations.ZeroMemory(open.Password);
        open.Done.TrySetResult(result);
    }
}
