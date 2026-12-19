using Pairly.Server.Streaming;
using System.Collections.Concurrent;
using System.Runtime.InteropServices;
using Pairly.Continuity.MediaEngine;
using Pairly.Continuity.MediaEngine.Playback;
using Pairly.Continuity.Protocol;

namespace Pairly.Continuity.Streaming;

/// <summary>
/// Phones' and tablets' sound on this PC's speakers, without showing their screens: played while a
/// device says it sends (<see cref="MessageTypes.DeviceSound"/>). A mirrored phone's sound comes
/// with its window instead; the device ends this before it starts showing its screen.
/// </summary>
public sealed class DeviceSound : IDisposable
{
    private readonly ContinuityHost _host;
    private readonly ConcurrentDictionary<string, Player> _players = new(StringComparer.Ordinal);

    public event Action<string, bool>? Changed;

    public void SetVolume(string deviceId, float volume)
    {
        if (_players.TryGetValue(deviceId, out var player)) player.SetVolume(volume);
    }

    internal DeviceSound(ContinuityHost host)
    {
        _host = host;
        host.MessageReceived += OnMessageAsync;
        host.MediaChannels.RecordReceived += OnRecord;
        host.MediaChannels.ChannelChanged += (deviceId, open) =>
        {
            if (!open)
            {
                Stop(deviceId);
            }
        };
    }

    /// <summary>Whether <paramref name="deviceId"/>'s sound plays here now.</summary>
    public bool IsPlaying(string deviceId) => _players.ContainsKey(deviceId);

    private Task OnMessageAsync(string deviceId, Envelope envelope)
    {
        if (envelope.Type == MessageTypes.DeviceSound && envelope.Read<DeviceSoundPayload>() is { } sound)
        {
            if (sound.On)
            {
                if (_players.TryAdd(deviceId, new Player())) Changed?.Invoke(deviceId, true);
                _host.Diagnostics.Record(DiagnosticsCategory.Media, "device.sound.on", deviceId: deviceId);
            }
            else
            {
                Stop(deviceId);
            }
        }

        return Task.CompletedTask;
    }

    private void OnRecord(string deviceId, StreamRecordHeader header, byte[] payload)
    {
        if (header.Channel != StreamChannel.Audio || !_players.TryGetValue(deviceId, out var player))
        {
            return;
        }

        try
        {
            player.Play(header, payload);
        }
        catch (Exception ex) when (ex is InvalidOperationException or ArgumentException or COMException)
        {
            _host.Diagnostics.Record(DiagnosticsCategory.Media, "device.sound.failed", ex.Message, deviceId, DiagnosticsSeverity.Warning);
            Stop(deviceId);
        }
    }

    private void Stop(string deviceId)
    {
        if (_players.TryRemove(deviceId, out var player))
        {
            player.Dispose();
            Changed?.Invoke(deviceId, false);
            _host.Diagnostics.Record(DiagnosticsCategory.Media, "device.sound.off", deviceId: deviceId);
        }
    }

    public void Dispose()
    {
        foreach (var deviceId in _players.Keys)
        {
            Stop(deviceId);
        }
    }

    private sealed class Player : IDisposable
    {
        private readonly object _gate = new();
        private AudioStreamPlayer? _speakers;
        private OpusAudioDecoder? _opus;
        private bool _disposed;
        private float _volume = 1;

        public void SetVolume(float volume)
        {
            lock (_gate)
            {
                _volume = Math.Clamp(volume, 0, 1);
                _speakers?.SetVolume(_volume);
            }
        }

        public void Play(StreamRecordHeader header, byte[] payload)
        {
            lock (_gate)
            {
                if (_disposed)
                {
                    return;
                }

                // A device that knows this PC plays Opus sends that away from home; otherwise PCM.
                var pcm = header.Flags.HasFlag(StreamRecordFlags.Opus) ? (_opus ??= new OpusAudioDecoder()).Decode(payload) : payload;
                if (_speakers == null)
                {
                    _speakers = new AudioStreamPlayer();
                    _speakers.SetVolume(_volume);
                }
                _speakers.Submit(pcm);
            }
        }

        public void Dispose()
        {
            lock (_gate)
            {
                _disposed = true;
                _speakers?.Dispose();
                _opus?.Dispose();
            }
        }
    }
}
