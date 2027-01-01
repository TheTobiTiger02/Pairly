using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Security.Principal;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.Extensions.Hosting.WindowsServices;

namespace Pairly.Remote;

internal static class Program
{
    private static async Task<int> Main(string[] arguments)
    {
        try
        {
            if (arguments is not (["service"] or ["setup"] or ["agent", ..] or [])) Native.UseConsole();
            switch (arguments)
            {
                case ["setup"] when IsAdministrator && string.Equals(Environment.ProcessPath, Installer.Program, StringComparison.OrdinalIgnoreCase): ShowWindow(); return 0;
                // Started by a double-click: installs, and goes on with the installed copy, which only administrators can change.
                case [] or ["setup"] when IsAdministrator:
                    Installer.Install();
                    using (var window = Process.Start(new ProcessStartInfo(Installer.Program, ["setup"]) { WorkingDirectory = Installer.Folder })!) Native.AllowSetForegroundWindow((uint)window.Id);
                    return 0;
                case ["service"] when WindowsServiceHelpers.IsWindowsService():
                    await ServeAsync();
                    return 0;
                case ["agent", var read, var write] when WindowsIdentity.GetCurrent().IsSystem:
                    Agent.Run(read, write);
                    return 0;
                case ["install"] when IsAdministrator: Installer.Install(); Console.WriteLine("Installed."); return 0;
                case ["uninstall"] when IsAdministrator: Installer.Uninstall(); Console.WriteLine("Removed."); return 0;
                case ["add"] when IsAdministrator: return await AddAsync();
                case ["list"] when IsAdministrator:
                    foreach (var phone in (await AskAsync(new("list"))).Phones ?? []) Console.WriteLine($"{phone.Id}  {phone.Name}  {phone.User}  {phone.Added:d}");
                    return 0;
                case ["remove", var id] when IsAdministrator: return (await AskAsync(new("remove", Id: id))).Error is null ? 0 : 1;
                case [] or ["setup" or "install" or "uninstall"]:
                    // Windows asks for permission, and the same starts again with it.
                    using (var again = Process.Start(new ProcessStartInfo(Environment.ProcessPath!, arguments) { UseShellExecute = true, Verb = "runas" })) { await again!.WaitForExitAsync(); return again.ExitCode; }
                default: Console.WriteLine("PairlyRemote [setup | install | uninstall | add | list | remove <id>]   (as administrator)"); return 2;
            }
        }
        catch (Exception ex) when (ex is not OutOfMemoryException)
        {
            if (WindowsServiceHelpers.IsWindowsService()) throw;
            // 1223: the user said no when Windows asked for permission.
            if (ex is System.ComponentModel.Win32Exception { NativeErrorCode: 1223 }) return 1;
            if (arguments is [] or ["setup"]) Native.ShowError(ex.Message);
            else Console.Error.WriteLine(ex.Message);
            return 1;
        }
    }

    /// <summary>On its own, so that nothing else here loads WPF. Only the installed copy has the files it needs.</summary>
    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    private static void ShowWindow() => SetupWindow.Open();

    private static bool IsAdministrator => new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator);

    private static async Task ServeAsync()
    {
        Store.Prepare();
        using var certificate = Store.Certificate();
        var builder = WebApplication.CreateSlimBuilder(new WebApplicationOptions { Args = [], ContentRootPath = AppContext.BaseDirectory });
        builder.Host.UseWindowsService(options => options.ServiceName = "Pairly Remote");
        // Who unlocked and what went wrong belongs in the event log, not every request.
        builder.Logging.ClearProviders().AddEventLog(log => log.SourceName = "Pairly Remote").AddFilter("Microsoft", LogLevel.Warning)
            .AddFilter<Microsoft.Extensions.Logging.EventLog.EventLogLoggerProvider>(null, LogLevel.Information).AddFilter<Microsoft.Extensions.Logging.EventLog.EventLogLoggerProvider>("Microsoft", LogLevel.Warning);
        builder.WebHost.UseKestrelHttpsConfiguration();
        builder.WebHost.ConfigureKestrel(server =>
        {
            server.AddServerHeader = false;
            server.Limits.MaxConcurrentConnections = 32;
            server.Limits.MaxRequestBodySize = 8192;
            server.Limits.RequestHeadersTimeout = TimeSpan.FromSeconds(10);
            server.Listen(IPAddress.IPv6Any, Store.Port, listen =>
            {
                // Before TLS: the internet doesn't even get a handshake.
                listen.Use(next => connection => Guard.IsHome((connection.RemoteEndPoint as IPEndPoint)?.Address) ? next(connection) : Task.CompletedTask);
                listen.Protocols = HttpProtocols.Http1;
                listen.UseHttps(certificate);
            });
        });
        AddServices(builder.Services, new Vault(Path.Combine(Store.Folder, "phones.json")));
        builder.Services.AddSingleton<IWindows, RealWindows>();
        builder.Services.AddSingleton<IHandsFactory, RealHands>();
        builder.Services.AddSingleton<SignInScreen>();
        builder.Services.AddSingleton<ISignInScreen>(services => services.GetRequiredService<SignInScreen>());
        builder.Services.AddHostedService(services => services.GetRequiredService<SignInScreen>());
        var fingerprint = Store.Fingerprint(certificate);
        builder.Services.AddHostedService(services => ActivatorUtilities.CreateInstance<SetupService>(services, fingerprint));
        await using var app = builder.Build();
        Api.Map(app);
        await app.RunAsync();
    }

    internal static void AddServices(IServiceCollection services, Vault vault)
    {
        services.AddSingleton(TimeProvider.System);
        services.AddSingleton(vault);
        services.AddSingleton<Guard>();
        services.AddSingleton<Enrollment>();
        services.AddSingleton<Control>();
    }

    private static async Task<SetupAnswer> AskAsync(SetupRequest request)
    {
        await using var pipe = await SetupPipe.ConnectAsync(CancellationToken.None);
        await SetupPipe.WriteAsync(pipe, request, CancellationToken.None);
        return await SetupPipe.ReadAsync<SetupAnswer>(pipe, CancellationToken.None);
    }

    private static async Task<int> AddAsync()
    {
        using var me = WindowsIdentity.GetCurrent();
        Console.Write($"Windows password of {me.Name} (not the PIN): ");
        var password = ReadPassword();
        try
        {
            await using var pipe = await SetupPipe.ConnectAsync(CancellationToken.None);
            await SetupPipe.WriteAsync(pipe, new SetupRequest("add", me.User!.Value, me.Name, password), CancellationToken.None);
            var answer = await SetupPipe.ReadAsync<SetupAnswer>(pipe, CancellationToken.None);
            if (answer.Error is not null) { Console.WriteLine($"Windows did not accept the password ({answer.Code})."); return 1; }
            Console.WriteLine(answer.Link);
            var added = await SetupPipe.ReadAsync<SetupAnswer>(pipe, CancellationToken.None);
            Console.WriteLine(added.Added is null ? "No phone answered in time." : $"{added.Added} can now unlock this PC.");
            return added.Added is null ? 1 : 0;
        }
        finally { CryptographicOperations.ZeroMemory(password); }
    }

    /// <summary>As UTF-16, the way Windows takes it, and never as a string that can't be wiped.</summary>
    private static byte[] ReadPassword()
    {
        var typed = new List<char>(128);
        while (true)
        {
            var key = Console.IsInputRedirected ? Console.In.Read() is var c and >= 0 ? (char)c : '\r' : Console.ReadKey(intercept: true).KeyChar;
            if (key is '\r' or '\n') break;
            if (key == '\b') { if (typed.Count > 0) typed.RemoveAt(typed.Count - 1); }
            else if (key != '\0') typed.Add(key);
        }

        Console.WriteLine();
        var bytes = new byte[typed.Count * 2];
        for (var i = 0; i < typed.Count; i++) { BitConverter.TryWriteBytes(bytes.AsSpan(i * 2), typed[i]); typed[i] = '\0'; }
        return bytes;
    }
}
