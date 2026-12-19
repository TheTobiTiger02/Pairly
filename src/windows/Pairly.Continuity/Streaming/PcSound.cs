using Pairly.Server.Streaming;
using System.Diagnostics;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Streaming;

/// <summary>
/// The PC's sound on a phone or tablet instead of its speakers, for headphones: everything the PC
/// plays except Pairly itself, over the device's media channel (Opus away from home). The speakers
/// are muted meanwhile and put back as they were after; the capture is taken before the mute. One
/// device at a time. A window streamed to that device brings its own sound, so it ends this.
/// </summary>
public sealed class PcSound : IDisposable
{
    private readonly MediaChannelHub _channels;
    private readonly WindowStreamService _streams;
    private readonly DiagnosticsLog _diagnostics;
    private readonly object _gate = new();
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private AudioLoopback? _capture;
    private OpusAudioEncoder? _opus;
    private bool? _mutedBefore;

    internal PcSound(MediaChannelHub channels, WindowStreamService streams, DiagnosticsLog diagnostics)
    {
        _channels = channels;
        _streams = streams;
        _diagnostics = diagnostics;
        channels.ChannelChanged += (deviceId, open) =>
        {
            if (!open)
            {
                Stop(deviceId);
            }
        };
        streams.SessionChanged += (deviceId, _, started) =>
        {
            if (started)
            {
                Stop(deviceId);
            }
        };
    }

    /// <summary>The device the PC's sound goes to, if any.</summary>
    public string? DeviceId { get; private set; }

    /// <summary>Sends the PC's sound to <paramref name="deviceId"/>; false when it can't (a window is streamed there, or capture failed).</summary>
    public bool Start(string deviceId, bool both = false)
    {
        lock (_gate)
        {
            if (DeviceId == deviceId)
            {
                return true;
            }

            StopLocked();
            if (_streams.IsStreamingTo(deviceId))
            {
                return false;
            }

            try
            {
                var opus = _streams.SendsOpus(deviceId) ? new OpusAudioEncoder() : null;
                var capture = AudioLoopback.AllExcept(Environment.ProcessId);
                capture.Captured += (pcm, count) =>
                {
                    var at = (long)_clock.Elapsed.TotalMicroseconds;
                    if (opus is null)
                    {
                        _channels.Send(deviceId, StreamChannel.Audio, StreamRecordFlags.None, at, pcm[..count]);
                    }
                    else
                    {
                        opus.Encode(pcm.AsSpan(0, count), packet => _channels.Send(deviceId, StreamChannel.Audio, StreamRecordFlags.Opus, at, packet));
                    }
                };
                capture.Start();
                _capture = capture;
                _opus = opus;
            }
            catch (Exception ex)
            {
                _diagnostics.Record(DiagnosticsCategory.Media, "pc.sound.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
                return false;
            }

            DeviceId = deviceId;
            _mutedBefore = null;
            if (!both && AppVolume.Muted() == false)
            {
                _mutedBefore = false;
                AppVolume.SetMuted(true);
            }
            _diagnostics.Record(DiagnosticsCategory.Media, "pc.sound.on", _opus is null ? "pcm" : "opus", deviceId);
            return true;
        }
    }

    /// <summary>Back to the speakers; for one device only when given.</summary>
    public void Stop(string? deviceId = null)
    {
        lock (_gate)
        {
            if (DeviceId is not null && (deviceId is null || deviceId == DeviceId))
            {
                StopLocked();
            }
        }
    }

    private void StopLocked()
    {
        if (DeviceId is null)
        {
            return;
        }

        _capture?.Dispose();
        _opus?.Dispose();
        _capture = null;
        _opus = null;
        if (_mutedBefore == false && AppVolume.Muted() == true) AppVolume.SetMuted(false);
        _diagnostics.Record(DiagnosticsCategory.Media, "pc.sound.off", deviceId: DeviceId);
        DeviceId = null;
    }

    public void Dispose() => Stop();
}
