using System.Windows;

namespace Sillon;

/// <summary>
/// "Appareils": this PC tells the server what it plays (every 5 s while playing) and waits for commands from the
/// other Sillon apps (the phone can pause it, skip, or send its music here).
/// </summary>
public class DeviceLink(Api api, Settings settings, Player player, MainWindow main)
{
    readonly string name = Environment.MachineName;
    DateTime lastReport;

    public void Start()
    {
        _ = ReportLoop();
        _ = PollLoop();
    }

    async Task ReportLoop()
    {
        while (true)
        {
            Report();
            await Task.Delay(player.IsPlaying ? 5000 : 20000);
        }
    }

    public void Report()
    {
        if ((DateTime.Now - lastReport).TotalMilliseconds < 400) return;
        lastReport = DateTime.Now;
        var st = player.State();
        _ = Task.Run(async () => { try { await api.ReportState(settings.DeviceId, name, st); } catch { } });
    }

    async Task PollLoop()
    {
        while (true)
        {
            List<DeviceCommand> cmds;
            try { cmds = await Task.Run(() => api.PollCommands(settings.DeviceId, name)); }
            catch { await Task.Delay(5000); continue; }
            foreach (var c in cmds) Apply(c);
            if (cmds.Count > 0) { lastReport = DateTime.MinValue; Report(); }
        }
    }

    void Apply(DeviceCommand c)
    {
        switch (c.Action)
        {
            case "play": player.Play(); break;
            case "pause": player.Pause(); break;
            case "next": player.Next(); break;
            case "previous": player.Previous(); break;
            case "seek": player.Seek(TimeSpan.FromMilliseconds(c.PositionMs)); break;
            case "load":
                if (c.Queue.Count > 0)
                {
                    player.PlayAt(c.Queue, c.Index, TimeSpan.FromMilliseconds(c.PositionMs));
                    main.Toast("Musique reçue d'un autre appareil");
                }
                break;
        }
    }
}
