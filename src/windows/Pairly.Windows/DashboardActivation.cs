using System.IO;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Pairly.Windows;

internal static class DashboardActivation
{
    // Transfer foreground permission from the process launched by the user's click
    // before notifying the existing window. No paths or command lines cross the pipe.
    public static void Request(string name)
    {
        try
        {
            using var client = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.CurrentUserOnly);
            client.Connect(2500);
            if (GetNamedPipeServerProcessId(client.SafePipeHandle, out var pid))
                AllowSetForegroundWindow(pid);
            client.WriteByte(1);
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or UnauthorizedAccessException)
        {
            System.Diagnostics.Debug.WriteLine(ex);
        }
    }

    public static async Task ListenAsync(string name, Action activate, CancellationToken stopping)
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
                    if (await server.ReadAsync(command, timeout.Token).ConfigureAwait(false) == 1 && command[0] == 1)
                        activate();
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

    [DllImport("kernel32.dll")]
    private static extern bool GetNamedPipeServerProcessId(SafePipeHandle pipe, out uint pid);

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(uint pid);
}
