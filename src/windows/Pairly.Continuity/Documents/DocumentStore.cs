using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Pairly.Continuity.Documents;

public enum UpdateState
{
    /// <summary>The file has the new content.</summary>
    Saved,

    /// <summary>A program has the file open. The change is kept and goes in as soon as it lets go.</summary>
    Waiting,

    /// <summary>The file changed here too since that device got it. Nothing was touched.</summary>
    Conflict,

    /// <summary>The file is no longer where it was.</summary>
    Missing
}

/// <summary>What to do when both sides changed: stop and ask, replace this PC's version, or save beside it.</summary>
public enum UpdateMode { Ask, Replace, Copy }

public sealed record DocumentVersion(string File, DateTimeOffset At, string Hash, long Size);

public sealed record PendingUpdate(string File, string? Over, string Hash, string From, string DeviceKey, DateTimeOffset At);

/// <summary>One document that went to another device. Devices are known by their trust key, so pairing again starts over.</summary>
public sealed class DocumentRecord
{
    public required string Id { get; init; }
    public required string Path { get; set; }
    public HashSet<string> Devices { get; set; } = [];

    /// <summary>The device that brought this document. It may always change it.</summary>
    public string? CreatedBy { get; set; }

    public List<DocumentVersion> Versions { get; set; } = [];
    public PendingUpdate? Pending { get; set; }

    /// <summary>The last update that arrived: its content, and from which device.</summary>
    public string? LastHash { get; set; }
    public string? LastKey { get; set; }
    public string? LastFrom { get; set; }
    public DateTimeOffset UsedAt { get; set; }
    public DateTimeOffset? UpdatedAt { get; set; }

    public string Name => System.IO.Path.GetFileName(Path);
}

/// <summary>
/// The documents this PC handed to other devices, and the way their changes come back: the file is
/// replaced in one step, what was there before is kept for <see cref="Retention"/>, and nothing is
/// replaced when this PC's file changed in between.
/// </summary>
public sealed class DocumentStore : IDisposable
{
    public static readonly TimeSpan Retention = TimeSpan.FromDays(30);

    /// <summary>An app that saves every few seconds makes one version per sitting, not hundreds.</summary>
    public static readonly TimeSpan Sitting = TimeSpan.FromMinutes(10);

    public static readonly string[] Extensions =
    [
        ".pdf", ".doc", ".docx", ".rtf", ".odt", ".xls", ".xlsx", ".ods", ".csv", ".ppt", ".pptx", ".odp", ".txt", ".md",
        ".png", ".jpg", ".jpeg", ".webp", ".heic", ".tif", ".tiff"
    ];

    private sealed class State
    {
        public string Secret { get; set; } = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
        public List<DocumentRecord> Documents { get; set; } = [];
    }

    private readonly object _gate = new();
    private readonly string _folder;
    private readonly string _index;
    private readonly string _inbox;
    private readonly Func<DateTimeOffset> _now;
    private readonly State _state;
    private readonly Timer? _retry;

    public DocumentStore(string folder, string? inbox = null, Func<DateTimeOffset>? now = null, bool retry = true)
    {
        _folder = folder;
        _inbox = inbox ?? Server.FileShareReceiver.DefaultFolder();
        _now = now ?? (() => DateTimeOffset.Now);
        Directory.CreateDirectory(folder);
        _index = Path.Combine(folder, "documents.dat");
        _state = Load();
        Prune();
        if (retry) _retry = new Timer(_ => { ApplyPending(); FindEdits(); }, null, TimeSpan.FromSeconds(3), TimeSpan.FromSeconds(3));
    }

    private readonly Dictionary<string, (DateTime At, long Size)> _seen = [];
    private int _looking;

    /// <summary>A document's content is different and no device brought it: it was changed or restored here. Any thread.</summary>
    public event Action<DocumentRecord>? Edited;

    /// <summary>Looks whether a program here saved into a document that went to a device lately.</summary>
    public void FindEdits()
    {
        // A network drive that is gone can take longer than the timer.
        if (Interlocked.Exchange(ref _looking, 1) == 1) return;
        try
        {
            DocumentRecord[] lately;
            lock (_gate) lately = _state.Documents.Where(item => item.Devices.Count > 0 && item.Pending is null && _now() - item.UsedAt < TimeSpan.FromDays(1)).ToArray();
            foreach (var record in lately)
            {
                var file = Look(record);
                bool edited;
                lock (_gate)
                {
                    edited = _seen.TryGetValue(record.Id, out var seen) && seen != file && file.Size >= 0;
                    _seen[record.Id] = file;
                }

                if (!edited) continue;
                Changed?.Invoke();
                Edited?.Invoke(record);
            }
        }
        finally { Volatile.Write(ref _looking, 0); }
    }

    private static (DateTime At, long Size) Look(DocumentRecord record)
    {
        try { var file = new FileInfo(record.Path); return file.Exists ? (file.LastWriteTimeUtc, file.Length) : (default, -1); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { return (default, -1); }
    }

    /// <summary>What the document looked like before the last sitting of a device, as far as it is kept.</summary>
    public string? Before(DocumentRecord record)
    {
        lock (_gate)
        {
            if (record.Pending is not null) return File.Exists(record.Path) ? record.Path : null;
            return record.Versions.LastOrDefault() is { } last && File.Exists(Kept(last.File)) ? Kept(last.File) : null;
        }
    }

    /// <summary>A document changed, or what is known about it. Any thread.</summary>
    public event Action? Changed;

    /// <summary>A waiting change went in, or had to be saved beside the file (then with the copy's path).</summary>
    public event Action<DocumentRecord, string?>? Settled;

    public static bool IsDocument(string path) => Extensions.Contains(Path.GetExtension(path), StringComparer.OrdinalIgnoreCase);

    public IReadOnlyList<DocumentRecord> Documents
    {
        get { lock (_gate) return _state.Documents.OrderByDescending(item => item.UpdatedAt ?? item.UsedAt).ToArray(); }
    }

    public DocumentRecord? Find(string id)
    {
        lock (_gate) return _state.Documents.FirstOrDefault(item => item.Id == id);
    }

    /// <summary>Remembers that <paramref name="path"/> goes to a device.</summary>
    public DocumentRecord Share(string path, string deviceKey)
    {
        path = Path.GetFullPath(path);
        DocumentRecord record;
        lock (_gate)
        {
            record = _state.Documents.FirstOrDefault(item => string.Equals(item.Path, path, StringComparison.OrdinalIgnoreCase)) ?? Add(path);
            record.Devices.Add(deviceKey);
            record.UsedAt = _now();
            _seen[record.Id] = Look(record);
            Save();
        }

        Changed?.Invoke();
        return record;
    }

    /// <summary>A place for a document that a device brings. The file appears with its first content.</summary>
    public DocumentRecord Create(string name, string deviceKey)
    {
        name = Server.FileShareReceiver.SafeFileName(name);
        if (!IsDocument(name)) throw new InvalidOperationException("This kind of file is not a document.");
        lock (_gate)
        {
            var taken = _state.Documents.Select(item => item.Path).ToHashSet(StringComparer.OrdinalIgnoreCase);
            var record = Add(Free(Path.Combine(_inbox, name), taken));
            record.Devices.Add(deviceKey);
            record.CreatedBy = deviceKey;
            record.UsedAt = _now();
            Save();
            return record;
        }
    }

    /// <summary>What a device shows to read or change exactly this document. Nothing is stored: a new pairing makes it void.</summary>
    public string Token(string id, string deviceKey) =>
        Convert.ToHexString(HMACSHA256.HashData(Convert.FromHexString(_state.Secret), Encoding.UTF8.GetBytes($"{id}/{deviceKey}"))).ToLowerInvariant();

    public DocumentRecord? Authorize(string id, string deviceKey, string token)
    {
        if (!CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(Token(id, deviceKey)), Encoding.ASCII.GetBytes(token))) return null;
        return Find(id) is { } record && record.Devices.Contains(deviceKey) ? record : null;
    }

    /// <summary>The newest content: a change that still waits counts, so devices never go back to an older state.</summary>
    public string? Newest(DocumentRecord record)
    {
        lock (_gate)
        {
            if (record.Pending is { } pending && File.Exists(Kept(pending.File))) return Kept(pending.File);
            return File.Exists(record.Path) ? record.Path : null;
        }
    }

    public string NewIncoming() => Path.Combine(_folder, $"incoming-{Guid.NewGuid():N}");

    /// <summary>
    /// Takes <paramref name="incoming"/> (a file in this store, consumed) as the new content.
    /// <paramref name="basedOn"/> is the content the device started from, empty for a new document.
    /// </summary>
    public (UpdateState State, string? Hash) Update(string id, string incoming, string basedOn, string deviceKey, string from, UpdateMode mode = UpdateMode.Ask)
    {
        try
        {
            lock (_gate)
            {
                var record = Find(id) ?? throw new InvalidOperationException("Unknown document.");
                var hash = Hash(incoming);
                if (mode == UpdateMode.Copy)
                {
                    SaveBeside(record, incoming, from);
                    return (UpdateState.Saved, hash);
                }

                var onDisk = File.Exists(record.Path) ? Hash(record.Path) : null;
                var current = record.Pending?.Hash ?? onDisk;
                if (current == hash) return (record.Pending is null ? UpdateState.Saved : UpdateState.Waiting, hash);
                if (current is null && !(record.CreatedBy is not null && record.LastHash is null) && mode == UpdateMode.Ask) return (UpdateState.Missing, null);
                if ((current ?? "") != basedOn && mode == UpdateMode.Ask) return (UpdateState.Conflict, current);

                if (record.Pending is { } replaced) Delete(Kept(replaced.File));
                record.Pending = null;
                var state = UpdateState.Saved;
                if (!Replace(record, incoming, deviceKey))
                {
                    var kept = $"waiting-{Guid.NewGuid():N}";
                    File.Move(incoming, Kept(kept));
                    record.Pending = new PendingUpdate(kept, onDisk, hash, from, deviceKey, _now());
                    state = UpdateState.Waiting;
                }

                Note(record, hash, deviceKey, from);
                _seen[record.Id] = Look(record);
                Save();
                return (state, hash);
            }
        }
        finally
        {
            Delete(incoming);
            Changed?.Invoke();
        }
    }

    /// <summary>Puts waiting changes in once their file is free again.</summary>
    public void ApplyPending()
    {
        List<(DocumentRecord, string?)> settled = [];
        lock (_gate)
        {
            foreach (var record in _state.Documents.Where(item => item.Pending is not null).ToArray())
            {
                var pending = record.Pending!;
                try
                {
                    if (!File.Exists(Kept(pending.File))) { record.Pending = null; continue; }
                    string? copy = null;
                    if (!IsFree(record.Path)) continue;
                    // Saved here while the change was waiting: both stay.
                    if ((File.Exists(record.Path) ? Hash(record.Path) : null) != pending.Over) copy = SaveBeside(record, Kept(pending.File), pending.From);
                    else if (!Replace(record, Kept(pending.File), pending.DeviceKey)) continue;
                    record.Pending = null;
                    _seen[record.Id] = Look(record);
                    Delete(Kept(pending.File));
                    settled.Add((record, copy));
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
            }

            if (settled.Count == 0) return;
            Save();
        }

        Changed?.Invoke();
        foreach (var (record, copy) in settled) Settled?.Invoke(record, copy);
    }

    /// <summary>Brings an older version back. What is there now becomes a version itself.</summary>
    public bool Restore(string id, DocumentVersion version)
    {
        lock (_gate)
        {
            if (Find(id) is not { } record || !record.Versions.Contains(version) || !File.Exists(Kept(version.File))) return false;
            var copy = NewIncoming();
            File.Copy(Kept(version.File), copy);
            try
            {
                if (!Replace(record, copy, null)) return false;
                if (record.Pending is { } pending) { Delete(Kept(pending.File)); record.Pending = null; }
                _seen[record.Id] = Look(record);
                Save();
            }
            finally { Delete(copy); }
        }

        Changed?.Invoke();
        Edited?.Invoke(Find(id)!);
        return true;
    }

    public void Forget(string id)
    {
        lock (_gate)
        {
            if (Find(id) is not { } record) return;
            Drop(record);
            Save();
        }

        Changed?.Invoke();
    }

    public static string Hash(string path)
    {
        using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        return Convert.ToHexString(SHA256.HashData(file)).ToLowerInvariant();
    }

    public void Dispose() => _retry?.Dispose();

    private DocumentRecord Add(string path)
    {
        var record = new DocumentRecord { Id = Guid.NewGuid().ToString("N"), Path = path };
        _state.Documents.Add(record);
        return record;
    }

    private void Note(DocumentRecord record, string hash, string deviceKey, string from)
    {
        (record.LastHash, record.LastKey, record.LastFrom) = (hash, deviceKey, from);
        record.UpdatedAt = record.UsedAt = _now();
    }

    /// <summary>False when a program has the file open.</summary>
    private bool Replace(DocumentRecord record, string content, string? deviceKey)
    {
        if (!IsFree(record.Path)) return false;
        Directory.CreateDirectory(Path.GetDirectoryName(record.Path)!);
        var beside = Path.Combine(Path.GetDirectoryName(record.Path)!, $".{Guid.NewGuid():N}.pairly");
        try
        {
            // On the same drive first, so that the exchange itself is one step.
            File.Copy(content, beside);
            if (File.Exists(record.Path))
            {
                Keep(record, deviceKey);
                File.Replace(beside, record.Path, null, ignoreMetadataErrors: true);
            }
            else File.Move(beside, record.Path);
            return true;
        }
        finally { Delete(beside); }
    }

    private void Keep(DocumentRecord record, string? deviceKey)
    {
        var hash = Hash(record.Path);
        // Still the same sitting of the same device: the state before it is already kept.
        if (deviceKey is not null && record.LastKey == deviceKey && record.LastHash == hash
            && record.Versions.LastOrDefault() is { } last && _now() - last.At < Sitting) return;
        if (record.Versions.Any(version => version.Hash == hash && File.Exists(Kept(version.File)))) return;
        var name = $"version-{Guid.NewGuid():N}";
        File.Copy(record.Path, Kept(name));
        record.Versions.Add(new DocumentVersion(name, _now(), hash, new FileInfo(record.Path).Length));
    }

    private string SaveBeside(DocumentRecord record, string content, string from)
    {
        var folder = Path.GetDirectoryName(record.Path)!;
        if (!Directory.Exists(folder)) Directory.CreateDirectory(folder = _inbox);
        var name = Server.FileShareReceiver.SafeFileName($"{Path.GetFileNameWithoutExtension(record.Path)} ({from} {_now():yyyy-MM-dd HH.mm}){Path.GetExtension(record.Path)}");
        var target = Free(Path.Combine(folder, name), []);
        File.Copy(content, target);
        return target;
    }

    private static string Free(string path, HashSet<string> taken)
    {
        var (folder, stem, extension) = (Path.GetDirectoryName(path)!, Path.GetFileNameWithoutExtension(path), Path.GetExtension(path));
        for (var number = 2; File.Exists(path) || taken.Contains(path); number++) path = Path.Combine(folder, $"{stem} ({number}){extension}");
        return path;
    }

    private static bool IsFree(string path)
    {
        if (!File.Exists(path)) return true;
        try
        {
            using var file = new FileStream(path, FileMode.Open, FileAccess.ReadWrite, FileShare.None);
            return true;
        }
        catch (IOException) { return false; }
    }

    private string Kept(string name) => Path.Combine(_folder, name);

    private static void Delete(string path)
    {
        try { File.Delete(path); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { }
    }

    private void Drop(DocumentRecord record)
    {
        foreach (var version in record.Versions) Delete(Kept(version.File));
        if (record.Pending is { } pending) Delete(Kept(pending.File));
        _state.Documents.Remove(record);
    }

    /// <summary>Versions go after 30 days, and a document nobody used for that long with them.</summary>
    public void Prune()
    {
        lock (_gate)
        {
            var oldest = _now() - Retention;
            foreach (var record in _state.Documents.ToArray())
            {
                foreach (var version in record.Versions.Where(item => item.At < oldest).ToArray())
                {
                    Delete(Kept(version.File));
                    record.Versions.Remove(version);
                }

                if (record.UsedAt < oldest && record.Versions.Count == 0 && record.Pending is null) _state.Documents.Remove(record);
            }

            // Left over from a transfer that was cut off.
            foreach (var file in Directory.EnumerateFiles(_folder, "incoming-*")) Delete(file);
            Save();
        }
    }

    private State Load()
    {
        if (!File.Exists(_index)) return new State();
        try { return JsonSerializer.Deserialize<State>(SecretProtector.Unprotect(File.ReadAllText(_index)))!; }
        catch (Exception ex) when (ex is JsonException or CryptographicException or FormatException or ArgumentException)
        {
            // Unreadable, for example after the Windows account changed. Kept aside, with the versions it names.
            File.Move(_index, _index + ".unreadable", overwrite: true);
            return new State();
        }
    }

    private void Save()
    {
        File.WriteAllText(_index + ".tmp", SecretProtector.Protect(JsonSerializer.Serialize(_state)));
        File.Move(_index + ".tmp", _index, overwrite: true);
    }
}
