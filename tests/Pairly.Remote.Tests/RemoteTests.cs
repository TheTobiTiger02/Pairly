using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;

namespace Pairly.Remote.Tests;

/// <summary>The real endpoints over real HTTP, with a pretended Windows behind them.</summary>
public sealed class RemoteTests : IAsyncLifetime
{
    private sealed class Clock : TimeProvider
    {
        public DateTimeOffset Now = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private sealed class PretendWindows : IWindows, ISignInScreen
    {
        public PcState State { get; set; } = PcState.Locked;
        public string Password = "Grüße 7!";
        public string Answer = Outcome.Done;
        public readonly List<string> Entered = [];
        public readonly List<bool> TurnedOff = [];
        public int CheckPassword(string user, ReadOnlySpan<byte> password) => Encoding.Unicode.GetString(password) == Password ? 0 : 1326;
        public void TurnOff(bool restart) => TurnedOff.Add(restart);
        public readonly List<string> Started = [];
        public void StartPairly(string sid) => Started.Add(sid);
        public Task<string> SignInAsync(string sid, byte[] password, CancellationToken token) { Entered.Add(sid + " " + Encoding.Unicode.GetString(password)); return Task.FromResult(Answer); }
    }

    private sealed class PretendHands : IHandsFactory, IHands
    {
        private readonly System.IO.Pipelines.Pipe _tell = new(), _hear = new();
        public bool SecureKeys = true;
        public int Pressed;
        public bool Gone;
        public Stream Tell => _tell.Writer.AsStream();
        public Stream Hear => _hear.Reader.AsStream();
        public Stream Told => _tell.Reader.AsStream();
        public Stream Say => _hear.Writer.AsStream();
        public bool InPlace { get; set; } = true;
        public string SignedIn = "S-1-5-21-1";
        public IHands? Start(string sid) => sid == SignedIn ? this : null;
        public bool PressSecureKeys() { Pressed++; return SecureKeys; }
        public void Dispose() => Gone = true;
    }

    private readonly PretendHands _hands = new();
    private readonly string _folder = Directory.CreateTempSubdirectory("pairly-remote").FullName;
    private readonly Clock _clock = new();
    private readonly PretendWindows _windows = new();
    private readonly RSA _phoneKey = RSA.Create(3072);
    private WebApplication _app = null!;
    private HttpClient _http = null!;

    private Vault Vault => _app.Services.GetRequiredService<Vault>();
    private string PhonesFile => Path.Combine(_folder, "phones.json");

    public async Task InitializeAsync()
    {
        var builder = WebApplication.CreateSlimBuilder();
        builder.WebHost.UseUrls("http://127.0.0.1:0");
        Program.AddServices(builder.Services, new Vault(PhonesFile));
        builder.Services.Replace(ServiceDescriptor.Singleton<TimeProvider>(_clock));
        builder.Services.AddSingleton<IWindows>(_windows).AddSingleton<ISignInScreen>(_windows).AddSingleton<IHandsFactory>(_hands);
        _app = builder.Build();
        Api.Map(_app);
        await _app.StartAsync();
        _http = new() { BaseAddress = new(_app.Urls.Single()) };
    }

    public async Task DisposeAsync()
    {
        _http.Dispose();
        await _app.DisposeAsync();
        _phoneKey.Dispose();
        Directory.Delete(_folder, true);
    }

    private string Offer(string password = "Grüße 7!") =>
        _app.Services.GetRequiredService<Enrollment>().Start("S-1-5-21-1", @"PC\me", Encoding.Unicode.GetBytes(password)).Secret;

    private Task<HttpResponseMessage> EnrollAsync(string secret, string? replaces = null) =>
        _http.PostAsJsonAsync("/v1/enroll", new { secret, name = "S25", publicKey = Convert.ToBase64String(_phoneKey.ExportSubjectPublicKeyInfo()), replaces });

    private async Task<string> PairAsync()
    {
        using var answer = await EnrollAsync(Offer());
        answer.EnsureSuccessStatusCode();
        var body = await answer.Content.ReadFromJsonAsync<JsonElement>();
        var id = body.GetProperty("id").GetString()!;
        _http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Pairly", $"{id}:{body.GetProperty("token").GetString()}");
        return id;
    }

    private async Task<byte[]> KeyAsync()
    {
        var state = await _http.GetFromJsonAsync<JsonElement>("/v1/state");
        return _phoneKey.Decrypt(Convert.FromBase64String(state.GetProperty("key").GetString()!), RSAEncryptionPadding.OaepSHA1);
    }

    private async Task<string> UnlockAsync(byte[] key)
    {
        using var answer = await _http.PostAsJsonAsync("/v1/unlock", new { key = Convert.ToBase64String(key) });
        return answer.IsSuccessStatusCode ? (await answer.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("outcome").GetString()! : ((int)answer.StatusCode).ToString();
    }

    [Fact]
    public void A_phone_looks_at_home_first_then_over_Tailscale_then_anywhere_else() => Assert.Equal(
        ["192.168.1.4", "100.64.0.2", "172.25.48.1"],
        Store.Order(new[] { ("172.25.48.1", false), ("169.254.3.4", false), ("100.64.0.2", false), ("192.168.1.4", true), ("8.8.8.8", true) }
            .Select(item => (IPAddress.Parse(item.Item1), item.Item2))));

    [Fact]
    public async Task APairedPhoneUnlocksAndEachKeyWorksOnce()
    {
        await PairAsync();
        var key = await KeyAsync();
        Assert.Equal(Outcome.Done, await UnlockAsync(key));
        Assert.Equal(["S-1-5-21-1 Grüße 7!"], _windows.Entered);
        Assert.Equal(Outcome.Key, await UnlockAsync(key));
        Assert.Equal(Outcome.Done, await UnlockAsync(await KeyAsync()));
        Assert.Equal(2, _windows.Entered.Count);
    }

    [Fact]
    public async Task TheFileHoldsNeitherThePasswordNorTheToken()
    {
        await PairAsync();
        var token = _http.DefaultRequestHeaders.Authorization!.Parameter!.Split(':')[1];
        var bytes = File.ReadAllBytes(PhonesFile);
        foreach (var secret in new[] { Encoding.Unicode.GetBytes("Grüße 7!"), Encoding.UTF8.GetBytes("Grüße 7!"), Encoding.UTF8.GetBytes(token), Encoding.ASCII.GetBytes(Convert.ToBase64String(Encoding.Unicode.GetBytes("Grüße 7!"))) })
            Assert.Equal(-1, bytes.AsSpan().IndexOf(secret));
        // What was saved still opens after the service started again.
        Assert.Equal("Grüße 7!", Encoding.Unicode.GetString(new Vault(PhonesFile).Open(Vault.Phones[0].Id, await KeyAsync())!));
    }

    [Fact]
    public async Task APasswordThatChangedNeverReachesTheSignInScreen()
    {
        await PairAsync();
        _windows.Password = "something new";
        Assert.Equal(Outcome.Password, await UnlockAsync(await KeyAsync()));
        Assert.Empty(_windows.Entered);
    }

    [Fact]
    public async Task AnUnlockedPcIsLeftAlone()
    {
        await PairAsync();
        _windows.State = PcState.Unlocked;
        Assert.Equal(Outcome.Already, await UnlockAsync(await KeyAsync()));
        Assert.Empty(_windows.Entered);
    }

    [Fact]
    public async Task WhoGuessesIsShutOutForAWhile()
    {
        await PairAsync();
        for (var i = 0; i < Guard.Tries; i++) Assert.Equal(Outcome.Key, await UnlockAsync(RandomNumberGenerator.GetBytes(32)));
        Assert.Equal("429", await UnlockAsync(RandomNumberGenerator.GetBytes(32)));
        Assert.Equal(HttpStatusCode.TooManyRequests, (await _http.GetAsync("/v1/state")).StatusCode);
        _clock.Now += Guard.Pause;
        Assert.Equal(Outcome.Done, await UnlockAsync(await KeyAsync()));
    }

    [Fact]
    public async Task StrangersLearnNothing()
    {
        await PairAsync();
        _http.DefaultRequestHeaders.Authorization = null;
        Assert.Equal(HttpStatusCode.Unauthorized, (await _http.GetAsync("/v1/state")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await _http.PostAsJsonAsync("/v1/power", new { action = "off" })).StatusCode);
        _http.DefaultRequestHeaders.Authorization = new("Pairly", Vault.Phones[0].Id + ":wrong");
        Assert.Equal(HttpStatusCode.Unauthorized, (await _http.GetAsync("/v1/state")).StatusCode);
        Assert.Empty(_windows.TurnedOff);
    }

    [Fact]
    public async Task ARemovedPhoneIsOut()
    {
        var id = await PairAsync();
        Assert.True(Vault.Remove(id));
        Assert.Equal(HttpStatusCode.Unauthorized, (await _http.GetAsync("/v1/state")).StatusCode);
    }

    [Fact]
    public async Task AnOfferWorksOnceAndNotForLong()
    {
        var secret = Offer();
        Assert.Equal(HttpStatusCode.Forbidden, (await EnrollAsync(new string('0', 32))).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await EnrollAsync(secret)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await EnrollAsync(secret)).StatusCode);
        var late = Offer();
        _clock.Now += Enrollment.Lasts;
        Assert.Equal(HttpStatusCode.Forbidden, (await EnrollAsync(late)).StatusCode);
        Assert.Single(Vault.Phones);
    }

    [Fact]
    public async Task GuessingEndsTheOffer()
    {
        var secret = Offer();
        for (var i = 0; i < Guard.Tries; i++) await EnrollAsync(new string('0', 32));
        Assert.Equal(HttpStatusCode.Forbidden, (await EnrollAsync(secret)).StatusCode);
        // Shut out by then, but setting up again at the PC still works.
        Assert.Equal(HttpStatusCode.OK, (await EnrollAsync(Offer())).StatusCode);
    }

    [Fact]
    public async Task SettingUpAgainReplacesOnlyTheOwnEntry()
    {
        var first = await PairAsync();
        Assert.Equal(HttpStatusCode.OK, (await EnrollAsync(Offer(), first)).StatusCode);
        Assert.Single(Vault.Phones);
        _http.DefaultRequestHeaders.Authorization = null;
        Assert.Equal(HttpStatusCode.OK, (await EnrollAsync(Offer(), Vault.Phones[0].Id)).StatusCode);
        Assert.Equal(2, Vault.Phones.Count);
    }

    [Fact]
    public async Task TurnsOffAndRestarts()
    {
        await PairAsync();
        Assert.True((await _http.PostAsJsonAsync("/v1/power", new { action = "restart" })).IsSuccessStatusCode);
        Assert.True((await _http.PostAsJsonAsync("/v1/power", new { action = "off" })).IsSuccessStatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.PostAsJsonAsync("/v1/power", new { action = "format" })).StatusCode);
        Assert.Equal([true, false], _windows.TurnedOff);
    }

    [Theory]
    [InlineData("192.168.1.4", true)]
    [InlineData("172.31.0.1", true)]
    [InlineData("100.101.1.2", true)]
    [InlineData("::ffff:10.1.1.1", true)]
    [InlineData("fd7a:115c:a1e0::5", true)]
    [InlineData("fe80::1", true)]
    [InlineData("172.32.0.1", false)]
    [InlineData("100.128.0.1", false)]
    [InlineData("8.8.8.8", false)]
    [InlineData("::ffff:8.8.8.8", false)]
    [InlineData("2001:db8::1", false)]
    public void OnlyHomeAndTailscaleGetThrough(string address, bool allowed) => Assert.Equal(allowed, Guard.IsHome(IPAddress.Parse(address)));

    [Fact]
    public void WeakOrBrokenKeysAreRefused()
    {
        using var weak = RSA.Create(1024);
        Assert.False(Vault.IsUsableKey(weak.ExportSubjectPublicKeyInfo()));
        Assert.False(Vault.IsUsableKey([1, 2, 3]));
        Assert.True(Vault.IsUsableKey(_phoneKey.ExportSubjectPublicKeyInfo()));
    }

    [Fact]
    public void TheCodeSaysWhatThePhoneNeeds() =>
        Assert.Equal("pairly://remote?v=1&name=Tom%27s%20PC&ip=192.168.1.4,100.64.0.2&port=7820&fp=ab&code=cd", SetupService.Link("Tom's PC", ["192.168.1.4", "100.64.0.2"], "ab", "cd"));

    private async Task<System.Net.WebSockets.ClientWebSocket> ControlAsync(byte[] key)
    {
        var socket = new System.Net.WebSockets.ClientWebSocket();
        socket.Options.SetRequestHeader("Authorization", _http.DefaultRequestHeaders.Authorization!.ToString());
        await socket.ConnectAsync(new Uri(_http.BaseAddress!.ToString().Replace("http", "ws") + "v1/control"), default);
        await socket.SendAsync(Encoding.ASCII.GetBytes(Convert.ToBase64String(key)), System.Net.WebSockets.WebSocketMessageType.Text, true, default);
        return socket;
    }

    private static async Task<string?> HearAsync(System.Net.WebSockets.WebSocket socket) =>
        await Control.ReceiveAsync(socket, 1 << 20, new CancellationTokenSource(TimeSpan.FromSeconds(10)).Token) is { } said ? (said.Text ? "" : "picture ") + Encoding.UTF8.GetString(said.Content) : null;

    [Fact]
    public async Task AFingerprintGivesThePhoneControlAndItsKeyWorksOnce()
    {
        await PairAsync();
        var key = await KeyAsync();
        using (var socket = await ControlAsync(key))
        {
            Assert.Contains("ready", await HearAsync(socket));
            await socket.SendAsync(new byte[] { 7, 0, 0 }, System.Net.WebSockets.WebSocketMessageType.Binary, true, default);
            var told = await Packets.ReadAsync(_hands.Told, default);
            Assert.Equal(Packets.Input, told!.Value.Kind);
            Assert.Equal([7, 0, 0], told.Value.Content);
            await Packets.WriteAsync(_hands.Say, Packets.Picture, "jpeg"u8.ToArray(), default);
            Assert.Equal("picture jpeg", await HearAsync(socket));
            // Ctrl+Alt+Del is the service's own job.
            _hands.SecureKeys = false;
            await socket.SendAsync("""{"type":"secure"}"""u8.ToArray(), System.Net.WebSockets.WebSocketMessageType.Text, true, default);
            Assert.Contains("refused", await HearAsync(socket));
            Assert.Equal(1, _hands.Pressed);
            Assert.False(_hands.Gone);
        }

        for (var i = 0; i < 100 && !_hands.Gone; i++) await Task.Delay(50);
        Assert.True(_hands.Gone);
        using var again = await ControlAsync(key);
        Assert.Null(await HearAsync(again));
    }

    [Fact]
    public async Task GuessingTheKeyForControlIsShutOutToo()
    {
        await PairAsync();
        for (var i = 0; i < Guard.Tries; i++)
        {
            using var socket = await ControlAsync(new byte[32]);
            Assert.Null(await HearAsync(socket));
        }

        await Assert.ThrowsAsync<System.Net.WebSockets.WebSocketException>(async () => (await ControlAsync(new byte[32])).Dispose());
    }

    [Fact]
    public void SetupDoesNotAskForTheFileTheInstallerLeavesOut()
    {
        var folder = Directory.CreateTempSubdirectory("pairly-remote-test");
        try
        {
            File.WriteAllText(Path.Combine(folder.FullName, "PairlyRemote.deps.json"), """
                {"targets":{"net9.0/win-x64":{"runtimepack":{"runtime":{"System.Text.Json.dll":{}},"native":{"createdump.exe":{},"coreclr.dll":{}}}}}}
                """);
            var files = Installer.Needed(folder.FullName);
            Assert.DoesNotContain("createdump.exe", files);
            Assert.Contains("coreclr.dll", files);
            Assert.Contains("System.Text.Json.dll", files);
            Assert.Contains("PairlyRemote.exe", files);
        }
        finally { folder.Delete(recursive: true); }
    }

    [Fact]
    public async Task APhoneDoesNotReachAnotherUsersDesktop()
    {
        await PairAsync();
        _hands.SignedIn = "S-1-5-21-2";
        using var socket = await ControlAsync(await KeyAsync());
        Assert.Contains("user", await HearAsync(socket));
        Assert.Null(await HearAsync(socket));
    }

    [Fact]
    public async Task RemovingThePhoneEndsItsControl()
    {
        var id = await PairAsync();
        using var socket = await ControlAsync(await KeyAsync());
        Assert.Contains("ready", await HearAsync(socket));
        Vault.Remove(id);
        Assert.Null(await HearAsync(socket));
        for (var i = 0; i < 100 && !_hands.Gone; i++) await Task.Delay(50);
        Assert.True(_hands.Gone);
    }

    [Theory]
    [InlineData(false, 1)]
    [InlineData(true, 0)]
    public async Task PairlyStartsRightAfterASignInButNotAfterALock(bool locked, int starts)
    {
        await PairAsync();
        _windows.State = locked ? PcState.Locked : PcState.SignIn;
        Assert.Equal(Outcome.Done, await UnlockAsync(await KeyAsync()));
        Assert.Equal(starts, _windows.Started.Count);
    }
}
