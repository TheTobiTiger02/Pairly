using System.Security.Cryptography;
using System.Text;

namespace Pairly.Continuity;

internal sealed class InternetDiscovery : IDisposable
{
    private readonly CancellationTokenSource _stop = new();
    public Uri? Endpoint { get; }

    public InternetDiscovery(ContinuityHost host)
    {
        if (!Uri.TryCreate(Environment.GetEnvironmentVariable("PAIRLY_COORDINATOR"), UriKind.Absolute, out var uri)
            || uri.Scheme != "https" || uri.UserInfo.Length != 0) return;
        Endpoint = new Uri(uri, "/v1/address");
        _ = Publish(host, _stop.Token);
    }

    private async Task Publish(ContinuityHost host, CancellationToken stop)
    {
        using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(5) };
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(40));
        try
        {
            do
            {
                foreach (var device in host.Devices.GetDevices())
                {
                    if (!host.Allows(device.DeviceId, Access.Discovery)) continue;
                    using var request = new HttpRequestMessage(HttpMethod.Put, Endpoint);
                    request.Headers.Add("Pairly-Key", Convert.ToHexString(SHA256.HashData(
                        Encoding.UTF8.GetBytes("Pairly discovery v1/" + device.TrustKey))));
                    try
                    {
                        using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, stop);
                        response.EnsureSuccessStatusCode();
                    }
                    catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException && !stop.IsCancellationRequested)
                    {
                        host.Diagnostics.Record(DiagnosticsCategory.Stream, "discovery.unavailable", ex.GetType().Name, device.DeviceId);
                    }
                }
            } while (await timer.WaitForNextTickAsync(stop));
        }
        catch (OperationCanceledException) when (stop.IsCancellationRequested) { }
    }

    public void Dispose() => _stop.Cancel();
}
