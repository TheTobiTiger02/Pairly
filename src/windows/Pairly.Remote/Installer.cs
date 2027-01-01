using System.Diagnostics;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.Win32;

namespace Pairly.Remote;

/// <summary>Puts the service and the sign-in add-on on this PC, and takes every trace of them off again.</summary>
internal static class Installer
{
    private const string Service = "PairlyRemote", Rule = "Pairly Remote", AddOn = "{5B0C4B5E-6C0A-4F0E-9A57-3D3E1C7F2A64}";
    private const string Providers = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\" + AddOn;
    private const string Class = @"SOFTWARE\Classes\CLSID\" + AddOn;
    private const string Listed = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\PairlyRemote";
    public static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Pairly Remote");
    public static string Program => Path.Combine(Folder, "PairlyRemote.exe");

    public static string Version => FileVersionInfo.GetVersionInfo(Environment.ProcessPath!) is var info ? $"{info.FileMajorPart}.{info.FileMinorPart}.{info.FileBuildPart}" : "";

    /// <summary>It comes in Pairly's folder and shares .NET with it. These are the files it needs for itself. Not .NET's crash dump tool: the installer package leaves it out.</summary>
    internal static string[] Needed(string folder)
    {
        using var list = JsonDocument.Parse(File.ReadAllBytes(Path.Combine(folder, "PairlyRemote.deps.json")));
        return list.RootElement.GetProperty("targets").EnumerateObject().SelectMany(target => target.Value.EnumerateObject())
            .SelectMany(library => new[] { "runtime", "native" }.Where(kind => library.Value.TryGetProperty(kind, out _)).SelectMany(kind => library.Value.GetProperty(kind).EnumerateObject()))
            .Select(file => Path.GetFileName(file.Name)).Where(name => !name.Equals("createdump.exe", StringComparison.OrdinalIgnoreCase))
            .Concat(["PairlyRemote.exe", "PairlyRemote.dll", "PairlyRemote.deps.json", "PairlyRemote.runtimeconfig.json"])
            .Distinct(StringComparer.OrdinalIgnoreCase).ToArray();
    }

    private static bool IsInstalled
    {
        get { using var key = Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Services\" + Service); return key is not null; }
    }

    public static void Install()
    {
        try
        {
            if (IsInstalled) Run("net.exe", 2, "stop", Service);
            Directory.CreateDirectory(Folder);
            var from = Path.TrimEndingDirectorySeparator(AppContext.BaseDirectory);
            if (!string.Equals(from, Folder, StringComparison.OrdinalIgnoreCase))
            {
                var files = Needed(from);
                CloseWindows();
                foreach (var old in Directory.GetFiles(Folder))
                    if (!files.Contains(Path.GetFileName(old), StringComparer.OrdinalIgnoreCase) && !Path.GetFileName(old).StartsWith("PairlyUnlock-", StringComparison.Ordinal)) Remove(old);
                foreach (var file in files) Copy(Path.Combine(from, file), Path.Combine(Folder, file));
            }

            Store.Prepare();

            // The path in quotes, or Windows would try "C:\Program.exe" first.
            var command = $"\"{Program}\" service";
            if (IsInstalled) Run("sc.exe", 0, "config", Service, "binPath=", command, "start=", "auto");
            else Run("sc.exe", 0, "create", Service, "binPath=", command, "start=", "auto", "DisplayName=", "Pairly Remote");
            Run("sc.exe", 0, "description", Service, "Lets your paired phone unlock and control this PC, restart it and turn it off.");
            Run("sc.exe", 0, "failure", Service, "reset=", "86400", "actions=", "restart/5000/restart/30000/restart/60000");
            RemoveRule();
            Run("netsh.exe", 0, "advfirewall", "firewall", "add", "rule", $"name={Rule}", "dir=in", "action=allow", "protocol=TCP", $"localport={Store.Port}",
                $"program={Program}", "profile=any", "remoteip=10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10,fc00::/7,fe80::/10");
            Run("sc.exe", 0, "start", Service);
            // Last: it only ever talks to the service, and the sign-in screen stays untouched if anything above fails.
            RegisterAddOn();
            using var listed = Registry.LocalMachine.CreateSubKey(Listed);
            listed.SetValue("DisplayName", "Pairly Remote");
            listed.SetValue("Publisher", "Pairly");
            listed.SetValue("DisplayVersion", Version);
            listed.SetValue("DisplayIcon", Program);
            listed.SetValue("InstallLocation", Folder);
            listed.SetValue("UninstallString", $"\"{Program}\" uninstall");
            listed.SetValue("NoModify", 1);
            listed.SetValue("NoRepair", 1);
        }
        catch
        {
            Uninstall(keepPhones: true);
            throw;
        }
    }

    public static void Uninstall(bool keepPhones = false)
    {
        // The sign-in screen first, so that a half-done removal can't leave it behind.
        Registry.LocalMachine.DeleteSubKeyTree(Providers, throwOnMissingSubKey: false);
        Registry.LocalMachine.DeleteSubKeyTree(Class, throwOnMissingSubKey: false);
        if (IsInstalled)
        {
            Run("net.exe", 2, "stop", Service);
            Run("sc.exe", 0, "delete", Service);
        }

        RemoveRule();
        Registry.LocalMachine.DeleteSubKeyTree(Listed, throwOnMissingSubKey: false);
        Registry.LocalMachine.DeleteSubKeyTree(@"SYSTEM\CurrentControlSet\Services\EventLog\Application\Pairly Remote", throwOnMissingSubKey: false);
        if (!keepPhones && Directory.Exists(Store.Folder)) Directory.Delete(Store.Folder, recursive: true);
        CloseWindows();
        foreach (var file in Directory.Exists(Folder) ? Directory.GetFiles(Folder) : [])
            if (!string.Equals(file, Environment.ProcessPath, StringComparison.OrdinalIgnoreCase)) Remove(file);
        if (!Directory.Exists(Folder)) return;
        if (Directory.GetFileSystemEntries(Folder).Length == 0) Directory.Delete(Folder);
        else if (string.Equals(Path.GetDirectoryName(Environment.ProcessPath), Folder, StringComparison.OrdinalIgnoreCase))
            // This very file can only go once it has ended.
            Process.Start(new ProcessStartInfo(Tool("cmd.exe"), $"/d /c ping -n 4 127.0.0.1 >nul & rmdir /s /q \"{Folder}\"") { CreateNoWindow = true, UseShellExecute = false, WorkingDirectory = Environment.SystemDirectory })?.Dispose();
    }

    /// <summary>The file is named after its content: a sign-in screen that is open right now keeps the old one in use.</summary>
    private static void RegisterAddOn()
    {
        var path = Path.Combine(Folder, $"PairlyUnlock-{Convert.ToHexString(SHA256.HashData(Carried("PairlyUnlock.dll")), 0, 4)}.dll");
        Put("PairlyUnlock.dll", path);
        using (var server = Registry.LocalMachine.CreateSubKey(Class + @"\InprocServer32"))
        {
            server.SetValue("", path);
            server.SetValue("ThreadingModel", "Both");
        }

        using (var provider = Registry.LocalMachine.CreateSubKey(Providers)) provider.SetValue("", "Pairly Unlock");
        foreach (var old in Directory.GetFiles(Folder, "PairlyUnlock-*.dll"))
            if (!string.Equals(old, path, StringComparison.OrdinalIgnoreCase)) Remove(old);
    }

    private static byte[] Carried(string name)
    {
        using var source = typeof(Installer).Assembly.GetManifestResourceStream(name) ?? throw new InvalidOperationException($"{name} is missing from this build.");
        var bytes = new byte[source.Length];
        source.ReadExactly(bytes);
        return bytes;
    }

    private static void Put(string name, string path)
    {
        var bytes = Carried(name);
        if (!File.Exists(path) || !File.ReadAllBytes(path).AsSpan().SequenceEqual(bytes)) File.WriteAllBytes(path, bytes);
    }

    private static void Copy(string from, string to)
    {
        // The service needs a moment to let go of its file.
        for (var i = 0; ; i++)
        {
            try { File.Copy(from, to, overwrite: true); return; }
            catch (IOException) when (i < 20) { Thread.Sleep(500); }
        }
    }

    private static void Remove(string file)
    {
        try { File.Delete(file); } catch (Exception ex) when (ex is IOException or UnauthorizedAccessException) { /* in use until the next start; no longer registered */ }
    }

    /// <summary>A setup window that is still open keeps the old files in use.</summary>
    private static void CloseWindows()
    {
        foreach (var process in Process.GetProcessesByName("PairlyRemote"))
        {
            using (process)
            {
                try
                {
                    if (process.Id == Environment.ProcessId || !string.Equals(process.MainModule?.FileName, Program, StringComparison.OrdinalIgnoreCase)) continue;
                    process.Kill();
                    process.WaitForExit(5000);
                }
                catch (Exception ex) when (ex is InvalidOperationException or System.ComponentModel.Win32Exception) { /* already gone */ }
            }
        }
    }

    private static void RemoveRule() => Run("netsh.exe", 1, "advfirewall", "firewall", "delete", "rule", $"name={Rule}");

    private static string Tool(string name) => Path.Combine(Environment.SystemDirectory, name);

    /// <summary><paramref name="alsoFine"/> is an exit code that means there was nothing to do.</summary>
    private static void Run(string tool, int alsoFine, params string[] arguments)
    {
        var start = new ProcessStartInfo(Tool(tool)) { CreateNoWindow = true, UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        using var process = Process.Start(start)!;
        var said = process.StandardOutput.ReadToEndAsync();
        var problem = process.StandardError.ReadToEndAsync();
        process.WaitForExit();
        if (process.ExitCode != 0 && process.ExitCode != alsoFine) throw new InvalidOperationException($"{tool} {arguments[0]}: {(said.Result + problem.Result).Trim()} ({process.ExitCode})");
    }
}
