using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Threading.Channels;

namespace Pairly.Remote;

/// <summary>
/// The service's end of the link to PairlyUnlock.dll, which connects from every sign-in screen while it is shown. Only
/// Windows itself can open the pipe, and the add-on in turn checks that Windows itself is behind it.
/// </summary>
internal sealed class SignInScreen(ILogger<SignInScreen> log) : BackgroundService, ISignInScreen
{
    private const string PipeName = "Pairly.Unlock";
    private sealed record Screen(NamedPipeServerStream Pipe, uint Session, Channel<string[]> Heard);
    private readonly object _gate = new();
    private readonly List<Screen> _screens = [];

    protected override Task ExecuteAsync(CancellationToken stop) => Task.WhenAll(Enumerable.Range(0, 4).Select(_ => ServeAsync(stop)));

    public async Task<string> SignInAsync(string sid, byte[] password, CancellationToken token)
    {
        // Just locked, or still starting: the screen may need a moment.
        Screen? screen = null;
        for (var i = 0; i < 60 && screen is null; i++)
        {
            var session = Native.ConsoleSession;
            lock (_gate) screen = _screens.LastOrDefault(item => item.Session == session);
            if (screen is null && i < 59) await Task.Delay(250, token).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
        }

        if (screen is null) return Outcome.NoScreen;
        while (screen.Heard.Reader.TryRead(out _)) { }
        var message = new byte[Encoding.Unicode.GetByteCount($"UNLOCK\0{sid}\0\0") + password.Length + 4];
        var at = Encoding.Unicode.GetBytes($"UNLOCK\0{sid}\0\0", message);
        password.CopyTo(message, at);
        try
        {
            await screen.Pipe.WriteAsync(message, token);
            await foreach (var said in screen.Heard.Reader.ReadAllAsync(token))
            {
                if (said is ["RESULT", "0", ..]) return Outcome.Done;
                if (said[0] is "RESULT" or "FAILED" or "EXPIRED" or "NOUSER")
                {
                    log.LogWarning("The sign-in screen did not let the phone in: {Answer}.", string.Join(' ', said));
                    return Outcome.Refused;
                }
            }
        }
        catch (Exception ex) when (ex is IOException or OperationCanceledException or ObjectDisposedException)
        {
            log.LogWarning("The sign-in screen went away before it answered ({Problem}).", ex.GetType().Name);
        }
        finally { CryptographicOperations.ZeroMemory(message); }

        return Outcome.NoScreen;
    }

    private async Task ServeAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try
            {
                using var pipe = Pipes.Create(PipeName, 4, WellKnownSidType.LocalSystemSid);
                await pipe.WaitForConnectionAsync(stop);
                await ListenAsync(pipe, stop);
            }
            catch (OperationCanceledException) { return; }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                log.LogWarning("The link to the sign-in screen failed: {Problem}", ex.Message);
                await Task.Delay(1000, stop).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            }
        }
    }

    private async Task ListenAsync(NamedPipeServerStream pipe, CancellationToken stop)
    {
        var buffer = new byte[2048];
        Screen? screen = null;
        try
        {
            while (await pipe.ReadAsync(buffer, stop) is > 0 and var read)
            {
                var said = Encoding.Unicode.GetString(buffer, 0, read).Split('\0');
                if (said is ["READY", _, var number, ..] && uint.TryParse(number, out var session))
                {
                    screen = new(pipe, session, Channel.CreateBounded<string[]>(16));
                    lock (_gate) _screens.Add(screen);
                }
                else screen?.Heard.Writer.TryWrite(said);
            }
        }
        finally
        {
            if (screen is not null)
            {
                lock (_gate) _screens.Remove(screen);
                screen.Heard.Writer.TryComplete();
            }
        }
    }
}

internal static class Pipes
{
    /// <summary>A pipe for <paramref name="who"/> and Windows itself, never reachable over the network.</summary>
    public static NamedPipeServerStream Create(string name, int instances, WellKnownSidType who)
    {
        var access = new PipeSecurity();
        access.AddAccessRule(new(new SecurityIdentifier(WellKnownSidType.NetworkSid, null), PipeAccessRights.FullControl, AccessControlType.Deny));
        foreach (var sid in new[] { WellKnownSidType.LocalSystemSid, who }.Distinct())
            access.AddAccessRule(new(new SecurityIdentifier(sid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
        return NamedPipeServerStreamAcl.Create(name, PipeDirection.InOut, instances, PipeTransmissionMode.Message, PipeOptions.Asynchronous | PipeOptions.WriteThrough, 8192, 8192, access);
    }
}
