using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Pipes;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;

namespace Pairly.Remote;

/// <summary>What sees and clicks for the phone: see <see cref="Agent"/>.</summary>
internal interface IHands : IDisposable
{
    Stream Tell { get; }
    Stream Hear { get; }
    /// <summary>The PC's own display still shows what these hands reach, and it is still that user's.</summary>
    bool InPlace { get; }
}

internal interface IHandsFactory
{
    /// <summary>Null unless the user with this <paramref name="sid"/> is the one signed in at the PC. A phone set up by one user must not reach another's desktop.</summary>
    IHands? Start(string sid);
    bool PressSecureKeys();
}

/// <summary>Little packets on a pipe: how long, what kind, and the content.</summary>
internal static class Packets
{
    public const byte Input = 1, Text = 2, Picture = 3;
    public const int Most = 16 << 20;

    public static async Task WriteAsync(Stream to, byte kind, ReadOnlyMemory<byte> content, CancellationToken token)
    {
        var all = new byte[5 + content.Length];
        BinaryPrimitives.WriteInt32LittleEndian(all, content.Length);
        all[4] = kind;
        content.CopyTo(all.AsMemory(5));
        await to.WriteAsync(all, token);
        await to.FlushAsync(token);
    }

    /// <summary>Null at the end.</summary>
    public static async Task<(byte Kind, byte[] Content)?> ReadAsync(Stream from, CancellationToken token)
    {
        var head = new byte[5];
        if (await from.ReadAtLeastAsync(head, 5, throwOnEndOfStream: false, token) < 5) return null;
        var length = BinaryPrimitives.ReadInt32LittleEndian(head);
        if (length is < 0 or > Most) return null;
        var content = new byte[length];
        return await from.ReadAtLeastAsync(content, length, throwOnEndOfStream: false, token) < length ? null : (head[4], content);
    }
}

/// <summary>
/// A phone that sees and answers what Windows keeps away from ordinary programs: questions for administrator rights, programs that
/// have them, and the lock screen. The phone talks to this service directly. If its clicks came through Pairly, any program on this
/// PC could pretend to be Pairly and say yes to its own question.
/// </summary>
internal sealed class Control(Vault vault, IHandsFactory hands, ILogger<Control> log)
{
    private const int MostFromPhone = 256 * 1024;
    private static readonly TimeSpan Look = TimeSpan.FromSeconds(2);
    private readonly object _gate = new();
    private CancellationTokenSource? _current;

    public async Task RunAsync(WebSocket socket, Phone phone, CancellationToken aborted)
    {
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(aborted);
        // One at a time; whoever came last has just shown a fingerprint.
        lock (_gate) { _current?.Cancel(); _current = stop; }
        try
        {
            using var agent = hands.Start(phone.Sid);
            if (agent is null)
            {
                await socket.SendAsync("""{"type":"user"}"""u8.ToArray(), WebSocketMessageType.Text, true, stop.Token);
                return;
            }

            log.LogInformation("{Phone} controls this PC, with administrator rights.", phone.Name);
            await socket.SendAsync("""{"type":"ready"}"""u8.ToArray(), WebSocketMessageType.Text, true, stop.Token);
            using var turn = new SemaphoreSlim(1);
            async Task Say(byte[] content, WebSocketMessageType type)
            {
                await turn.WaitAsync(stop.Token);
                try { await socket.SendAsync(content, type, true, stop.Token); } finally { turn.Release(); }
            }

            Task[] parts = [DownAsync(agent, Say, stop.Token), UpAsync(socket, agent, Say, stop.Token), WatchAsync(phone, agent, stop.Token)];
            await Task.WhenAny(parts);
            if (!stop.IsCancellationRequested && socket.State == WebSocketState.Open)
            {
                // Said before everything stops, or the phone would take it for a lost connection.
                using var limit = new CancellationTokenSource(Look);
                await turn.WaitAsync(limit.Token);
                try { await socket.CloseOutputAsync(WebSocketCloseStatus.NormalClosure, null, limit.Token); } finally { turn.Release(); }
            }

            stop.Cancel();
            agent.Dispose();
            await Task.WhenAll(parts).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            log.LogInformation("{Phone} no longer controls this PC.", phone.Name);
        }
        catch (Exception ex) when (ex is OperationCanceledException or WebSocketException or IOException) { /* the phone went away */ }
        catch (System.ComponentModel.Win32Exception ex) { log.LogWarning("Windows did not let the phone in: {Problem}", ex.Message); }
        finally { lock (_gate) if (ReferenceEquals(_current, stop)) _current = null; }
    }

    private static async Task DownAsync(IHands agent, Func<byte[], WebSocketMessageType, Task> say, CancellationToken token)
    {
        while (await Packets.ReadAsync(agent.Hear, token) is { } packet)
            await say(packet.Content, packet.Kind == Packets.Picture ? WebSocketMessageType.Binary : WebSocketMessageType.Text);
    }

    private async Task UpAsync(WebSocket socket, IHands agent, Func<byte[], WebSocketMessageType, Task> say, CancellationToken token)
    {
        while (await ReceiveAsync(socket, MostFromPhone, token) is { } said)
        {
            if (said.Text && IsSecureKeys(said.Content))
            {
                if (!hands.PressSecureKeys()) await say("""{"type":"refused"}"""u8.ToArray(), WebSocketMessageType.Text);
            }
            else await Packets.WriteAsync(agent.Tell, said.Text ? Packets.Text : Packets.Input, said.Content, token);
        }
    }

    /// <summary>Someone who removes a phone doesn't expect it to go on.</summary>
    private async Task WatchAsync(Phone phone, IHands agent, CancellationToken token)
    {
        while (agent.InPlace && vault.Phones.Any(item => item.Id == phone.Id && item.Added == phone.Added)) await Task.Delay(Look, token);
    }

    private static bool IsSecureKeys(byte[] text)
    {
        try { using var json = JsonDocument.Parse(text); return json.RootElement.TryGetProperty("type", out var type) && type.GetString() == "secure"; }
        catch (Exception ex) when (ex is JsonException or InvalidOperationException) { return false; }
    }

    /// <summary>One whole message, or null when it is over or too long.</summary>
    public static async Task<(bool Text, byte[] Content)?> ReceiveAsync(WebSocket socket, int most, CancellationToken token)
    {
        var buffer = new byte[4096];
        using var all = new MemoryStream();
        while (true)
        {
            var part = await socket.ReceiveAsync(buffer.AsMemory(), token);
            if (part.MessageType == WebSocketMessageType.Close || all.Length + part.Count > most) return null;
            all.Write(buffer, 0, part.Count);
            if (part.EndOfMessage) return (part.MessageType == WebSocketMessageType.Text, all.ToArray());
        }
    }
}

internal sealed class RealHands : IHandsFactory
{
    private sealed class Started : IHands
    {
        private readonly AnonymousPipeServerStream _tell = new(PipeDirection.Out, HandleInheritability.Inheritable), _hear = new(PipeDirection.In, HandleInheritability.Inheritable);
        private readonly uint _session;
        private readonly string _sid;
        private readonly Process _process;
        private int _gone;

        public Started(uint session, string sid)
        {
            (_session, _sid) = (session, sid);
            try { _process = Sessions.StartAgent(_session, _tell.GetClientHandleAsString(), _hear.GetClientHandleAsString()); }
            catch { _tell.Dispose(); _hear.Dispose(); throw; }
            _tell.DisposeLocalCopyOfClientHandle();
            _hear.DisposeLocalCopyOfClientHandle();
        }

        public Stream Tell => _tell;
        public Stream Hear => _hear;
        public bool InPlace => IsTheirs(_session, _sid);

        public void Dispose()
        {
            if (Interlocked.Exchange(ref _gone, 1) != 0) return;
            // Its pipe ends, and with that it lets go of every key and leaves. Should it hang, it is ended.
            _tell.Dispose();
            try { if (!_process.WaitForExit(2000)) _process.Kill(); } catch (Exception ex) when (ex is InvalidOperationException or System.ComponentModel.Win32Exception) { }
            _hear.Dispose();
            _process.Dispose();
        }
    }

    private static bool IsTheirs(uint session, string sid) => session == Native.ConsoleSession && Native.ConsoleUser?.Sid == sid;

    public IHands? Start(string sid) => Native.ConsoleSession is var session && IsTheirs(session, sid) ? new Started(session, sid) : null;
    public bool PressSecureKeys() => Sessions.PressSecureKeys();
}
