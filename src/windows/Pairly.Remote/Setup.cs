using System.Buffers.Binary;
using System.IO.Pipes;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.Json;

namespace Pairly.Remote;

/// <summary>
/// What an administrator at the PC can ask of the service: add a phone, list them, remove one. The Windows password takes
/// this way only; the everyday Pairly app, which any program of the user could imitate, never sees it.
/// </summary>
internal sealed record SetupRequest(string Ask, string? Sid = null, string? User = null, byte[]? Password = null, string? Id = null);

internal sealed record SetupPhone(string Id, string Name, string User, DateTimeOffset Added);
internal sealed record SetupAnswer(string? Error = null, int Code = 0, string? Link = null, string? Added = null, SetupPhone[]? Phones = null);

internal static class SetupPipe
{
    public const string Name = "Pairly.Remote.Setup";
    private const int Longest = 64 * 1024;

    public static async Task WriteAsync<T>(Stream pipe, T value, CancellationToken token)
    {
        var body = JsonSerializer.SerializeToUtf8Bytes(value);
        var head = new byte[4];
        BinaryPrimitives.WriteInt32LittleEndian(head, body.Length);
        try { await pipe.WriteAsync(head, token); await pipe.WriteAsync(body, token); await pipe.FlushAsync(token); }
        finally { CryptographicOperations.ZeroMemory(body); }
    }

    public static async Task<T> ReadAsync<T>(Stream pipe, CancellationToken token)
    {
        var head = new byte[4];
        await pipe.ReadExactlyAsync(head, token);
        var length = BinaryPrimitives.ReadInt32LittleEndian(head);
        if (length is < 2 or > Longest) throw new IOException("Unexpected message.");
        var body = new byte[length];
        try { await pipe.ReadExactlyAsync(body, token); return JsonSerializer.Deserialize<T>(body) ?? throw new IOException("Unexpected message."); }
        finally { CryptographicOperations.ZeroMemory(body); }
    }

    /// <summary>Connects to the service, and to nothing that merely took the pipe's name.</summary>
    public static async Task<NamedPipeClientStream> ConnectAsync(CancellationToken token)
    {
        var pipe = new NamedPipeClientStream(".", Name, PipeDirection.InOut, PipeOptions.Asynchronous, TokenImpersonationLevel.Identification);
        try
        {
            await pipe.ConnectAsync(10_000, token);
            if (!Native.IsServedBySystem(pipe.SafePipeHandle.DangerousGetHandle())) throw new IOException("The Pairly Remote service is not running.");
            return pipe;
        }
        catch { await pipe.DisposeAsync(); throw; }
    }
}

internal sealed class SetupService(Vault vault, Enrollment enrollment, IWindows windows, string fingerprint, ILogger<SetupService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try
            {
                using var pipe = Pipes.Create(SetupPipe.Name, 1, WellKnownSidType.BuiltinAdministratorsSid);
                await pipe.WaitForConnectionAsync(stop);
                await AnswerAsync(pipe, stop);
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested) { return; }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException or OperationCanceledException)
            {
                log.LogWarning("Setup ended early: {Problem}", ex.GetType().Name);
                await Task.Delay(300, stop).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            }
        }
    }

    private async Task AnswerAsync(NamedPipeServerStream pipe, CancellationToken stop)
    {
        using var first = CancellationTokenSource.CreateLinkedTokenSource(stop);
        first.CancelAfter(TimeSpan.FromSeconds(10));
        var request = await SetupPipe.ReadAsync<SetupRequest>(pipe, first.Token);
        switch (request.Ask)
        {
            case "list":
                await SetupPipe.WriteAsync(pipe, new SetupAnswer(Phones: vault.Phones.Select(item => new SetupPhone(item.Id, item.Name, item.User, item.Added)).ToArray()), stop);
                break;
            case "remove":
                await SetupPipe.WriteAsync(pipe, new SetupAnswer(vault.Remove(request.Id ?? "") ? null : "unknown"), stop);
                break;
            case "add" when request is { Sid.Length: > 0, User.Length: > 0, Password.Length: > 0 }:
                if (windows.CheckPassword(request.User, request.Password) is not 0 and var code)
                {
                    CryptographicOperations.ZeroMemory(request.Password);
                    await SetupPipe.WriteAsync(pipe, new SetupAnswer("password", code), stop);
                    break;
                }

                var (secret, done) = enrollment.Start(request.Sid, request.User, request.Password);
                try
                {
                    await SetupPipe.WriteAsync(pipe, new SetupAnswer(Link: Link(Environment.MachineName, Store.Addresses(), fingerprint, secret)), stop);
                    // Closing the window, which closes the pipe, ends the offer.
                    var gone = pipe.ReadAsync(new byte[1], stop).AsTask();
                    var name = await Task.WhenAny(done, gone, Task.Delay(Enrollment.Lasts, stop)) == done ? await done : null;
                    if (name is not null || !gone.IsCompleted) await SetupPipe.WriteAsync(pipe, new SetupAnswer(name is null ? "expired" : null, Added: name), stop);
                }
                finally { enrollment.Cancel(); }

                break;
            default:
                await SetupPipe.WriteAsync(pipe, new SetupAnswer("unknown"), stop);
                break;
        }

        // Closing at once would take unread bytes along.
        if (pipe.IsConnected) await Task.Run(pipe.WaitForPipeDrain, stop).WaitAsync(TimeSpan.FromSeconds(3), stop);
    }

    /// <summary>What the QR code says. The fingerprint comes from the PC's own screen, so the phone talks to this PC and no other.</summary>
    internal static string Link(string name, string[] addresses, string fingerprint, string secret) =>
        $"pairly://remote?v=1&name={Uri.EscapeDataString(name)}&ip={string.Join(',', addresses)}&port={Store.Port}&fp={fingerprint}&code={secret}";
}
