using System.Net;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Http.Features;

namespace Pairly.Remote;

internal enum PcState { SignIn, Locked, Unlocked }

/// <summary>What the service needs from Windows.</summary>
internal interface IWindows
{
    PcState State { get; }
    /// <summary>0 when Windows accepts the password, else its error.</summary>
    int CheckPassword(string user, ReadOnlySpan<byte> password);
    void TurnOff(bool restart);
    /// <summary>Starts Pairly as soon as this user is signed in.</summary>
    void StartPairly(string sid);
}

internal interface ISignInScreen
{
    /// <summary>Hands the password to the sign-in screen of the PC's own display and waits for what Windows says.</summary>
    Task<string> SignInAsync(string sid, byte[] password, CancellationToken token);
}

internal static class Outcome
{
    public const string Done = "done", Already = "already", Password = "password", Refused = "refused", NoScreen = "no-screen", Key = "key";
}

internal static class Api
{
    private sealed record EnrollRequest(string Secret, string Name, string PublicKey, string? Replaces);
    private sealed record UnlockRequest(string Key);
    private sealed record PowerRequest(string Action);
    private static readonly SemaphoreSlim OneAtATime = new(1);

    public static void Map(WebApplication app)
    {
        var log = app.Logger;
        app.UseWebSockets(new WebSocketOptions { KeepAliveInterval = TimeSpan.FromSeconds(10), KeepAliveTimeout = TimeSpan.FromSeconds(20) });
        app.Use(async (http, next) =>
        {
            var guard = http.RequestServices.GetRequiredService<Guard>();
            var from = http.Connection.RemoteIpAddress ?? IPAddress.None;
            if (http.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } size) size.MaxRequestBodySize = 8192;
            // A phone that was shut out may still be set up again: that takes the code on the PC's own screen, and ends after five wrong ones.
            if (http.Request.Path != "/v1/enroll" && guard.IsBlocked(from)) { http.Response.StatusCode = StatusCodes.Status429TooManyRequests; return; }
            http.Response.Headers.CacheControl = "no-store";
            if (http.Request.Path != "/v1/enroll")
            {
                if (Caller(http) is not { } phone)
                {
                    guard.Failed(from);
                    http.Response.StatusCode = StatusCodes.Status401Unauthorized;
                    return;
                }

                http.Items["phone"] = phone;
            }

            await next();
        });

        app.MapGet("/v1/state", (HttpContext http, IWindows windows) =>
        {
            var phone = (Phone)http.Items["phone"]!;
            return Results.Json(new { state = Word(windows.State), key = phone.WrappedKey, version = Installer.Version });
        });

        app.MapPost("/v1/enroll", (HttpContext http, EnrollRequest body, Enrollment enrollment, Guard guard) =>
        {
            var from = http.Connection.RemoteIpAddress ?? IPAddress.None;
            var name = new string((body.Name ?? "").Where(c => !char.IsControl(c)).Take(64).ToArray()).Trim();
            var key = Decode(body.PublicKey, 1024);
            // Only the phone that owns the earlier entry may replace it.
            var replaces = body.Replaces is { Length: > 0 } && Caller(http) is { } old && old.Id == body.Replaces ? old.Id : null;
            if (key is null || name.Length == 0 || body.Secret is not { Length: 32 } || enrollment.Finish(body.Secret, name, key, replaces) is not { } added)
            {
                guard.Failed(from);
                return Results.StatusCode(StatusCodes.Status403Forbidden);
            }

            guard.Passed(from);
            log.LogInformation("{Phone} may now unlock this PC.", name);
            return Results.Json(new { id = added.Phone.Id, token = added.Token });
        });

        app.MapPost("/v1/unlock", async (HttpContext http, UnlockRequest body, Vault vault, IWindows windows, ISignInScreen screen, Guard guard) =>
        {
            var phone = (Phone)http.Items["phone"]!;
            var from = http.Connection.RemoteIpAddress ?? IPAddress.None;
            if (!await OneAtATime.WaitAsync(TimeSpan.FromSeconds(1))) return Answer("busy");
            var key = Decode(body.Key, 32);
            byte[]? password = null;
            try
            {
                password = key is null ? null : vault.Open(phone.Id, key);
                if (password is null) { guard.Failed(from); return Answer(Outcome.Key); }
                guard.Passed(from);
                var before = windows.State;
                if (before == PcState.Unlocked) return Answer(Outcome.Already);
                // Asked first, because the sign-in screen would show an error that someone has to click away.
                if (windows.CheckPassword(phone.User, password) is not 0 and var error)
                {
                    log.LogWarning("{Phone} could not unlock this PC: Windows no longer accepts the saved password ({Error}).", phone.Name, error);
                    return Answer(Outcome.Password);
                }

                // Not tied to the request: once handed over, the answer matters even if the phone's connection drops.
                using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(40));
                var outcome = await screen.SignInAsync(phone.Sid, password, limit.Token);
                log.LogInformation("{Phone} asked to unlock this PC: {Outcome}.", phone.Name, outcome);
                if (outcome == Outcome.Done && before == PcState.SignIn) windows.StartPairly(phone.Sid);
                return Answer(outcome);
            }
            finally
            {
                if (key is not null) CryptographicOperations.ZeroMemory(key);
                if (password is not null) CryptographicOperations.ZeroMemory(password);
                OneAtATime.Release();
            }
        });

        app.Map("/v1/control", async (HttpContext http, Vault vault, Guard guard, Control control) =>
        {
            if (!http.WebSockets.IsWebSocketRequest) { http.Response.StatusCode = StatusCodes.Status400BadRequest; return; }
            var phone = (Phone)http.Items["phone"]!;
            var from = http.Connection.RemoteIpAddress ?? IPAddress.None;
            using var socket = await http.WebSockets.AcceptWebSocketAsync();
            byte[]? key = null;
            try
            {
                // The same proof of a fingerprint as for unlocking, which whoever has it could do anyway. It works once.
                using (var limit = CancellationTokenSource.CreateLinkedTokenSource(http.RequestAborted))
                {
                    limit.CancelAfter(TimeSpan.FromSeconds(10));
                    key = await Control.ReceiveAsync(socket, 200, limit.Token) is { Text: true } first ? Decode(Encoding.ASCII.GetString(first.Content), 32) : null;
                }

                if ((key is null ? null : vault.Open(phone.Id, key)) is not { } password)
                {
                    guard.Failed(from);
                    await socket.CloseAsync((WebSocketCloseStatus)4001, "key", http.RequestAborted);
                    return;
                }

                CryptographicOperations.ZeroMemory(password);
                guard.Passed(from);
                // As it is now: opening it has just replaced the key.
                await control.RunAsync(socket, phone, http.RequestAborted);
                if (socket.State is WebSocketState.Open or WebSocketState.CloseReceived)
                {
                    using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(3));
                    await socket.CloseAsync(WebSocketCloseStatus.NormalClosure, null, limit.Token);
                }
            }
            catch (Exception ex) when (ex is OperationCanceledException or WebSocketException or IOException) { /* the phone went away */ }
            finally { if (key is not null) CryptographicOperations.ZeroMemory(key); }
        });

        app.MapPost("/v1/power", (HttpContext http, PowerRequest body, IWindows windows) =>
        {
            if (body.Action is not ("off" or "restart")) return Results.BadRequest();
            log.LogInformation("{Phone} asked this PC to {Action}.", ((Phone)http.Items["phone"]!).Name, body.Action == "off" ? "turn off" : "restart");
            windows.TurnOff(body.Action == "restart");
            return Answer(Outcome.Done);
        });
    }

    private static Phone? Caller(HttpContext http)
    {
        var parts = http.Request.Headers.Authorization.ToString().Split(' ', 2) is ["Pairly", var rest] ? rest.Split(':', 2) : [];
        return parts.Length == 2 ? http.RequestServices.GetRequiredService<Vault>().Find(parts[0], parts[1]) : null;
    }

    private static IResult Answer(string outcome) => Results.Json(new { outcome });
    private static string Word(PcState state) => state switch { PcState.SignIn => "signin", PcState.Locked => "locked", _ => "unlocked" };

    private static byte[]? Decode(string? text, int atMost)
    {
        if (text is null || text.Length > atMost * 2) return null;
        try { return Convert.FromBase64String(text) is { } bytes && bytes.Length <= atMost ? bytes : null; }
        catch (FormatException) { return null; }
    }
}
