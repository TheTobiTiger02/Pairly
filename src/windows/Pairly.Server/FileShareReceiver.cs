using System.Collections.Concurrent;
using System.Security.Cryptography;
using Pairly.Protocol;

namespace Pairly.Server;

public sealed record FileShareOutcome(bool Accepted, string? Reason, FileShareReceivedPayload? Saved = null);

public enum FileShareState { Receiving, Saved, Failed, Cancelled }

/// <summary>Where a file from the phone stands. <see cref="SavedPath"/> is set once it is saved.</summary>
public sealed record FileShareProgress(
    string DeviceId,
    string TransferId,
    string FileName,
    long ByteCount,
    long Received,
    FileShareState State,
    string? Reason = null,
    string? SavedPath = null);

/// <summary>
/// Receives files the phone shares with the PC (Android share sheet or Home → Send file) and saves
/// them to Downloads\Pairly. Chunks are written straight to a hidden partial file, so large files
/// are never held in memory; the SHA-256 is checked before the file gets its real name.
/// </summary>
public sealed class FileShareReceiver
{
    public const long MaxFileBytes = 1L * 1024 * 1024 * 1024;
    public const int MaxChunkBytes = 512 * 1024;
    public const int MaxConcurrentTransfers = 4;
    public static readonly TimeSpan IdleTimeout = TimeSpan.FromMinutes(2);

    private readonly ConcurrentDictionary<string, Transfer> _transfers = new(StringComparer.Ordinal);
    private readonly string _folder;

    /// <summary>
    /// Raised on the receiving thread when a transfer starts, moves on (at most every 100 ms) and ends.
    /// </summary>
    public event Action<FileShareProgress>? Changed;

    public FileShareReceiver() : this(DefaultFolder()) { }

    public FileShareReceiver(string folder) => _folder = folder;

    public string Folder => _folder;

    public static string DefaultFolder() =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "Pairly");

    public FileShareOutcome Begin(string sessionId, FileShareStartPayload start)
    {
        PruneIdle();
        if (string.IsNullOrWhiteSpace(start.TransferId) || start.TransferId.Length > 100)
            return Reject("A transfer id is required.");
        if (start.ByteCount < 0 || start.ByteCount > MaxFileBytes)
            return Reject($"Files can be at most {MaxFileBytes / (1024 * 1024)} MB.");
        if (_transfers.Count(t => t.Value.SessionId == sessionId) >= MaxConcurrentTransfers)
            return Reject("Too many files at once.");

        Directory.CreateDirectory(_folder);
        var name = SafeFileName(start.FileName);
        var partial = Path.Combine(_folder, $".{start.TransferId}.partial");
        var transfer = new Transfer(sessionId, start with { FileName = name }, partial);
        if (!_transfers.TryAdd(start.TransferId, transfer))
        {
            transfer.Dispose();
            return Reject("This transfer is already running.");
        }

        Raise(transfer, FileShareState.Receiving);
        return new FileShareOutcome(true, null);
    }

    public FileShareOutcome Append(string sessionId, FileShareChunkPayload chunk)
    {
        if (!TryGetOwned(sessionId, chunk.TransferId, out var transfer)) return Reject("Unknown transfer.");
        byte[] bytes;
        try { bytes = Convert.FromBase64String(chunk.Base64); }
        catch (FormatException) { return Fail(transfer, "A chunk was damaged."); }

        lock (transfer)
        {
            if (transfer.Cancelled) return Fail(transfer, CancelledOnPc, FileShareState.Cancelled);
            if (chunk.ChunkIndex != transfer.NextChunk) return Fail(transfer, "Chunks arrived out of order.");
            if (bytes.Length == 0 || bytes.Length > MaxChunkBytes) return Fail(transfer, "A chunk had an invalid size.");
            if (transfer.Written + bytes.Length > transfer.Start.ByteCount) return Fail(transfer, "The file is larger than announced.");
            transfer.Stream.Write(bytes);
            transfer.Hash.AppendData(bytes);
            transfer.Written += bytes.Length;
            transfer.NextChunk++;
            transfer.LastActivity = DateTimeOffset.UtcNow;
            if (transfer.LastActivity - transfer.LastRaised >= TimeSpan.FromMilliseconds(100))
            {
                transfer.LastRaised = transfer.LastActivity;
                Raise(transfer, FileShareState.Receiving);
            }
        }

        return new FileShareOutcome(true, null);
    }

    public FileShareOutcome Complete(string sessionId, string deviceId, FileShareCompletePayload complete)
    {
        if (!TryGetOwned(sessionId, complete.TransferId, out var transfer)) return Reject("Unknown transfer.");
        lock (transfer)
        {
            if (transfer.Cancelled) return Fail(transfer, CancelledOnPc, FileShareState.Cancelled);
            if (transfer.Written != transfer.Start.ByteCount) return Fail(transfer, "The file arrived incomplete.");
            var hash = Convert.ToHexString(transfer.Hash.GetHashAndReset());
            if (!string.Equals(hash, complete.ContentHash, StringComparison.OrdinalIgnoreCase))
                return Fail(transfer, "The file was damaged on the way.");

            transfer.Dispose();
            _transfers.TryRemove(complete.TransferId, out _);
            var target = UniquePath(_folder, transfer.Start.FileName);
            File.Move(transfer.PartialPath, target);
            Raise(transfer, FileShareState.Saved, savedPath: target);
            return new FileShareOutcome(true, null,
                new FileShareReceivedPayload(deviceId, Path.GetFileName(target), target, transfer.Written));
        }
    }

    /// <summary>
    /// Stops a transfer from this PC. The phone learns about it with its next chunk, which fails, so
    /// every version of the phone app understands it.
    /// </summary>
    public void Cancel(string transferId)
    {
        if (!_transfers.TryGetValue(transferId, out var transfer)) return;
        lock (transfer) transfer.Cancelled = true;
        Raise(transfer, FileShareState.Cancelled);
    }

    /// <summary>The phone stopped sending this file.</summary>
    public void CancelFromPhone(string sessionId, string transferId)
    {
        if (TryGetOwned(sessionId, transferId, out var transfer))
            Fail(transfer, "Cancelled on the phone.", FileShareState.Cancelled);
    }

    /// <summary>Drops everything a disconnected phone left half-sent.</summary>
    public void CancelSession(string sessionId)
    {
        foreach (var (_, transfer) in _transfers)
        {
            if (transfer.SessionId == sessionId) Fail(transfer, "The phone disconnected.");
        }
    }

    public int ActiveTransfers => _transfers.Count;

    private bool TryGetOwned(string sessionId, string transferId, out Transfer transfer) =>
        _transfers.TryGetValue(transferId, out transfer!) && transfer.SessionId == sessionId;

    private const string CancelledOnPc = "Cancelled on the PC.";

    private FileShareOutcome Fail(Transfer transfer, string reason, FileShareState state = FileShareState.Failed)
    {
        lock (transfer)
        {
            if (_transfers.TryRemove(transfer.Start.TransferId, out _))
            {
                Discard(transfer);
                // A cancel from this PC was already reported when the user asked for it.
                if (!transfer.Cancelled) Raise(transfer, state, reason);
            }
        }

        return Reject(reason);
    }

    private void Raise(Transfer transfer, FileShareState state, string? reason = null, string? savedPath = null) =>
        Changed?.Invoke(new FileShareProgress(
            transfer.SessionId,
            transfer.Start.TransferId,
            savedPath is null ? transfer.Start.FileName : Path.GetFileName(savedPath),
            transfer.Start.ByteCount,
            transfer.Written,
            state,
            reason,
            savedPath));

    private void PruneIdle()
    {
        var cutoff = DateTimeOffset.UtcNow - IdleTimeout;
        foreach (var (_, transfer) in _transfers)
        {
            if (transfer.LastActivity < cutoff) Fail(transfer, "The phone stopped sending.");
        }
    }

    private static void Discard(Transfer transfer)
    {
        transfer.Dispose();
        try { File.Delete(transfer.PartialPath); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }

    private static FileShareOutcome Reject(string reason) => new(false, reason);

    /// <summary>Keeps only a plain file name: no folders, no reserved characters, no reserved device names.</summary>
    public static string SafeFileName(string? name)
    {
        // Last path segment only, then every character Windows forbids (':' would otherwise read as a drive or a stream).
        var candidate = (name ?? string.Empty).Replace('\\', '/').Split('/').Last();
        foreach (var invalid in Path.GetInvalidFileNameChars().Concat(new[] { '<', '>', ':', '"', '|', '?', '*' }))
        {
            candidate = candidate.Replace(invalid, '_');
        }
        candidate = candidate.Trim().Trim('.');

        var stem = Path.GetFileNameWithoutExtension(candidate).ToUpperInvariant();
        string[] reserved = ["CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3"];
        if (string.IsNullOrWhiteSpace(candidate) || reserved.Contains(stem)) candidate = "shared-file" + Path.GetExtension(candidate);
        return candidate.Length > 150 ? candidate[..120] + Path.GetExtension(candidate) : candidate;
    }

    /// <summary>photo.jpg, photo (2).jpg, photo (3).jpg …</summary>
    public static string UniquePath(string folder, string fileName)
    {
        var path = Path.Combine(folder, fileName);
        var stem = Path.GetFileNameWithoutExtension(fileName);
        var extension = Path.GetExtension(fileName);
        for (var n = 2; File.Exists(path); n++) path = Path.Combine(folder, $"{stem} ({n}){extension}");
        return path;
    }

    private sealed class Transfer(string sessionId, FileShareStartPayload start, string partialPath) : IDisposable
    {
        public string SessionId { get; } = sessionId;
        public FileShareStartPayload Start { get; } = start;
        public string PartialPath { get; } = partialPath;
        public FileStream Stream { get; } = new(partialPath, FileMode.Create, FileAccess.Write, FileShare.None, 256 * 1024);
        public IncrementalHash Hash { get; } = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        public long Written { get; set; }
        public int NextChunk { get; set; }
        public DateTimeOffset LastActivity { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset LastRaised { get; set; }
        public bool Cancelled { get; set; }
        private bool _disposed;

        public void Dispose()
        {
            if (_disposed) return;
            _disposed = true;
            Stream.Dispose();
            Hash.Dispose();
        }
    }
}
