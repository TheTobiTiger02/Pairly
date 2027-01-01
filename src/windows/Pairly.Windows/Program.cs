using Velopack;

namespace Pairly.Windows;

public static class Program
{
    [STAThread]
    public static void Main(string[] args)
    {
        if (args is [Continuity.Streaming.AwayCover.Argument])
        {
            Continuity.Streaming.AwayCover.Run(Console.In, Console.Out);
            return;
        }

        // Must run first: handles Velopack install/uninstall/update hooks (which exit early) and
        // applies an update downloaded during the previous run. A no-op for the Store package
        // and development builds.
        VelopackApp.Build()
            // Left behind, the service would go on answering phones. Windows asks for permission.
            .OnBeforeUninstallFastCallback(_ => { DocumentMenu.Remove(); RemoteHelper.RemoveAsync(); })
            .Run();

        var app = new App();
        app.InitializeComponent();
        app.Run();
    }
}
