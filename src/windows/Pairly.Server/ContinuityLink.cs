using System.Text.Json;
using Microsoft.AspNetCore.Http;
using Pairly.Core;
using Pairly.Protocol;
using Pairly.Server.Streaming;

namespace Pairly.Server;

/// <summary>Optional Windows features share the authenticated Pairly session and ticket issuer.</summary>
public sealed class ContinuityLink(HostIdentity identity, DeviceRegistry devices, WebSocketSessionHub sessions, StreamTicketStore tickets)
{
    private long _sequence;
    public HostIdentity Identity => identity;
    public DeviceRegistry Devices => devices;
    public StreamTicketStore Tickets => tickets;
    public Func<string, long, JsonElement, Task>? Receive { get; set; }
    public Action<string, long>? Disconnected { get; set; }
    public Func<StreamConnection, CancellationToken, Task>? Stream { get; set; }
    public Func<HttpContext, Task>? Browser { get; set; }
    public Func<string, string?>? ResolveFile { get; set; }
    public Func<HttpContext, string, Task>? Document { get; set; }
    public Task<bool> SendAsync<T>(string id, T message) => sessions.SendAsync(id,
        ProtocolEnvelope.Create(ProtocolMessageTypes.Continuity, "pc-host", Interlocked.Increment(ref _sequence), message), CancellationToken.None);
}
