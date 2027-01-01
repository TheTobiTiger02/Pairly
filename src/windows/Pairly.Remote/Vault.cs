using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Pairly.Remote;

/// <summary>A phone that may unlock this PC. Nothing in here opens the password without that phone's key.</summary>
internal sealed record Phone(
    string Id, string Name, string TokenHash, string PublicKey,
    string Sid, string User, string WrappedKey, string Nonce, string Sealed, DateTimeOffset Added);

/// <summary>
/// Keeps each phone's copy of the Windows password, encrypted with a random key. That key is encrypted in turn with an RSA
/// key only the phone has, which its keystore uses after a fingerprint. The phone sends the random key with each unlock, and
/// it is replaced right away, so one that was overheard opens nothing.
/// </summary>
internal sealed class Vault
{
    // Android's keystore pairs OAEP with SHA-1 for the mask on every version; OAEP doesn't depend on its collision resistance.
    private static readonly RSAEncryptionPadding Padding = RSAEncryptionPadding.OaepSHA1;
    private readonly string _path;
    private readonly object _gate = new();
    private List<Phone> _phones;

    public Vault(string path)
    {
        _path = path;
        _phones = File.Exists(path) ? JsonSerializer.Deserialize<List<Phone>>(File.ReadAllText(path)) ?? [] : [];
    }

    public IReadOnlyList<Phone> Phones { get { lock (_gate) return [.. _phones]; } }

    public static bool IsUsableKey(byte[] publicKey)
    {
        try
        {
            using var rsa = RSA.Create();
            rsa.ImportSubjectPublicKeyInfo(publicKey, out var read);
            return read == publicKey.Length && rsa.KeySize is >= 2048 and <= 4096;
        }
        catch (CryptographicException) { return false; }
    }

    /// <summary>Returns the phone and the token it shows from now on. <paramref name="replaces"/> is its earlier entry.</summary>
    public (Phone Phone, string Token) Add(string name, byte[] publicKey, string sid, string user, ReadOnlySpan<byte> password, string? replaces)
    {
        var token = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
        var phone = Seal(new Phone(Guid.NewGuid().ToString("N"), name, Hash(token), Convert.ToBase64String(publicKey), sid, user, "", "", "", DateTimeOffset.UtcNow), password);
        Change(list => { list.RemoveAll(item => item.Id == replaces); list.Add(phone); });
        return (phone, token);
    }

    public bool Remove(string id)
    {
        var removed = false;
        Change(list => removed = list.RemoveAll(item => item.Id == id) > 0);
        return removed;
    }

    public Phone? Find(string id, string token)
    {
        var phone = Phones.FirstOrDefault(item => item.Id == id);
        // Compared either way, so the time taken doesn't tell whether the phone exists.
        var same = CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(Hash(token)), Encoding.ASCII.GetBytes(phone?.TokenHash ?? Hash("")));
        return same ? phone : null;
    }

    /// <summary>The password as UTF-16, or null when the key is wrong. A key that fits is replaced before this returns.</summary>
    public byte[]? Open(string id, byte[] key)
    {
        lock (_gate)
        {
            var phone = _phones.FirstOrDefault(item => item.Id == id);
            if (phone is null || key.Length != 32) return null;
            var all = Convert.FromBase64String(phone.Sealed);
            var password = new byte[all.Length - 16];
            try
            {
                using var aes = new AesGcm(key, 16);
                aes.Decrypt(Convert.FromBase64String(phone.Nonce), all.AsSpan(0, password.Length), all.AsSpan(password.Length), password, Bound(phone));
            }
            catch (AuthenticationTagMismatchException)
            {
                CryptographicOperations.ZeroMemory(password);
                return null;
            }

            var next = Seal(phone, password);
            Change(list => list[list.FindIndex(item => item.Id == id)] = next);
            return password;
        }
    }

    private static Phone Seal(Phone phone, ReadOnlySpan<byte> password)
    {
        var key = RandomNumberGenerator.GetBytes(32);
        try
        {
            var nonce = RandomNumberGenerator.GetBytes(12);
            var all = new byte[password.Length + 16];
            using (var aes = new AesGcm(key, 16))
                aes.Encrypt(nonce, password, all.AsSpan(0, password.Length), all.AsSpan(password.Length), Bound(phone));
            using var rsa = RSA.Create();
            rsa.ImportSubjectPublicKeyInfo(Convert.FromBase64String(phone.PublicKey), out _);
            return phone with { WrappedKey = Convert.ToBase64String(rsa.Encrypt(key, Padding)), Nonce = Convert.ToBase64String(nonce), Sealed = Convert.ToBase64String(all) };
        }
        finally { CryptographicOperations.ZeroMemory(key); }
    }

    /// <summary>Ties the password to one phone and one account, so entries can't be mixed.</summary>
    private static byte[] Bound(Phone phone) => Encoding.UTF8.GetBytes($"{phone.Id}\n{phone.Sid}\n{phone.User}");

    private static string Hash(string token) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token)));

    private void Change(Action<List<Phone>> change)
    {
        lock (_gate)
        {
            var next = new List<Phone>(_phones);
            change(next);
            var temporary = _path + ".tmp";
            using (var file = new FileStream(temporary, FileMode.Create, FileAccess.Write, FileShare.None))
            {
                JsonSerializer.Serialize(file, next);
                file.Flush(flushToDisk: true);
            }

            File.Move(temporary, _path, overwrite: true);
            _phones = next;
        }
    }
}
