using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Pairly.Continuity.Handoff;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Documents;

/// <summary>
/// Documents between this PC and its devices: hands them out, takes changes back over the pinned
/// connection, and answers the phone's requests. What happens to the files is <see cref="DocumentStore"/>'s.
/// </summary>
public sealed class DocumentService : IDisposable
{
    public const long MaxBytes = 1L * 1024 * 1024 * 1024;
    private readonly ContinuityHost _host;
    private readonly ConcurrentDictionary<(string Device, string Key), string> _offered = new();

    public DocumentService(ContinuityHost host)
    {
        _host = host;
        Store = new DocumentStore(Path.Combine(host.StorageDirectory, "documents"));
        Store.Settled += (record, copy) =>
        {
            foreach (var device in host.Devices.GetDevices().Where(item => host.TrustOf(item.DeviceId) is { } key && record.Devices.Contains(key)))
                if (host.SupportsDocuments(device.DeviceId)) _ = host.SendAsync(device.DeviceId, "document.settled", new { id = record.Id });
            Announce(record, copy is null ? DocumentEvent.Saved : DocumentEvent.SavedBeside);
        };
        Store.Edited += record => _ = TellAsync(record, null);
        host.MessageReceived += ReceiveAsync;
    }

    /// <summary>Who has the document open fetches the newest content, unless it brought it itself.</summary>
    private async Task TellAsync(DocumentRecord record, string? except)
    {
        foreach (var device in _host.Devices.GetDevices().Where(item => item.DeviceId != except && _host.TrustOf(item.DeviceId) is { } key && record.Devices.Contains(key)))
            if (_host.SupportsDocuments(device.DeviceId) && _host.Sharing(device.DeviceId)) await _host.SendAsync(device.DeviceId, "document.changed", new { id = record.Id });
    }

    public DocumentStore Store { get; }

    /// <summary>Sends a document to a device: (device, document). Set by the runtime.</summary>
    public Func<string, string, Task>? Send { get; set; }

    /// <summary>The file the window of one of this PC's activities shows. Set by the runtime.</summary>
    public Func<string, string?>? FileOf { get; set; }

    /// <summary>Whether this PC shows documents while a device writes on them. Set by the app; without it there is no window.</summary>
    public Func<bool>? Window { get; set; }

    public static bool CanShowLive(DocumentRecord record) => Path.GetExtension(record.Path).Equals(".pdf", StringComparison.OrdinalIgnoreCase);

    private bool ShowsLive(DocumentRecord record) => CanShowLive(record) && Window?.Invoke() == true;

    /// <summary>Something the person at this PC should know. Any thread.</summary>
    public event Action<DocumentRecord, DocumentEvent>? Happened;

    private void Announce(DocumentRecord record, DocumentEvent what) => Happened?.Invoke(record, what);

    /// <summary>A document the way a device gets it, with the key to read it and, when allowed, to change it.</summary>
    public ActivityDocument? Offer(string path, string deviceId)
    {
        if (!_host.SupportsDocuments(deviceId) || _host.TrustOf(deviceId) is not { } key || !DocumentStore.IsDocument(path) || !File.Exists(path)) return null;
        return Describe(Store.Share(path, key), deviceId, key);
    }

    private ActivityDocument Describe(DocumentRecord record, string deviceId, string key)
    {
        var newest = Store.Newest(record);
        return new ActivityDocument(record.Name, newest is null ? 0 : new FileInfo(newest).Length, record.Id, Store.Token(record.Id, key), MayEdit(record, deviceId, key));
    }

    private bool MayEdit(DocumentRecord record, string deviceId, string key) => record.CreatedBy == key || _host.Allows(deviceId, Access.Documents);

    /// <summary>The document a window shows, saved first when its program can be asked to.</summary>
    public static string? Prepare(WindowInfo window)
    {
        if (OfficeDocuments.Handles(window.ProcessName)) OfficeDocuments.Save(window);
        return DocumentFinder.Find(window);
    }

    private async Task ReceiveAsync(string deviceId, Envelope message)
    {
        switch (message.Type)
        {
            // Whoever may use the whole desktop can open any of these anyway.
            case "document.recent" when _host.Allows(deviceId, Access.Remote | Access.Desktop):
            {
                foreach (var old in _offered.Keys.Where(key => key.Device == deviceId)) _offered.TryRemove(old, out _);
                var items = DocumentFinder.Recent().Take(20).Select(item =>
                {
                    var key = Guid.NewGuid().ToString("N");
                    _offered[(deviceId, key)] = item.Path;
                    return new { key, name = Path.GetFileName(item.Path), folder = Path.GetFileName(Path.GetDirectoryName(item.Path)), opened = item.OpenedUtc };
                }).ToArray();
                await _host.SendAsync(deviceId, "document.recents", new { requestId = message.ReadRequired<DocumentRequest>().RequestId, documents = items });
                break;
            }

            case "document.get":
            {
                var request = message.ReadRequired<DocumentRequest>();
                var path = request.Key is { } key && _offered.TryGetValue((deviceId, key), out var offered) ? offered : request.Id is { } activity ? FileOf?.Invoke(activity) : null;
                if (path is not null && Target(deviceId, request.Target) is { } target && Send is { } send)
                    await send(target, path);
                break;
            }

            case "document.create":
            {
                var request = message.ReadRequired<DocumentRequest>();
                if (_host.TrustOf(deviceId) is not { } key || request.Name is not { } name) break;
                ActivityDocument? document = null;
                try { document = Describe(Store.Create(name, key), deviceId, key); }
                catch (InvalidOperationException) { }
                await _host.SendAsync(deviceId, "document.ticket", new { requestId = request.RequestId, document });
                break;
            }

            case "document.show":
            case "document.open":
            {
                var request = message.ReadRequired<DocumentRequest>();
                if (_host.TrustOf(deviceId) is not { } key || Store.Find(request.Id ?? "") is not { } record || !record.Devices.Contains(key) || !File.Exists(record.Path)) break;
                if (message.Type == "document.show" && ShowsLive(record)) Announce(record, DocumentEvent.Show);
                else if (request.Target is null || request.Target == _host.Identity.HostId) _ = Task.Run(() => ShowAsync(record));
                else if (Target(deviceId, request.Target) is { } target && Send is { } send)
                    await send(target, record.Path);
                break;
            }

            case "document.versions":
            {
                var request = message.ReadRequired<DocumentRequest>();
                if (Editable(deviceId, request.Id) is { } record)
                    await _host.SendAsync(deviceId, "document.version.list", new
                    {
                        requestId = request.RequestId,
                        versions = record.Versions.OrderByDescending(item => item.At).Select(item => new { key = item.File, at = item.At, size = item.Size })
                    });
                break;
            }

            case "document.restore":
            {
                var request = message.ReadRequired<DocumentRequest>();
                if (Editable(deviceId, request.Id) is not { } record) break;
                var done = record.Versions.FirstOrDefault(item => item.File == request.Key) is { } version && Store.Restore(record.Id, version);
                await _host.SendAsync(deviceId, "document.ticket", new { requestId = request.RequestId, document = done ? new ActivityDocument(record.Name) : null });
                break;
            }
        }
    }

    private DocumentRecord? Editable(string deviceId, string? id) => _host.TrustOf(deviceId) is { } key && Store.Find(id ?? "") is { } record
        && record.Devices.Contains(key) && MayEdit(record, deviceId, key) ? record : null;

    private readonly ConcurrentDictionary<string, byte> _showing = new();

    /// <summary>
    /// Opens the file here with the newest changes. A program that holds the old state is asked to
    /// close it first. PDF programs have several files in the tabs of one window, so there the
    /// person closes the tab, and this waits for it.
    /// </summary>
    public async Task ShowAsync(DocumentRecord record)
    {
        if (record.Pending is not null)
        {
            if (CanShowLive(record) && FileUsers.BringForward(record.Path))
            {
                Announce(record, DocumentEvent.CloseFirst);
                if (!_showing.TryAdd(record.Id, 0)) return;
                try
                {
                    for (var until = DateTime.UtcNow.AddMinutes(10); record.Pending is not null && DateTime.UtcNow < until; await Task.Delay(400)) Store.ApplyPending();
                }
                finally { _showing.TryRemove(record.Id, out _); }

                if (record.Pending is not null) { Announce(record, DocumentEvent.GaveUp); return; }
            }
            else
            {
                await FileUsers.CloseAsync(record.Path, TimeSpan.FromSeconds(60));
                Store.ApplyPending();
            }
        }

        try { Process.Start(new ProcessStartInfo(record.Path) { UseShellExecute = true }); }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or IOException)
        {
            _host.Diagnostics.Record(DiagnosticsCategory.Handoff, "document.open", ex.Message, null, DiagnosticsSeverity.Warning);
        }
    }

    private string? Target(string asking, string? wanted) => wanted is null || wanted == asking ? asking : _host.Sharing(wanted) && _host.SupportsDocuments(wanted) ? wanted : null;

    /// <summary>GET reads the newest content, PUT brings a change. Only for the device the key was made for.</summary>
    public async Task HandleAsync(HttpContext context, string id)
    {
        var request = context.Request;
        var deviceId = request.Headers["X-Pairly-Device"].ToString();
        var token = request.Headers.Authorization.ToString();
        if (!_host.IsConnected(deviceId) || !_host.Sharing(deviceId) || _host.TrustOf(deviceId) is not { } key)
        {
            // Not now; a 404 would say that the document is gone.
            context.Response.StatusCode = (int)HttpStatusCode.ServiceUnavailable;
            return;
        }

        if (!token.StartsWith("Bearer ", StringComparison.Ordinal) || Store.Authorize(id, key, token["Bearer ".Length..]) is not { } record)
        {
            context.Response.StatusCode = (int)HttpStatusCode.NotFound;
            return;
        }

        if (HttpMethods.IsGet(request.Method)) await ReadAsync(context, record, deviceId, key);
        else if (HttpMethods.IsPut(request.Method)) await WriteAsync(context, record, deviceId, key);
        else context.Response.StatusCode = (int)HttpStatusCode.MethodNotAllowed;
    }

    private async Task ReadAsync(HttpContext context, DocumentRecord record, string deviceId, string key)
    {
        context.Response.Headers["X-Pairly-Editable"] = MayEdit(record, deviceId, key) ? "1" : "0";
        context.Response.Headers["X-Pairly-Waiting"] = record.Pending is null ? "0" : "1";
        if (Store.Newest(record) is not { } path)
        {
            context.Response.StatusCode = (int)HttpStatusCode.Gone;
            return;
        }

        try
        {
            await using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete, 128 * 1024, FileOptions.Asynchronous);
            var hash = Convert.ToHexString(await SHA256.HashDataAsync(file, context.RequestAborted)).ToLowerInvariant();
            context.Response.Headers["X-Pairly-Hash"] = hash;
            if (context.Request.Headers["X-Pairly-Have"] == hash)
            {
                context.Response.StatusCode = (int)HttpStatusCode.NotModified;
                return;
            }

            file.Position = 0;
            context.Response.ContentLength = file.Length;
            await file.CopyToAsync(context.Response.Body, context.RequestAborted);
        }
        catch (IOException) when (!context.Response.HasStarted) { context.Response.StatusCode = (int)HttpStatusCode.Locked; }
    }

    private async Task WriteAsync(HttpContext context, DocumentRecord record, string deviceId, string key)
    {
        if (!MayEdit(record, deviceId, key))
        {
            context.Response.StatusCode = (int)HttpStatusCode.Forbidden;
            return;
        }

        if (context.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } limit) limit.MaxRequestBodySize = MaxBytes;
        var headers = context.Request.Headers;
        var mode = headers["X-Pairly-Mode"].ToString() switch { "replace" => UpdateMode.Replace, "copy" => UpdateMode.Copy, _ => UpdateMode.Ask };
        var incoming = Store.NewIncoming();
        try
        {
            await using (var file = new FileStream(incoming, FileMode.CreateNew, FileAccess.Write, FileShare.None, 128 * 1024, FileOptions.Asynchronous))
                await context.Request.Body.CopyToAsync(file, context.RequestAborted);
            if (DocumentStore.Hash(incoming) != headers["X-Pairly-Hash"].ToString())
            {
                context.Response.StatusCode = (int)HttpStatusCode.UnprocessableEntity;
                return;
            }

            // Turned off while the file was on its way.
            if (!_host.IsConnected(deviceId) || !MayEdit(record, deviceId, key)) { context.Response.StatusCode = (int)HttpStatusCode.Forbidden; return; }
            var from = _host.DeviceNames.Get(deviceId) ?? _host.Devices.GetDevice(deviceId)?.DisplayName ?? "Android";
            var (state, hash) = Store.Update(record.Id, incoming, headers["X-Pairly-Base"].ToString(), key, from, mode);
            _host.Diagnostics.Record(DiagnosticsCategory.Handoff, "document." + state.ToString().ToLowerInvariant(), record.Name, deviceId);
            if (state is UpdateState.Saved or UpdateState.Waiting && mode != UpdateMode.Copy)
            {
                if (ShowsLive(record)) Announce(record, DocumentEvent.Written);
                else if (state is UpdateState.Waiting) Announce(record, DocumentEvent.Waiting);
                _ = TellAsync(record, deviceId);
            }
            if (state is UpdateState.Conflict) Announce(record, DocumentEvent.Conflict);
            await context.Response.WriteAsJsonAsync(new { state = state.ToString().ToLowerInvariant(), hash });
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidOperationException && !context.RequestAborted.IsCancellationRequested)
        {
            _host.Diagnostics.Record(DiagnosticsCategory.Handoff, "document.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            if (!context.Response.HasStarted) context.Response.StatusCode = (int)HttpStatusCode.InternalServerError;
        }
        finally { try { File.Delete(incoming); } catch (IOException) { } }
    }

    public void Dispose() => Store.Dispose();
}

public enum DocumentEvent
{
    Saved, SavedBeside, Waiting, Conflict,

    /// <summary>New content from a device, for the live window.</summary>
    Written,

    /// <summary>A device is done: the live window comes to the front.</summary>
    Show,

    /// <summary>The person has to close the old state in the program in front; then the new one opens.</summary>
    CloseFirst,

    /// <summary>It was not closed in time. Nothing is lost: the change still waits.</summary>
    GaveUp
}

public sealed record DocumentRequest(string RequestId, string? Id = null, string? Key = null, string? Name = null, string? Target = null);
