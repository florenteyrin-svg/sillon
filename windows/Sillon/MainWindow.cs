using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Shell;
using static Sillon.Ui;

namespace Sillon;

/// <summary>
/// The main window: menu on the left, pages in the middle, lyrics / queue / devices on the right, the player at
/// the bottom. Also the taskbar buttons (previous, play, next) and Windows' media controls.
/// </summary>
public class MainWindow : Window
{
    readonly Player player = App.Player;
    readonly ContentControl page = new();
    readonly Border right = new() { Width = 360, Background = Side, Visibility = Visibility.Collapsed };
    readonly Stack<Func<Task<UIElement>>> history = new();
    Func<Task<UIElement>>? currentPage;
    string panel = "";
    public readonly HashSet<string> Favorites = new();
    public readonly HashSet<string> FavoriteAlbums = new();
    DeviceLink? devices;
    MiniPlayer? mini;

    // player bar parts
    readonly Image barArt = Img(null, 56, 6);
    readonly TextBlock barTitle = T("", 14, Text, FontWeights.SemiBold);
    readonly TextBlock barArtist = T("", 13, Dim);
    readonly TextBlock barOutput = T("", 11, Dim);
    readonly TextBlock playGlyph = Icon(GPlay, 22, Brushes.Black);
    readonly TextBlock shuffleGlyph = Icon(GShuffle, 15);
    readonly TextBlock repeatGlyph = Icon(GRepeat, 15);
    readonly TextBlock heartGlyph = Icon(GHeart, 16);
    readonly Slider seek = new() { Minimum = 0, Maximum = 1, Width = double.NaN, VerticalAlignment = VerticalAlignment.Center };
    readonly TextBlock elapsed = T("0:00", 11, Dim), remaining = T("0:00", 11, Dim);
    bool dragging;
    readonly ThumbButtonInfo thumbPlay = new();

    public MainWindow()
    {
        Title = "Sillon";
        Width = App.Settings.WindowWidth; Height = App.Settings.WindowHeight;
        MinWidth = 900; MinHeight = 600;
        Background = Bg;
        Icon = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/sillon.ico"));
        WindowStartupLocation = WindowStartupLocation.CenterScreen;

        var root = new Grid();
        root.RowDefinitions.Add(new RowDefinition { Height = Star });
        root.RowDefinitions.Add(new RowDefinition { Height = Px(84) });
        var middle = Columns((Sidebar(), Px(230)), (page, Star), (right, Auto));
        root.Children.Add(middle);
        var bar = PlayerBar();
        Grid.SetRow(bar, 1);
        root.Children.Add(bar);
        Content = root;

        TaskbarItemInfo = new TaskbarItemInfo();
        TaskbarItemInfo.ThumbButtonInfos.Add(Thumb(GPrev, "Précédent", player.Previous));
        thumbPlay = Thumb(GPlay, "Lecture", player.Toggle);
        TaskbarItemInfo.ThumbButtonInfos.Add(thumbPlay);
        TaskbarItemInfo.ThumbButtonInfos.Add(Thumb(GNext, "Suivant", () => player.Next()));

        player.Changed += () => Dispatcher.Invoke(Refresh);
        player.Tick += () => Dispatcher.Invoke(RefreshPosition);
        player.Message += m => Dispatcher.Invoke(() => Toast(m));

        SourceInitialized += (_, _) => player.AttachToWindow(new WindowInteropHelper(this).Handle);
        Loaded += async (_, _) =>
        {
            Navigate(Pages.Home);
            Refresh();
            devices = new DeviceLink(App.Api, App.Settings, player, this);
            devices.Start();
            await LoadFavorites();
            await TakeOverFromOtherDevice();
        };
        // Back to the window after a while (the phone may have played meanwhile)
        Activated += async (_, _) => { if ((DateTime.Now - lastResumeCheck).TotalMinutes > 1) await TakeOverFromOtherDevice(); };
        Closing += (_, _) =>
        {
            App.Settings.WindowWidth = Width; App.Settings.WindowHeight = Height;
            player.Save();
            // Off the window's thread: waiting on it here would block the save itself
            // ...unless another device (the phone) played after this PC: its music must stay the one to resume
            if (player.Current != null) Task.Run(async () => { if (await player.ServerQueueIsOurs()) await player.SaveToServer(); }).Wait(2500);
            mini?.Close();
            player.Engine.ReleaseForExit(); // gives the card, Windows' volume and the other apps' sound back
        };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Space && Keyboard.FocusedElement is not TextBox) { player.Toggle(); e.Handled = true; }
        };
    }

    DateTime lastResumeCheck = DateTime.MinValue;

    /// <summary>
    /// Like Netflix: if the music stopped later on another device (the phone), it is taken over here,
    /// ready to play from the same moment.
    /// </summary>
    async Task TakeOverFromOtherDevice()
    {
        lastResumeCheck = DateTime.Now;
        if (player.IsPlaying) return;
        ResumePoint? q;
        try { q = await App.Api.PlayQueue(); } catch { return; }
        if (q == null || q.Entry.Count == 0 || q.ChangedBy == ResumePoint.ByPc) return;
        if (!DateTimeOffset.TryParse(q.Changed, out var changed)) return;
        var at = changed.ToUnixTimeMilliseconds();
        if (at <= App.Settings.QueueSavedAt || player.IsPlaying) return;
        App.Settings.QueueSavedAt = at;
        var tracks = q.Entry.Select(s => s.ToTrack()).ToList();
        var idx = Math.Max(0, tracks.FindIndex(t => t.Id == q.Current));
        player.Prepare(tracks, idx, TimeSpan.FromMilliseconds(q.Position));
        var pos = TimeSpan.FromMilliseconds(q.Position);
        Toast($"Reprise depuis {ResumePoint.Label(q.ChangedBy)} : « {tracks[idx].Title} » à {(int)pos.TotalMinutes}:{pos.Seconds:00}. Appuie sur Lecture.");
    }

    static ThumbButtonInfo Thumb(string glyph, string tip, Action a)
    {
        var t = new ThumbButtonInfo { Description = tip, ImageSource = GlyphImage(glyph) };
        t.Click += (_, _) => a();
        return t;
    }

    /// <summary>A Segoe icon drawn as an image (for the taskbar buttons).</summary>
    public static ImageSource GlyphImage(string glyph)
    {
        var ft = new FormattedText(glyph, System.Globalization.CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            new Typeface(Icons, FontStyles.Normal, FontWeights.Normal, FontStretches.Normal), 32, Brushes.White, 1.0);
        var g = new GeometryDrawing(Brushes.White, null, ft.BuildGeometry(new Point(0, 0)));
        var di = new DrawingImage(g);
        di.Freeze();
        return di;
    }

    public async Task LoadFavorites()
    {
        try
        {
            var songs = await App.Api.StarredSongs();
            Favorites.Clear(); foreach (var s in songs) Favorites.Add(s.Id);
            var albums = await App.Api.StarredAlbums();
            FavoriteAlbums.Clear(); foreach (var a in albums) FavoriteAlbums.Add(a.Id);
            Refresh();
        }
        catch { }
    }

    readonly HashSet<string> waitingFavorites = new();
    System.Windows.Threading.DispatcherTimer? favoriteTimer;

    /// <summary>Heart on an Apple Music song: its whole album goes to the server, then the song into Favoris.</summary>
    async Task FavoriteCatalog(Track t)
    {
        if (Favorites.Contains(t.Id)) { Toast("Déjà demandé : l'album arrive sur le serveur"); return; }
        if (string.IsNullOrEmpty(t.AlbumId)) { Toast("Album inconnu pour ce titre"); return; }
        Favorites.Add(t.Id);
        Refresh();
        try
        {
            var f = await App.Api.CatalogFavorite(t);
            waitingFavorites.Add(f.Id);
            Toast(f.MissingAtStart.Count > 0 || f.Released < f.Total
                ? $"Album « {f.Album} » en téléchargement. Attention : pas complet chez Apple ({f.Released} titres sur {f.Total}" +
                  (f.MissingAtStart.Count > 0 ? $", manquants : {PendingFavorite.Numbers(f.MissingAtStart)})." : ").")
                : $"Album « {f.Album} » en téléchargement ({f.Total} titres, numérotation complète). Un message te préviendra à la fin.");
            favoriteTimer ??= new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(30) };
            favoriteTimer.Tick -= CheckFavorites;
            favoriteTimer.Tick += CheckFavorites;
            favoriteTimer.Start();
        }
        catch (Exception e)
        {
            Favorites.Remove(t.Id);
            Refresh();
            Toast("Impossible : " + e.Message);
        }
    }

    async void CheckFavorites(object? sender, EventArgs e)
    {
        if (waitingFavorites.Count == 0) { favoriteTimer?.Stop(); return; }
        List<PendingFavorite> list;
        try { list = await App.Api.CatalogFavorites(); } catch { return; }
        foreach (var f in list.Where(x => waitingFavorites.Contains(x.Id) && x.State != "downloading").ToList())
        {
            waitingFavorites.Remove(f.Id);
            Toast(f.State == "failed" ? $"Échec : « {f.Album} » — {f.Message}"
                : f.Complete ? $"Album complet : « {f.Album} », {f.Total} titres sur {f.Total}." + (f.Favorited ? $" « {f.Title} » est dans tes Favoris." : "")
                : $"Album incomplet : « {f.Album} », {f.Imported} titres sur {f.Total}." +
                  (f.Missing.Count > 0 ? $" Manquants : {PendingFavorite.Numbers(f.Missing)}." : "") +
                  (f.Released < f.Total ? " Pas encore sortis chez Apple." : "") + (f.Favorited ? $" « {f.Title} » est dans tes Favoris." : ""));
        }
        if (waitingFavorites.Count == 0) { favoriteTimer?.Stop(); await LoadFavorites(); }
    }

    public async Task ToggleFavorite(string id, bool album)
    {
        var set = album ? FavoriteAlbums : Favorites;
        var on = !set.Contains(id);
        if (on) set.Add(id); else set.Remove(id);
        Refresh();
        try
        {
            await App.Api.Star(id, on);
            Toast(album ? (on ? "Ajouté aux Albums préférés" : "Retiré des Albums préférés") : (on ? "Ajouté aux Favoris" : "Retiré des Favoris"));
        }
        catch (Exception e)
        {
            if (on) set.Remove(id); else set.Add(id);
            Toast("Impossible : " + e.Message);
            Refresh();
        }
    }

    // ---- navigation ----

    public void Navigate(Func<Task<UIElement>> build, bool push = true)
    {
        if (push && currentPage != null) history.Push(currentPage);
        currentPage = build;
        _ = Show(build);
    }

    public void Back() { if (history.Count > 0) Navigate(history.Pop(), push: false); }

    async Task Show(Func<Task<UIElement>> build, int retries = 0, bool quiet = false)
    {
        if (!quiet) page.Content = Center(T("Chargement…", 14, Dim));
        try
        {
            var el = await build();
            if (currentPage == build) page.Content = el;
        }
        catch (Exception e)
        {
            if (currentPage != build) return;
            // 502 / 503: the server is starting again (container update) - try again by itself a few times
            if (retries < 5 && (e.Message.Contains("502") || e.Message.Contains("503") || e is System.Net.Http.HttpRequestException))
            {
                page.Content = Center(T("Le serveur redémarre… nouvel essai dans 5 s", 14, Dim));
                await Task.Delay(5000);
                if (currentPage == build) await Show(build, retries + 1);
                return;
            }
            var box = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            box.Children.Add(T("Serveur injoignable : " + e.Message, 14, Error, wrap: true));
            box.Children.Add(Btn(T("Réessayer", 14, Accent), () => _ = Show(build), padding: 10));
            page.Content = Center(box);
        }
    }

    /// <summary>Shows a page again when a fresher copy came from the server, if the user is still on it.</summary>
    public void ReloadIfShowing(UIElement e) { if (page.Content == e && currentPage != null) _ = Show(currentPage, quiet: true); }

    public void ReloadPage() { if (currentPage != null) _ = Show(currentPage); }

    static UIElement Center(UIElement e)
    {
        if (e is FrameworkElement f) { f.HorizontalAlignment = HorizontalAlignment.Center; f.VerticalAlignment = VerticalAlignment.Center; }
        return e;
    }

    UIElement Sidebar()
    {
        var sp = new StackPanel { Margin = new Thickness(14, 18, 14, 14) };
        var title = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(8, 0, 0, 16) };
        title.Children.Add(new Image { Source = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/sillon.ico")), Width = 28, Height = 28, Margin = new Thickness(0, 0, 10, 0) });
        title.Children.Add(T("Sillon", 22, Text, FontWeights.Bold));
        sp.Children.Add(title);

        var search = Input("Rechercher");
        search.Margin = new Thickness(0, 0, 0, 14);
        search.KeyDown += (_, e) => { if (e.Key == Key.Enter && search.Text.Trim().Length > 0) Navigate(() => Pages.Search(search.Text.Trim())); };
        var hint = T("Rechercher (Entrée)", 11, Dim);
        hint.Margin = new Thickness(4, 0, 0, 2);
        sp.Children.Add(hint);
        sp.Children.Add(search);

        void Item(string glyph, string text, Func<Task<UIElement>> p)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            var i = Icon(glyph, 15, Accent); i.Width = 22; i.Margin = new Thickness(0, 0, 10, 0);
            row.Children.Add(i);
            row.Children.Add(T(text, 14));
            sp.Children.Add(Clickable(row, () => { history.Clear(); Navigate(p, push: false); }, 8, new Thickness(10, 8, 10, 8)));
        }
        void Section(string text)
        {
            var t = T(text, 12, Dim, FontWeights.SemiBold);
            t.Margin = new Thickness(10, 16, 0, 4);
            sp.Children.Add(t);
        }
        Item(GHome, "Écouter", Pages.Home);
        Section("BIBLIOTHÈQUE");
        Item(GPlaylist, "Playlists", Pages.Playlists);
        Item(GAlbum, "Albums", Pages.Albums);
        Item(GPerson, "Artistes", Pages.Artists);
        Item(GSongs, "Titres", Pages.Songs);
        Item(GHeart, "Favoris", () => Pages.Playlist("pl-favoris"));
        Item(GStar, "Albums préférés", Pages.FavoriteAlbums);
        Section("APPLE MUSIC");
        Item(GHome, "Découvrir", Pages.Discover);
        Item(GServer, "Téléchargements et compte", AlacartePage.Build);
        Section("GRAVER");
        Item(GDisc, "MiniDisc et CD", NetMd.MiniDiscPage.Build);
        Section("");
        Item(GSettings, "Réglages", SettingsPage.Build);
        var scroll = Scroll(sp);
        return new Border { Background = Side, Child = scroll };
    }

    UIElement PlayerBar()
    {
        // left: cover, title (album), artist, output format
        barArt.Cursor = Cursors.Hand;
        barArt.MouseLeftButtonUp += (_, _) => ShowAlbumOfCurrent();
        barTitle.Cursor = Cursors.Hand;
        barTitle.MouseLeftButtonUp += (_, _) => ShowAlbumOfCurrent();
        barArtist.Cursor = Cursors.Hand;
        barArtist.MouseLeftButtonUp += (_, _) => ShowArtistOfCurrent();
        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(12, 0, 0, 0) };
        info.Children.Add(barTitle); info.Children.Add(barArtist); info.Children.Add(barOutput);
        // A click on "Bit-perfect · …" switches: the card for Sillon alone, or shared with the other sounds
        barOutput.Cursor = System.Windows.Input.Cursors.Hand;
        barOutput.ToolTip = "Clique pour choisir : Bit-perfect (la carte son pour Sillon seul) ou Partagé (avec le son des jeux et vidéos)";
        barOutput.MouseLeftButtonUp += (_, e) =>
        {
            e.Handled = true;
            App.Settings.Exclusive = !App.Settings.Exclusive;
            App.Settings.Save();
            player.ReopenOutput();
            Toast(App.Settings.Exclusive
                ? "Bit-perfect : la musique arrive intacte, les autres sons attendent la pause"
                : "Partagé : la musique passe par le mixeur de Windows, avec les autres sons");
        };
        var heart = Btn(heartGlyph, () =>
        {
            var t = player.Current;
            if (t == null) return;
            if (t.IsCatalog) _ = FavoriteCatalog(t); else _ = ToggleFavorite(t.Id, false);
        }, "Favori");
        var left = Columns((barArt, Auto), (info, Star), (heart, Auto));
        left.Margin = new Thickness(14, 0, 0, 0);
        left.VerticalAlignment = VerticalAlignment.Center;

        // middle: controls and progress
        var playBtn = Btn(playGlyph, player.Toggle, "Lecture / pause (Espace)", 10, Brushes.White, 22);
        playBtn.Width = 44; playBtn.Height = 44;
        var controls = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
        controls.Children.Add(Btn(shuffleGlyph, player.ToggleShuffle, "Aléatoire"));
        controls.Children.Add(IconBtn(GPrev, player.Previous, "Précédent", 18));
        playBtn.Margin = new Thickness(10, 0, 10, 0);
        controls.Children.Add(playBtn);
        controls.Children.Add(IconBtn(GNext, () => player.Next(), "Suivant", 18));
        controls.Children.Add(Btn(repeatGlyph, player.CycleRepeat, "Répéter"));
        seek.AddHandler(System.Windows.Controls.Primitives.Thumb.DragStartedEvent, new System.Windows.Controls.Primitives.DragStartedEventHandler((_, _) => dragging = true));
        seek.AddHandler(System.Windows.Controls.Primitives.Thumb.DragCompletedEvent, new System.Windows.Controls.Primitives.DragCompletedEventHandler((_, _) =>
        {
            dragging = false;
            player.Seek(TimeSpan.FromSeconds(seek.Value));
        }));
        seek.PreviewMouseLeftButtonUp += (_, _) => { if (!dragging) player.Seek(TimeSpan.FromSeconds(seek.Value)); };
        elapsed.Width = 44; remaining.Width = 44; remaining.TextAlignment = TextAlignment.Right;
        var progress = Columns((elapsed, Auto), (seek, Star), (remaining, Auto));
        var middle = new StackPanel { VerticalAlignment = VerticalAlignment.Center, MaxWidth = 620 };
        middle.Children.Add(controls);
        middle.Children.Add(progress);

        // right: lyrics, queue, devices, volume, mini player
        var volume = new Slider { Minimum = 0, Maximum = 1, Width = 100, Value = player.Engine.Volume, VerticalAlignment = VerticalAlignment.Center };
        volume.ValueChanged += (_, e) => { player.Engine.Volume = (float)e.NewValue; App.Settings.Volume = (float)e.NewValue; };
        var tools = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 14, 0) };
        tools.Children.Add(IconBtn(GLyrics, () => TogglePanel("lyrics"), "Paroles"));
        tools.Children.Add(IconBtn(GQueue, () => TogglePanel("queue"), "À suivre"));
        tools.Children.Add(IconBtn(GDevices, () => TogglePanel("devices"), "Appareils et Music Assistant"));
        tools.Children.Add(Icon(GVolume, 15, Dim));
        volume.Margin = new Thickness(6, 0, 6, 0);
        tools.Children.Add(volume);
        tools.Children.Add(IconBtn(GMini, ToggleMini, "Mini-lecteur"));

        var g = Columns((left, new GridLength(3, GridUnitType.Star)), (middle, new GridLength(4, GridUnitType.Star)), (tools, new GridLength(3, GridUnitType.Star)));
        return new Border { Background = Hex("#1C1C22"), BorderBrush = Hex("#2A2A33"), BorderThickness = new Thickness(0, 1, 0, 0), Child = g };
    }

    void ShowAlbumOfCurrent()
    {
        var t = player.Current;
        if (t == null || string.IsNullOrEmpty(t.AlbumId)) return;
        Navigate(t.IsCatalog ? () => Pages.CatalogAlbum(t.AlbumId) : () => Pages.Album(t.AlbumId));
    }

    void ShowArtistOfCurrent()
    {
        var t = player.Current;
        if (t == null || t.IsCatalog) { ShowAlbumOfCurrent(); return; }
        Navigate(async () =>
        {
            var id = t.ArtistId;
            if (string.IsNullOrEmpty(id)) id = (await App.Api.Song(t.Id)).ArtistId;
            return await Pages.Artist(id);
        });
    }

    public void TogglePanel(string which)
    {
        panel = panel == which ? "" : which;
        right.Visibility = panel == "" ? Visibility.Collapsed : Visibility.Visible;
        right.Child = panel switch
        {
            "lyrics" => new LyricsPanel(player),
            "queue" => new QueuePanel(player),
            "devices" => new DevicesPanel(player, this),
            _ => null,
        };
    }

    void ToggleMini()
    {
        if (mini != null) { mini.Close(); mini = null; WindowState = WindowState.Normal; Activate(); return; }
        mini = new MiniPlayer(player, () => { mini = null; Show(); WindowState = WindowState.Normal; Activate(); });
        mini.Show();
        WindowState = WindowState.Minimized;
    }

    void Refresh()
    {
        var t = player.Current;
        barTitle.Text = t?.Title ?? "Rien en lecture";
        barTitle.Foreground = QualityBrush(t?.Quality);
        barArtist.Text = t == null ? "" : t.IsCatalog ? $"{t.Artist} · Apple Music" : t.Artist;
        SetSource(barArt, t == null ? null : App.Api.ArtFor(t, 200), 120);
        playGlyph.Text = player.IsPlaying ? GPause : GPlay;
        thumbPlay.ImageSource = GlyphImage(player.IsPlaying ? GPause : GPlay);
        thumbPlay.Description = player.IsPlaying ? "Pause" : "Lecture";
        shuffleGlyph.Foreground = player.Shuffle ? Accent : Dim;
        repeatGlyph.Text = player.Repeat == 2 ? GRepeatOne : GRepeat;
        repeatGlyph.Foreground = player.Repeat > 0 ? Accent : Dim;
        var fav = t != null && Favorites.Contains(t.Id);
        heartGlyph.Text = fav ? GHeartFill : GHeart;
        heartGlyph.Foreground = fav ? Accent : (t == null ? Brushes.Transparent : Dim);
        barOutput.Text = player.Loading ? "Chargement…" : player.Engine.OutputInfo;
        barOutput.ToolTip = (player.Engine.OutputDetail.Length > 0 ? "Bit-perfect refusé : " + player.Engine.OutputDetail + ". Ferme-la (ou mets-la en pause) puis relance le titre.\n" : "") +
            "Clique pour choisir : Bit-perfect (la carte son pour Sillon seul) ou Partagé (avec le son des jeux et vidéos)";
        Title = t == null ? "Sillon" : $"{t.Title} · {t.Artist} — Sillon";
        RefreshPosition();
        mini?.Refresh();
        devices?.Report();
    }

    void RefreshPosition()
    {
        var pos = player.Engine.Position.TotalSeconds;
        var dur = player.Engine.Duration.TotalSeconds;
        if (dur <= 0 && player.Current != null) dur = player.Current.Duration;
        if (!dragging)
        {
            seek.Maximum = Math.Max(dur, 1);
            seek.Value = Math.Min(pos, seek.Maximum);
        }
        elapsed.Text = Time(dragging ? seek.Value : pos);
        remaining.Text = "-" + Time(Math.Max(dur - (dragging ? seek.Value : pos), 0));
        TaskbarItemInfo.ProgressState = player.Current == null ? TaskbarItemProgressState.None : TaskbarItemProgressState.Normal;
        TaskbarItemInfo.ProgressValue = dur > 0 ? pos / dur : 0;
        if (panel == "lyrics" && right.Child is LyricsPanel lp) lp.Update();
        mini?.RefreshPosition();
    }

    readonly System.Windows.Threading.DispatcherTimer toastTimer = new() { Interval = TimeSpan.FromSeconds(3) };
    System.Windows.Controls.Primitives.Popup? toast;

    /// <summary>A short message at the bottom of the window.</summary>
    public void Toast(string text)
    {
        toast ??= new System.Windows.Controls.Primitives.Popup { Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom, AllowsTransparency = true };
        toast.Child = new Border { Background = Hex("#2E2E38"), CornerRadius = new CornerRadius(10), Padding = new Thickness(16, 10, 16, 10), Child = T(text, 13, Text, wrap: true), MaxWidth = 500 };
        toast.PlacementTarget = this;
        toast.Placement = System.Windows.Controls.Primitives.PlacementMode.Relative;
        toast.HorizontalOffset = 260;
        toast.VerticalOffset = ActualHeight - 150;
        toast.IsOpen = true;
        toastTimer.Stop();
        toastTimer.Tick -= CloseToast;
        toastTimer.Tick += CloseToast;
        toastTimer.Start();
    }

    void CloseToast(object? s, EventArgs e) { toastTimer.Stop(); if (toast != null) toast.IsOpen = false; }
}
