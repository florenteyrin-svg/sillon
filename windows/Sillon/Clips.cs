using System.Net;
using System.Net.Http;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using static Sillon.Ui;

namespace Sillon;

public class Clip
{
    public string Id { get; set; } = "";
    public string Artist { get; set; } = "";
    public string Title { get; set; } = "";
    public string Album { get; set; } = "";
}

public class ClipList { public List<Clip> Clips { get; set; } = new(); }

/// <summary>The music videos of « Mes Clips », by artist, like the phone's tab.</summary>
public static class ClipsPage
{
    static MainWindow Main => (MainWindow)Application.Current.MainWindow;

    public static async Task<UIElement> Build()
    {
        var clips = (await App.Api.Clips()).Clips;
        var list = Pages.VirtualList();
        var lastPer = 0;
        void Fill()
        {
            list.Items.Clear();
            list.Items.Add(Pages.ListHeader("Clips", clips.Count == 1 ? "1 clip" : $"{clips.Count} clips"));
            if (clips.Count == 0) list.Items.Add(new Border { Padding = new Thickness(32, 8, 32, 0), Child = T("Aucun clip pour l'instant. Les clips téléchargés apparaissent ici, rangés par artiste.", 14, Dim, wrap: true) });
            foreach (var artist in clips.GroupBy(c => c.Artist))
            {
                var all = artist.ToList();
                var name = H(artist.Key, 20);
                name.Margin = new Thickness(32, 18, 32, 8);
                list.Items.Add(name);
                for (var i = 0; i < all.Count; i += lastPer)
                {
                    var from = i;
                    list.Items.Add(new LazyRow(() =>
                    {
                        var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(26, 0, 0, 0) };
                        for (var k = from; k < Math.Min(from + lastPer, all.Count); k++) { var at = k; row.Children.Add(Tile(all[k], () => ClipWindow.Open(all, at))); }
                        return row;
                    }, 214));
                }
            }
        }
        list.SizeChanged += (_, _) =>
        {
            var per = Math.Max(1, (int)((list.ActualWidth - 60) / 280));
            if (per != lastPer) { lastPer = per; Fill(); }
        };
        return list;
    }

    static FrameworkElement Tile(Clip c, Action open)
    {
        var sp = new StackPanel { Width = 256 };
        var pic = new Image { Width = 256, Height = 144, Stretch = Stretch.UniformToFill };
        var r = Math.Min(Look.Current.Radius, 16);
        pic.Clip = new RectangleGeometry(new Rect(0, 0, 256, 144), r, r);
        SetSource(pic, App.Api.ClipThumbUrl(c.Id), 400);
        var g = new Grid { Height = 144 };
        g.Children.Add(new Border { Background = Look.Current.Track, CornerRadius = new CornerRadius(r) });
        g.Children.Add(pic);
        g.Children.Add(new Border { Width = 44, Height = 44, CornerRadius = new CornerRadius(22), Background = Hex("#99000000"), Child = Icon(GPlay, 18, Brushes.White), HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center });
        sp.Children.Add(g);
        var t = T(c.Title, 13, null, FontWeights.SemiBold); t.Margin = new Thickness(0, 6, 0, 0);
        sp.Children.Add(t);
        sp.Children.Add(T(c.Album.Length > 0 ? c.Album : c.Artist, 12, Dim));
        var b = Clickable(sp, open, 10, new Thickness(6));
        b.Margin = new Thickness(0, 0, 8, 8);
        return b;
    }
}

/// <summary>
/// Windows' video player refuses https addresses: it reads the clip from this PC, and the bytes are fetched from the
/// server as it asks for them. Only this PC can reach it, with a secret address.
/// </summary>
sealed class ClipRelay : IDisposable
{
    readonly HttpListener listener = new();
    readonly HttpClient http = new() { Timeout = Timeout.InfiniteTimeSpan };
    readonly string root;
    readonly List<Clip> clips;

    public ClipRelay(List<Clip> clips)
    {
        this.clips = clips;
        var probe = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        var port = ((IPEndPoint)probe.LocalEndpoint).Port;
        probe.Stop();
        root = $"http://localhost:{port}/{Guid.NewGuid():N}/";
        listener.Prefixes.Add(root);
        listener.Start();
        _ = Accept();
    }

    public Uri For(int index) => new($"{root}{index}.mp4");

    async Task Accept()
    {
        while (listener.IsListening)
        {
            HttpListenerContext c;
            try { c = await listener.GetContextAsync(); } catch { return; }
            _ = Task.Run(() => Serve(c));
        }
    }

    async Task Serve(HttpListenerContext c)
    {
        try
        {
            if (!int.TryParse(System.IO.Path.GetFileNameWithoutExtension(c.Request.Url!.LocalPath), out var i) || i < 0 || i >= clips.Count) { c.Response.StatusCode = 404; c.Response.Close(); return; }
            var head = c.Request.HttpMethod == "HEAD";
            using var req = new HttpRequestMessage(head ? HttpMethod.Head : HttpMethod.Get, App.Api.ClipVideoUrl(clips[i].Id));
            if (c.Request.Headers["Range"] is { } range) req.Headers.TryAddWithoutValidation("Range", range);
            using var res = await http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
            c.Response.StatusCode = (int)res.StatusCode;
            c.Response.ContentType = "video/mp4";
            c.Response.AddHeader("Accept-Ranges", "bytes");
            if (res.Content.Headers.ContentRange is { } cr) c.Response.AddHeader("Content-Range", cr.ToString());
            if (!head && res.Content.Headers.ContentLength is { } n) c.Response.ContentLength64 = n;
            if (!head) await res.Content.CopyToAsync(c.Response.OutputStream);
            c.Response.Close();
        }
        catch { try { c.Response.Abort(); } catch { } } // the player moved elsewhere in the clip
    }

    public void Dispose() { try { listener.Close(); } catch { } http.Dispose(); }
}

/// <summary>Plays the clips of an artist one after the other; the music pauses and resumes after.</summary>
public sealed class ClipWindow : Window
{
    readonly List<Clip> clips;
    readonly ClipRelay relay;
    readonly MediaElement video = new() { LoadedBehavior = MediaState.Manual, UnloadedBehavior = MediaState.Close, Stretch = Stretch.Uniform };
    readonly TextBlock title = T("", 16, Brushes.White, FontWeights.SemiBold), note = T("", 14, Brushes.White, wrap: true), time = T("", 12, Brushes.White);
    readonly TextBlock play = Icon(GPause, 20, Brushes.White);
    readonly Slider seek = new() { Minimum = 0, Maximum = 1 };
    readonly Border bar;
    readonly Button elsewhere;
    readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(300) };
    readonly bool resume;
    int index;
    bool playing, dragging;
    DateTime moved = DateTime.Now;

    public static void Open(List<Clip> clips, int index)
    {
        try { new ClipWindow(clips, index).Show(); }
        catch (Exception e) { ((MainWindow)Application.Current.MainWindow).Toast("Clip impossible à lire : " + e.Message); }
    }

    ClipWindow(List<Clip> clips, int index)
    {
        this.clips = clips; this.index = index;
        relay = new ClipRelay(clips);
        resume = App.Player.IsPlaying;
        if (resume) App.Player.Pause();
        Width = 1120; Height = 680; MinWidth = 480; MinHeight = 320;
        Background = Brushes.Black;
        TitleBar.Colour(this, Background);
        Owner = Application.Current.MainWindow;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Resources["FillB"] = Brushes.White; Resources["TrackB"] = Hex("#40FFFFFF");
        video.Volume = Math.Clamp(App.Settings.Volume, 0f, 1f);

        var volume = new Slider { Minimum = 0, Maximum = 1, Width = 90, Value = video.Volume, VerticalAlignment = VerticalAlignment.Center };
        volume.ValueChanged += (_, e) => video.Volume = e.NewValue;
        var row = Columns((IconBtn(GPrev, () => Go(-1), "Précédent", 18, Brushes.White), Auto), (Btn(play, Toggle, "Lecture / pause (Espace)", 10), Auto),
            (IconBtn(GNext, () => Go(1), "Suivant", 18, Brushes.White), Auto), (seek, Star), (time, Auto), (volume, Auto), (IconBtn(GExpand, ToggleScreen, "Plein écran (F11)", 16, Brushes.White), Auto));
        seek.VerticalAlignment = time.VerticalAlignment = VerticalAlignment.Center;
        seek.Margin = new Thickness(12, 0, 12, 0); time.Margin = new Thickness(0, 0, 14, 0);
        var sp = new StackPanel { Margin = new Thickness(20, 12, 20, 12) };
        sp.Children.Add(title); sp.Children.Add(row);
        bar = new Border { Background = Hex("#B3000000"), VerticalAlignment = VerticalAlignment.Bottom, Child = sp };
        note.TextAlignment = TextAlignment.Center;
        // The browser reads more kinds of video than Windows' own player
        elsewhere = Pill("L'ouvrir dans le navigateur", () => { try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(relay.For(this.index).ToString()) { UseShellExecute = true }); } catch { } }, true);
        elsewhere.HorizontalAlignment = HorizontalAlignment.Center; elsewhere.Margin = new Thickness(0, 16, 0, 0); elsewhere.Visibility = Visibility.Collapsed;
        var middle = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, MaxWidth = 520 };
        middle.Children.Add(note); middle.Children.Add(elsewhere);
        var g = new Grid { Background = Brushes.Black };
        g.Children.Add(video); g.Children.Add(middle); g.Children.Add(bar);
        Content = g;

        seek.AddHandler(Thumb.DragStartedEvent, new DragStartedEventHandler((_, _) => dragging = true));
        seek.AddHandler(Thumb.DragCompletedEvent, new DragCompletedEventHandler((_, _) => { dragging = false; video.Position = TimeSpan.FromSeconds(seek.Value); }));
        seek.PreviewMouseLeftButtonUp += (_, _) => { if (!dragging) video.Position = TimeSpan.FromSeconds(seek.Value); };
        video.MouseLeftButtonUp += (_, _) => Toggle();
        video.MediaOpened += (_, _) => note.Text = "";
        video.MediaEnded += (_, _) => { if (this.index + 1 < clips.Count) Go(1); else Close(); };
        video.MediaFailed += (_, e) => { playing = false; play.Text = GPlay; note.Text = "Windows n'arrive pas à lire ce clip (" + e.ErrorException?.Message + ")"; elsewhere.Visibility = Visibility.Visible; };
        MouseMove += (_, _) => { moved = DateTime.Now; bar.Visibility = Visibility.Visible; Cursor = null; };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Space) Toggle();
            else if (e.Key == Key.F11) ToggleScreen();
            else if (e.Key == Key.Escape) { if (WindowStyle == WindowStyle.None) ToggleScreen(); else Close(); }
            else if (e.Key == Key.Right) video.Position += TimeSpan.FromSeconds(10);
            else if (e.Key == Key.Left) video.Position -= TimeSpan.FromSeconds(10);
            else return;
            e.Handled = true;
        };
        timer.Tick += (_, _) => Tick();
        Loaded += (_, _) => { timer.Start(); Play(); };
        Closed += (_, _) =>
        {
            timer.Stop();
            video.Close();
            relay.Dispose();
            if (resume) App.Player.Play();
        };
    }

    void Play()
    {
        var c = clips[index];
        Title = $"{c.Title} · {c.Artist}";
        title.Text = Title;
        note.Text = "Chargement…";
        elsewhere.Visibility = Visibility.Collapsed;
        seek.Value = 0;
        video.Source = relay.For(index);
        video.Play();
        playing = true;
        play.Text = GPause;
    }

    void Go(int by) { if (index + by < 0 || index + by >= clips.Count) return; index += by; video.Stop(); Play(); }

    void Toggle()
    {
        if (playing) video.Pause(); else video.Play();
        playing = !playing;
        play.Text = playing ? GPause : GPlay;
    }

    void ToggleScreen()
    {
        if (WindowStyle == WindowStyle.None) { WindowStyle = WindowStyle.SingleBorderWindow; WindowState = WindowState.Normal; }
        else { WindowState = WindowState.Normal; WindowStyle = WindowStyle.None; WindowState = WindowState.Maximized; }
    }

    void Tick()
    {
        if (video.NaturalDuration.HasTimeSpan)
        {
            var d = video.NaturalDuration.TimeSpan.TotalSeconds;
            seek.Maximum = Math.Max(d, 1);
            if (!dragging) seek.Value = video.Position.TotalSeconds;
            time.Text = $"{Time(seek.Value)} / {Time(d)}";
        }
        if (playing && (DateTime.Now - moved).TotalSeconds > 3) { bar.Visibility = Visibility.Collapsed; Cursor = Cursors.None; }
    }
}
