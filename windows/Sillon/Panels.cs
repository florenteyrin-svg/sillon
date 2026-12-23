using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using static Sillon.Ui;

namespace Sillon;

/// <summary>Synced lyrics: the line sung bright and kept in view, a click on a line goes there.</summary>
public class LyricsPanel : ContentControl
{
    readonly Player player;
    readonly StackPanel lines = new() { Margin = new Thickness(20, 20, 20, 120) };
    readonly ScrollViewer scroll;
    readonly Brush ink;
    Lyrics? lyrics;
    string? songId;
    int current = -2;

    public LyricsPanel(Player player, Brush? ink = null)
    {
        this.player = player;
        this.ink = ink ?? Text;
        scroll = Scroll(lines);
        Content = scroll;
        Update();
    }

    public async void Update()
    {
        var t = player.Current;
        if (t?.Id != songId)
        {
            songId = t?.Id;
            lyrics = null;
            current = -2;
            lines.Children.Clear();
            if (t == null) return;
            if (t.IsCatalog) { lines.Children.Add(T("Paroles disponibles une fois le titre dans ta bibliothèque", 15, ink, wrap: true)); return; }
            try { lyrics = await App.Api.Lyrics(t.Id); } catch { lyrics = new Lyrics(); }
            if (songId != t.Id) return;
            if (lyrics.Line.Count == 0) { lines.Children.Add(T("Pas de paroles pour ce titre", 15, ink)); return; }
            foreach (var l in lyrics.Line)
            {
                var tb = T(string.IsNullOrEmpty(l.Value) ? "♪" : l.Value, lyrics.Synced ? 22 : 16, ink, FontWeights.Bold, wrap: true);
                tb.Margin = new Thickness(0, lyrics.Synced ? 8 : 3, 0, lyrics.Synced ? 8 : 3);
                if (lyrics.Synced && l.Start != null)
                {
                    var start = l.Start.Value;
                    tb.Cursor = System.Windows.Input.Cursors.Hand;
                    tb.MouseLeftButtonUp += (_, _) => player.Seek(TimeSpan.FromMilliseconds(start));
                }
                lines.Children.Add(tb);
            }
        }
        if (lyrics == null || !lyrics.Synced || lyrics.Line.Count == 0) return;
        var now = player.Engine.Position.TotalMilliseconds + 150;
        var idx = lyrics.Line.FindLastIndex(l => (l.Start ?? long.MaxValue) <= now);
        if (idx == current) return;
        current = idx;
        for (var i = 0; i < lines.Children.Count && i < lyrics.Line.Count; i++)
            ((TextBlock)lines.Children[i]).Opacity = i == idx ? 1 : i < idx ? 0.3 : 0.45;
        if (idx >= 0 && idx < lines.Children.Count)
        {
            try
            {
                var el = (FrameworkElement)lines.Children[idx];
                var y = el.TransformToAncestor(lines).Transform(new Point(0, 0)).Y;
                scroll.ScrollToVerticalOffset(Math.Max(0, y - scroll.ViewportHeight / 3));
            }
            catch { } // not laid out yet
        }
    }
}

/// <summary>"À suivre": the queue, a click jumps to a song.</summary>
public class QueuePanel : ContentControl
{
    public QueuePanel(Player player)
    {
        var sp = new StackPanel { Margin = new Thickness(14) };
        void Fill()
        {
            sp.Children.Clear();
            sp.Children.Add(H("À suivre", 20));
            for (var i = Math.Max(player.Index, 0); i < player.Queue.Count && i < player.Index + 200; i++)
            {
                var idx = i;
                var t = player.Queue[i];
                var info = new StackPanel { Margin = new Thickness(10, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
                info.Children.Add(T(t.Title, 13, i == player.Index ? Accent : QualityBrush(t.Quality), FontWeights.Medium));
                info.Children.Add(T(t.Artist, 12, Dim));
                var row = Clickable(Columns((Img(App.Api.ArtFor(t, 100), 36, 4), Auto), (info, Star)), () => player.SkipTo(idx), 6, new Thickness(6, 4, 6, 4));
                row.ContextMenu = Pages.TrackMenu(t);
                sp.Children.Add(row);
            }
        }
        Fill();
        Action onChange = () => Dispatcher.Invoke(Fill);
        player.Changed += onChange;
        Unloaded += (_, _) => player.Changed -= onChange;
        Content = Scroll(sp);
    }
}

/// <summary>
/// "Appareils": the other Sillon apps open now (the phone...) with what they play, to drive them, take their
/// music over here or send this one there; then the Music Assistant players.
/// </summary>
public class DevicesPanel : ContentControl
{
    readonly Player player;
    readonly MainWindow main;
    readonly StackPanel sillon = new();
    readonly StackPanel ma = new();
    readonly System.Windows.Threading.DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(3) };

    public DevicesPanel(Player player, MainWindow main)
    {
        this.player = player;
        this.main = main;
        var sp = new StackPanel { Margin = new Thickness(14) };
        sp.Children.Add(H("Appareils", 20));
        sp.Children.Add(sillon);
        var maTitle = T("Music Assistant", 16, Text, FontWeights.SemiBold);
        maTitle.Margin = new Thickness(0, 18, 0, 6);
        sp.Children.Add(maTitle);
        sp.Children.Add(ma);
        Content = Scroll(sp);
        timer.Tick += async (_, _) => await LoadDevices();
        Loaded += async (_, _) => { timer.Start(); await LoadDevices(); await LoadMa(); };
        Unloaded += (_, _) => timer.Stop();
    }

    async Task LoadDevices()
    {
        List<DeviceInfo> list;
        try { list = (await App.Api.Devices()).Where(d => d.Id != App.Settings.DeviceId).ToList(); }
        catch { return; }
        sillon.Children.Clear();
        if (list.Count == 0) sillon.Children.Add(T("Aucun autre appareil Sillon ouvert", 13, Dim, wrap: true));
        foreach (var d in list) sillon.Children.Add(DeviceCard(d));
    }

    UIElement DeviceCard(DeviceInfo d)
    {
        var st = d.State;
        var sp = new StackPanel();
        var name = new StackPanel { Orientation = Orientation.Horizontal };
        name.Children.Add(Icon(d.Kind == "windows" ? GPc : GPhone, 16));
        var n = T(string.IsNullOrEmpty(d.Name) ? "Appareil Sillon" : d.Name, 14, Text, FontWeights.SemiBold);
        n.Margin = new Thickness(10, 0, 0, 0);
        name.Children.Add(n);
        sp.Children.Add(name);
        sp.Children.Add(T(st?.Track == null ? "Rien en lecture" : $"{(st.IsPlaying ? "▶" : "❚❚")} {st.Track.Title} · {st.Track.Artist}", 12, Dim));
        var actions = new WrapPanel { Margin = new Thickness(0, 6, 0, 0) };
        async void Send(DeviceCommand c, string? done = null)
        {
            try { await App.Api.SendCommand(d.Id, c); if (done != null) main.Toast(done); await LoadDevices(); }
            catch (Exception e) { main.Toast($"{d.Name} : {e.Message}"); }
        }
        if (st?.Track != null)
        {
            actions.Children.Add(IconBtn(GPrev, () => Send(new DeviceCommand { Action = "previous" }), "Précédent", 14));
            actions.Children.Add(IconBtn(st.IsPlaying ? GPause : GPlay, () => Send(new DeviceCommand { Action = st.IsPlaying ? "pause" : "play" }), "Lecture / pause", 14));
            actions.Children.Add(IconBtn(GNext, () => Send(new DeviceCommand { Action = "next" }), "Suivant", 14));
        }
        if (st != null && st.Queue.Count > 0)
            actions.Children.Add(Btn(T("Écouter ici", 13, Accent, FontWeights.SemiBold), () =>
            {
                // Same queue, same song, same moment here; the other one stops
                var pos = st.PositionMs + (st.IsPlaying ? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - st.At : 0);
                player.PlayAt(st.Queue, st.Index, TimeSpan.FromMilliseconds(Math.Max(pos, 0)));
                Send(new DeviceCommand { Action = "pause" });
            }));
        if (player.Queue.Count > 0)
            actions.Children.Add(Btn(T("Y envoyer", 13, Accent, FontWeights.SemiBold), () =>
            {
                var from = Math.Max(player.Index - 50, 0);
                Send(new DeviceCommand
                {
                    Action = "load", Queue = player.Queue.Skip(from).Take(300).ToList(), Index = player.Index - from,
                    PositionMs = (long)player.Engine.Position.TotalMilliseconds,
                }, "Lecture sur " + d.Name);
                player.Pause();
            }));
        sp.Children.Add(actions);
        return new Border { Background = Card, CornerRadius = new CornerRadius(12), Padding = new Thickness(12), Margin = new Thickness(0, 8, 0, 0), Child = sp };
    }

    async Task LoadMa()
    {
        ma.Children.Clear();
        ma.Children.Add(T("Recherche…", 13, Dim));
        try
        {
            var players = await MusicAssistant.Players(App.Settings);
            ma.Children.Clear();
            foreach (var p in players)
            {
                var sp = new StackPanel();
                sp.Children.Add(T(p.Name, 14, p.Available ? Text : Dim));
                var acts = new WrapPanel();
                acts.Children.Add(Btn(T("Y envoyer", 13, Accent, FontWeights.SemiBold), async () =>
                {
                    var ids = player.Queue.Skip(Math.Max(player.Index, 0)).Where(t => !t.IsCatalog).Select(t => t.Id).ToList();
                    if (ids.Count == 0) { main.Toast("Les titres Apple Music ne peuvent pas être envoyés"); return; }
                    try
                    {
                        await MusicAssistant.Play(App.Settings, p.Id, ids, (long)player.Engine.Position.TotalSeconds);
                        player.Pause();
                        main.Toast("Lecture sur " + p.Name);
                    }
                    catch (Exception e) { main.Toast("Music Assistant : " + e.Message); }
                }));
                acts.Children.Add(IconBtn(GPrev, () => _ = MusicAssistant.Command(App.Settings, p.Id, "previous"), "Précédent", 14));
                acts.Children.Add(IconBtn(GPlay, () => _ = MusicAssistant.Command(App.Settings, p.Id, "play_pause"), "Lecture / pause", 14));
                acts.Children.Add(IconBtn(GNext, () => _ = MusicAssistant.Command(App.Settings, p.Id, "next"), "Suivant", 14));
                sp.Children.Add(acts);
                ma.Children.Add(new Border { Background = Card, CornerRadius = new CornerRadius(12), Padding = new Thickness(12), Margin = new Thickness(0, 6, 0, 0), Child = sp });
            }
            if (players.Count == 0) ma.Children.Add(T("Aucune enceinte", 13, Dim));
        }
        catch (Exception e)
        {
            ma.Children.Clear();
            ma.Children.Add(T("Music Assistant injoignable : " + e.Message + " (adresse dans Réglages)", 13, Error, wrap: true));
        }
    }
}
