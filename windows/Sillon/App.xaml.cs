using System.Windows;

namespace Sillon;

public partial class App : Application
{
    public static Settings Settings { get; private set; } = new();
    public static Api Api { get; private set; } = null!;
    public static Player Player { get; private set; } = null!;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        Settings = Settings.Load();
        Api = new Api(Settings);
        Look.Apply(Settings.Theme);
        DispatcherUnhandledException += (_, ex) =>
        {
            MessageBox.Show(ex.Exception.Message, "Sillon", MessageBoxButton.OK, MessageBoxImage.Warning);
            ex.Handled = true;
        };
        if (Settings.IsSignedIn) StartMain();
        else
        {
            var login = new LoginWindow();
            MainWindow = login;
            login.Show();
        }
    }

    public static void StartMain()
    {
        Player = new Player(Api, Settings);
        LocalCache.Trim();
        var w = new MainWindow();
        var old = Current.MainWindow;
        Current.MainWindow = w;
        w.Show();
        if (old != null && old != w) old.Close();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        try { Player?.Save(); Player?.Engine.Dispose(); } catch { }
        base.OnExit(e);
    }
}
