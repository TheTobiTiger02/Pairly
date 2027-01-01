using System.IO;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Pairly.Windows;

internal static class DashboardActivation
{
    private const byte Show = 1, Send = 2;
    private const int MaxPath = 128 * 1024;

    // Transfer foreground permission from the process launched by the user's click before notifying
    // the existing window. The one thing that crosses the pipe besides "show" is the path of a PDF
    // from the right-click menu; the window checks it again and says what it sends where.
    public static void Request(string name, string? document = null)
    {
        try
        {
            using var client = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.CurrentUserOnly);
            client.Connect(2500);
            if (GetNamedPipeServerProcessId(client.SafePipeHandle, out var pid))
                AllowSetForegroundWindow(pid);
            if (document is null) { client.WriteByte(Show); return; }
            var path = Encoding.UTF8.GetBytes(document);
            client.Write([Send, .. BitConverter.GetBytes(path.Length), .. path]);
            client.Flush();
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or UnauthorizedAccessException)
        {
            System.Diagnostics.Debug.WriteLine(ex);
        }
    }

    public static async Task ListenAsync(string name, Action activate, Action<string> send, CancellationToken stopping)
    {
        try
        {
            using var server = new NamedPipeServerStream(name, PipeDirection.In, 1, PipeTransmissionMode.Byte,
                PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
            var command = new byte[1];
            while (!stopping.IsCancellationRequested)
            {
                await server.WaitForConnectionAsync(stopping).ConfigureAwait(false);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stopping);
                timeout.CancelAfter(TimeSpan.FromSeconds(2));
                try
                {
                    if (await server.ReadAsync(command, timeout.Token).ConfigureAwait(false) != 1) continue;
                    if (command[0] == Show) activate();
                    else if (command[0] == Send && await ReadPathAsync(server, timeout.Token).ConfigureAwait(false) is { } path) send(path);
                }
                catch (OperationCanceledException) when (!stopping.IsCancellationRequested) { }
                catch (IOException) { /* Launcher exited early. */ }
                finally { server.Disconnect(); }
            }
        }
        catch (OperationCanceledException) when (stopping.IsCancellationRequested) { }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            System.Diagnostics.Debug.WriteLine(ex);
        }
    }

    private static async Task<string?> ReadPathAsync(Stream pipe, CancellationToken stopping)
    {
        var size = new byte[4];
        await pipe.ReadExactlyAsync(size, stopping).ConfigureAwait(false);
        var length = BitConverter.ToInt32(size);
        if (length is <= 0 or > MaxPath) return null;
        var path = new byte[length];
        await pipe.ReadExactlyAsync(path, stopping).ConfigureAwait(false);
        return Document(Encoding.UTF8.GetString(path));
    }

    /// <summary>The full path of an existing PDF, or null for anything else.</summary>
    public static string? Document(string path)
    {
        try
        {
            return Path.IsPathFullyQualified(path) && !path.StartsWith(@"\\.\", StringComparison.Ordinal) && Path.GetExtension(path).Equals(".pdf", StringComparison.OrdinalIgnoreCase)
                && File.Exists(path) ? Path.GetFullPath(path) : null;
        }
        catch (Exception ex) when (ex is ArgumentException or NotSupportedException or IOException) { return null; }
    }

    [DllImport("kernel32.dll")]
    private static extern bool GetNamedPipeServerProcessId(SafePipeHandle pipe, out uint pid);

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(uint pid);
}
