using Vortice.Direct3D11;
using Vortice.DXGI;

namespace Pairly.Continuity.MediaEngine;

/// <summary>A picture that keeps changing: a window, a monitor, or all of them.</summary>
public interface IPictureSource : IDisposable
{
    /// <summary>A new frame and its size. The texture is only valid during the callback.</summary>
    event Action<ID3D11Texture2D, int, int>? FrameArrived;

    /// <summary>What was shown is gone.</summary>
    event Action? Closed;

    /// <summary>A frame could not be read; the next one may work.</summary>
    event Action<Exception>? FrameFailed;

    void Start();
}

/// <summary>Every monitor in one picture, placed as they are in Windows' display settings. Gaps stay black.</summary>
public sealed class DesktopCapture : IPictureSource
{
    private static readonly TimeSpan Interval = TimeSpan.FromMilliseconds(15);

    private readonly Gpu _gpu;
    private readonly ID3D11Texture2D _whole;
    private readonly int _width, _height;
    private readonly List<WindowCapture> _parts = [];
    private readonly System.Diagnostics.Stopwatch _clock = System.Diagnostics.Stopwatch.StartNew();
    private readonly Timer _late;
    private readonly object _gate = new();
    private TimeSpan _last = TimeSpan.FromDays(-1);
    private bool _changed, _disposed;

    public DesktopCapture(Gpu gpu, IReadOnlyList<(IntPtr Monitor, int Left, int Top, int Width, int Height)> monitors)
    {
        _gpu = gpu;
        var (left, top, width, height) = Around(monitors.Select(item => (item.Left, item.Top, item.Width, item.Height)));
        (_width, _height) = (width, height);
        _whole = gpu.Device.CreateTexture2D(new Texture2DDescription
        {
            Width = (uint)width,
            Height = (uint)height,
            MipLevels = 1,
            ArraySize = 1,
            Format = Format.B8G8R8A8_UNorm,
            SampleDescription = new SampleDescription(1, 0),
            Usage = ResourceUsage.Default,
            BindFlags = BindFlags.RenderTarget | BindFlags.ShaderResource
        });
        _late = new Timer(_ => Show(late: true));
        foreach (var monitor in monitors)
        {
            var part = WindowCapture.ForMonitor(gpu, monitor.Monitor);
            var (x, y) = (monitor.Left - left, monitor.Top - top);
            part.FrameArrived += (texture, w, h) => Add(texture, x, y, Math.Min(w, monitor.Width), Math.Min(h, monitor.Height));
            part.FrameFailed += ex => FrameFailed?.Invoke(ex);
            part.Closed += () => Closed?.Invoke();
            _parts.Add(part);
        }
    }

    public event Action<ID3D11Texture2D, int, int>? FrameArrived;
    public event Action? Closed;
    public event Action<Exception>? FrameFailed;

    /// <summary>The smallest box around all of them.</summary>
    public static (int Left, int Top, int Width, int Height) Around(IEnumerable<(int Left, int Top, int Width, int Height)> boxes)
    {
        var all = boxes.ToArray();
        var (left, top) = (all.Min(box => box.Left), all.Min(box => box.Top));
        return (left, top, all.Max(box => box.Left + box.Width) - left, all.Max(box => box.Top + box.Height) - top);
    }

    public void Start() => _parts.ForEach(part => part.Start());

    private void Add(ID3D11Texture2D texture, int x, int y, int width, int height)
    {
        lock (_gate)
        {
            if (_disposed) return;
            lock (_gpu.ContextLock)
                _gpu.Context.CopySubresourceRegion(_whole, 0, (uint)x, (uint)y, 0, texture, 0, new Vortice.Mathematics.Box(0, 0, 0, width, height, 1));
            _changed = true;
        }

        Show(late: false);
    }

    /// <summary>Monitors change one after another. What comes too soon after the last picture is shown a moment later, not lost.</summary>
    private void Show(bool late)
    {
        lock (_gate)
        {
            if (_disposed || !_changed) return;
            if (!late && Interval - (_clock.Elapsed - _last) is { Ticks: > 0 } wait)
            {
                _late.Change(wait + TimeSpan.FromMilliseconds(1), Timeout.InfiniteTimeSpan);
                return;
            }

            _changed = false;
            _last = _clock.Elapsed;
            try { FrameArrived?.Invoke(_whole, _width, _height); }
            catch (Exception ex) { FrameFailed?.Invoke(ex); }
        }
    }

    public void Dispose()
    {
        foreach (var part in _parts) part.Dispose();
        _late.Dispose();
        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            _whole.Dispose();
        }
    }
}
