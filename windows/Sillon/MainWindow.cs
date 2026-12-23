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
    ContentControl page = new();
    Border right = new();
    /// <summary>A page of the history: how to make it, the page as it was left, and how far it was scrolled.</summary>
    sealed class Visit
    {
        public required Func<Task<UIElement>> Build;
        public UIElement? Kept;
        public double Offset;
    }
    readonly Stack<Visit> history = new();
    Visit? visit;
    string panel = "";
    public readonly HashSet<string> Favorites = new();
    public readonly HashSet<string> FavoriteAlbums = new();
    DeviceLink? devices;
    MiniPlayer? mini;

    // player bar parts, made again with each theme
    Image barArt = null!;
    TextBlock barTitle = null!, barArtist = null!, barOutput = null!, playGlyph = null!, shuffleGlyph = null!, repeatGlyph = null!, heartGlyph = null!, elapsed = null!, remaining = null!;
    Slider seek = null!;
    FullPlayer? full;
    /// <summary>The whole window: the bar at the top, the pages and the player under it (root), the big player over all.</summary>
    Grid shell = null!;
    Grid root = null!;
    TitleBar titleBar = null!;
    readonly List<(Border row, TextBlock icon, TextBlock text)> menu = new();
    int menuOn;
    bool dragging;
    readonly ThumbButtonInfo thumbPlay = new();

    public MainWindow()
    {
        Title = "Sillon";
        Width = App.Settings.WindowWidth; Height = App.Settings.WindowHeight;
        MinWidth = 900; MinHeight = 600;
        Icon = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/sillon.ico"));
        WindowStartupLocation = WindowStartupLocation.CenterScreen;

        TitleBar.Attach(this, true);
        BuildWindow();
        StateChanged += (_, _) => FitFrame();
        Loaded += (_, _) => FitFrame();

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
            if (WindowState == WindowState.Normal && WindowStyle != WindowStyle.None) { App.Settings.WindowWidth = Width; App.Settings.WindowHeight = Height; }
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
            else if (e.Key == Key.F11) { ToggleFullScreen(); e.Handled = true; }
            else if (e.Key == Key.Escape && (WindowStyle == WindowStyle.None || full != null))
            {
                if (WindowStyle == WindowStyle.None) ToggleFullScreen(); else CloseFull();
                e.Handled = true;
            }
            else if (e.Key == Key.BrowserBack || (e.Key == Key.System && e.SystemKey == Key.Left && Keyboard.Modifiers == ModifierKeys.Alt)
                || (e.Key == Key.Back && Keyboard.FocusedElement is not (TextBox or PasswordBox)))
            {
                if (full != null) CloseFull(); else Back();
                e.Handled = true;
            }
        };
        // The side button of the mouse, like in a browser
        PreviewMouseDown += (_, e) =>
        {
            if (e.ChangedButton != MouseButton.XButton1) return;
            if (full != null) CloseFull(); else Back();
            e.Handled = true;
        };
    }

    void BuildWindow()
    {
        Background = Bg;
        Foreground = Text;
        page = new ContentControl();
        right = new Border { Width = 360, Visibility = Visibility.Collapsed, Background = Look.Current.IsClassic ? Look.Current.Nav : Bg,
            BorderBrush = Look.Current.Line, BorderThickness = new Thickness(Look.Current.IsClassic ? 0 : 1, 0, 0, 0) };
        barArt = Img(null, 56, 6);
        if (!Look.Current.IsClassic) { var r = Math.Min(Look.Current.Radius * 0.6, 28); barArt.Clip = new RectangleGeometry(new Rect(0, 0, 56, 56), r, r); }
        barTitle = T("", 14, Text, FontWeights.SemiBold); barArtist = T("", 13, Dim); barOutput = T("", 11, Dim);
        playGlyph = Icon(GPlay, 22, Look.Current.IsClassic ? Brushes.Black : OnAccent);
        shuffleGlyph = Icon(GShuffle, 15); repeatGlyph = Icon(GRepeat, 15); heartGlyph = Icon(GHeart, 16);
        elapsed = T("0:00", 11, Dim); remaining = T("0:00", 11, Dim);
        seek = new Slider { Minimum = 0, Maximum = 1, VerticalAlignment = VerticalAlignment.Center };
        dragging = false;

        root = new Grid();
        root.RowDefinitions.Add(new RowDefinition { Height = Star });
        root.RowDefinitions.Add(new RowDefinition { Height = Px(84) });
        root.Children.Add(Columns((Sidebar(), Px(230)), (page, Star), (right, Auto)));
        var bar = PlayerBar();
        Grid.SetRow(bar, 1);
        root.Children.Add(bar);
        shell = new Grid { Background = Look.Current.Nav };
        shell.RowDefinitions.Add(new RowDefinition { Height = Px(TitleBar.Bar) });
        shell.RowDefinitions.Add(new RowDefinition { Height = Star });
        Grid.SetRow(root, 1);
        root.Background = Bg;
        shell.Children.Add(root);
        titleBar = new TitleBar(this, BarInk);
        Panel.SetZIndex(titleBar, 2);
        shell.Children.Add(titleBar);
        Content = shell;
        TitleBar.Colour(this, Look.Current.Nav);
        FitFrame();
    }

    static Brush BarInk => Look.Current.IsClassic ? Text : Look.Current.NavText;

    /// <summary>The bar and the edges for the window as it is: normal, maximised or full screen.</summary>
    void FitFrame()
    {
        var screen = WindowStyle == WindowStyle.None;
        titleBar.Visibility = screen ? Visibility.Collapsed : Visibility.Visible;
        shell.RowDefinitions[0].Height = Px(screen ? 0 : TitleBar.Bar);
        titleBar.Refresh();
        if (full != null) full.Padding = screen ? 0 : TitleBar.Bar;
        shell.Margin = TitleBar.Overflow(this);
        // Windows places the window after it says that it changed
        Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, () => shell.Margin = TitleBar.Overflow(this));
    }

    /// <summary>Another theme: everything is built again, on the same page, with the same panel and player open.</summary>
    public void Rebuild()
    {
        var wasFull = full != null;
        var open = panel;
        Leave();
        foreach (var v in history) v.Kept = null; // made with the old colours
        full = null;
        BuildWindow();
        panel = "";
        if (open != "") TogglePanel(open);
        if (visit != null) _ = Show(visit, quiet: true);
        if (wasFull) OpenFull();
        if (mini != null)
        {
            var at = (mini.Left, mini.Top);
            mini.Close();
            mini = NewMini();
            (mini.Left, mini.Top) = at;
            mini.Show();
        }
        Refresh();
    }

    // ---- the big player ----

    public void OpenFull()
    {
        if (full != null || player.Current == null) return;
        full = new FullPlayer(player, this);
        Grid.SetRowSpan(full, 2);
        shell.Children.Add(full);
        Panel.SetZIndex(full, 1);
        titleBar.Ink = Brushes.White; // on the dark colours of the cover
        FitFrame();
        full.Focus(); // the keyboard no longer acts on the bar behind
    }

    public void CloseFull()
    {
        if (full == null) return;
        shell.Children.Remove(full);
        full = null;
        titleBar.Ink = BarInk;
        if (WindowStyle == WindowStyle.None) ToggleFullScreen();
    }

    public void ToggleFullScreen()
    {
        if (WindowStyle == WindowStyle.None) { WindowState = WindowState.Normal; WindowStyle = WindowStyle.SingleBorderWindow; TitleBar.Attach(this, true); WindowState = before; }
        else { before = WindowState; WindowState = WindowState.Normal; TitleBar.Attach(this, false); WindowStyle = WindowStyle.None; WindowState = WindowState.Maximized; OpenFull(); }
        FitFrame();
    }
    WindowState before = WindowState.Normal;

    public void OpenPanel(string which) { if (panel != which) TogglePanel(which); }

    public void HeartCurrent()
    {
        var t = player.Current;
        if (t == null) return;
        if (t.IsCatalog) _ = FavoriteCatalog(t); else _ = ToggleFavorite(t.Id, false);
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
        Leave();
        if (push && visit != null)
        {
            visit.Kept = page.Content is FrameworkElement { Tag: NotKept } || !shown ? null : page.Content as UIElement;
            history.Push(visit);
            // Only the last pages stay in memory; the older ones are made again, at the same place
            foreach (var old in history.Skip(8)) old.Kept = null;
        }
        visit = new Visit { Build = build };
        _ = Show(visit);
    }

    /// <summary>Tag of a page made again when coming back to it (what it shows changes meanwhile).</summary>
    public const string NotKept = "not-kept";
    /// <summary>The page itself is on screen (not "Chargement…" or an error).</summary>
    bool shown;

    /// <summary>The previous page, exactly as it was left: same list, same place in it.</summary>
    public void Back()
    {
        if (history.Count == 0) return;
        visit = history.Pop();
        if (visit.Kept is not { } el) { _ = Show(visit); return; }
        visit.Kept = null;
        page.Content = el;
        shown = true;
        Restore(visit, el);
    }

    /// <summary>Remembers how far the page on screen is scrolled.</summary>
    void Leave()
    {
        if (visit != null && shown && page.Content is DependencyObject d && Scroller(d) is { } sv) visit.Offset = sv.VerticalOffset;
    }

    static ScrollViewer? Scroller(DependencyObject d) => d as ScrollViewer ?? d.FindVisualScroll();

    void Restore(Visit v, UIElement el)
    {
        if (v.Offset <= 0) return;
        void Go()
        {
            if (page.Content == el && Scroller(el) is { VerticalOffset: 0 } sv) sv.ScrollToVerticalOffset(v.Offset);
        }
        Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, Go);
        // A list filled during its first layout only has its height after the next one
        Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Background, Go);
    }

    async Task Show(Visit v, int retries = 0, bool quiet = false)
    {
        if (!quiet) { shown = false; page.Content = Center(T("Chargement…", 14, Dim)); }
        try
        {
            var el = await v.Build();
            if (visit != v) return;
            if (quiet) Leave();
            page.Content = el;
            shown = true;
            Restore(v, el);
        }
        catch (Exception e)
        {
            if (visit != v) return;
            shown = false;
            // 502 / 503: the server is starting again (container update) - try again by itself a few times
            if (retries < 5 && (e.Message.Contains("502") || e.Message.Contains("503") || e is System.Net.Http.HttpRequestException))
            {
                page.Content = Center(T("Le serveur redémarre… nouvel essai dans 5 s", 14, Dim));
                await Task.Delay(5000);
                if (visit == v) await Show(v, retries + 1);
                return;
            }
            var box = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            box.Children.Add(T("Serveur injoignable : " + e.Message, 14, Error, wrap: true));
            box.Children.Add(Btn(T("Réessayer", 14, Accent), () => _ = Show(v), padding: 10));
            page.Content = Center(box);
        }
    }

    /// <summary>Shows a page again when a fresher copy came from the server; one left behind is made again on the way back.</summary>
    public void ReloadIfShowing(UIElement e)
    {
        if (page.Content == e && visit != null) _ = Show(visit, quiet: true);
        else foreach (var v in history) if (v.Kept == e) v.Kept = null;
    }

    public void ReloadPage() { if (visit != null) { Leave(); _ = Show(visit); } }

    static UIElement Center(UIElement e)
    {
        if (e is FrameworkElement f) { f.HorizontalAlignment = HorizontalAlignment.Center; f.VerticalAlignment = VerticalAlignment.Center; }
        return e;
    }

    UIElement Sidebar()
    {
        var sp = new StackPanel { Margin = new Thickness(14, 2, 14, 14) };
        var title = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(8, 0, 0, 16) };
        title.Children.Add(new Image { Source = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/sillon.ico")), Width = 28, Height = 28, Margin = new Thickness(0, 0, 10, 0) });
        title.Children.Add(Look.Current.IsClassic ? T("Sillon", 22, Text, FontWeights.Bold) : H("Sillon", 28, Look.Current.NavOn));
        sp.Children.Add(title);

        var search = Input("Rechercher");
        search.Margin = new Thickness(0, 0, 0, 14);
        search.KeyDown += (_, e) => { if (e.Key == Key.Enter && search.Text.Trim().Length > 0) Navigate(() => Pages.Search(search.Text.Trim())); };
        var hint = T("Rechercher (Entrée)", 11, Look.Current.IsClassic ? Dim : Look.Current.NavText);
        hint.Margin = new Thickness(4, 0, 0, 2);
        sp.Children.Add(hint);
        sp.Children.Add(search);

        void Item(string glyph, string text, Func<Task<UIElement>> p)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            var i = Icon(glyph, 15, Look.Current.IsClassic ? Accent : Look.Current.NavText); i.Width = 22; i.Margin = new Thickness(0, 0, 10, 0);
            var t = T(text, 14, Look.Current.NavText);
            row.Children.Add(i);
            row.Children.Add(t);
            var at = menu.Count;
            var line = new Border { Child = row, CornerRadius = new CornerRadius(Math.Min(Look.Current.Radius, 10)), Padding = new Thickness(10, 8, 10, 8), Cursor = Cursors.Hand, Background = Brushes.Transparent };
            line.MouseEnter += (_, _) => line.Background = Look.Current.NavHover;
            line.MouseLeave += (_, _) => line.Background = at == menuOn && !Look.Current.IsClassic ? Look.Current.NavHover : Brushes.Transparent;
            line.MouseLeftButtonUp += (_, _) => { menuOn = at; MarkMenu(); history.Clear(); Navigate(p, push: false); };
            menu.Add((line, i, t));
            sp.Children.Add(line);
        }
        void Section(string text)
        {
            var t = T(text, 12, Look.Current.IsClassic ? Dim : Look.Current.NavText, FontWeights.SemiBold);
            if (!Look.Current.IsClassic) t.Opacity = 0.75;
            t.Margin = new Thickness(10, 16, 0, 4);
            sp.Children.Add(t);
        }
        menu.Clear();
        Item(GHome, "Écouter", Pages.Home);
        Section("BIBLIOTHÈQUE");
        Item(GPlaylist, "Playlists", Pages.Playlists);
        Item(GAlbum, "Albums", Pages.Albums);
        Item(GPerson, "Artistes", Pages.Artists);
        Item(GSongs, "Titres", Pages.Songs);
        Item(GHeart, "Favoris", () => Pages.Playlist("pl-favoris"));
        Item(GStar, "Albums préférés", Pages.FavoriteAlbums);
        Item("\uE714", "Clips", ClipsPage.Build);
        Section("APPLE MUSIC");
        Item(GHome, "Découvrir", Pages.Discover);
        Item(GServer, "Téléchargements et compte", AlacartePage.Build);
        Section("GRAVER");
        Item(GDisc, "MiniDisc et CD", NetMd.MiniDiscPage.Build);
        Section("");
        Item(GSettings, "Réglages", SettingsPage.Build);
        MarkMenu();
        return new Border { Background = Look.Current.Nav, Child = Scroll(sp) };
    }

    /// <summary>The page opened from the menu, in the theme's colour (the classic look keeps its menu plain).</summary>
    void MarkMenu()
    {
        if (Look.Current.IsClassic) return;
        for (var i = 0; i < menu.Count; i++)
        {
            menu[i].icon.Foreground = menu[i].text.Foreground = i == menuOn ? Look.Current.NavOn : Look.Current.NavText;
            menu[i].row.Background = i == menuOn ? Look.Current.NavHover : Brushes.Transparent;
        }
    }

    UIElement PlayerBar()
    {
        // left: cover, title (album), artist, output format
        barArt.Cursor = Cursors.Hand;
        barArt.ToolTip = "Ouvrir le grand lecteur";
        barArt.MouseLeftButtonUp += (_, _) => OpenFull();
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
        var heart = Btn(heartGlyph, HeartCurrent, "Favori");
        var left = Columns((barArt, Auto), (info, Star), (heart, Auto));
        left.Margin = new Thickness(14, 0, 0, 0);
        left.VerticalAlignment = VerticalAlignment.Center;
        // Right click on the song being played: the same menu as in the lists
        left.Background = Brushes.Transparent;
        left.MouseRightButtonUp += (_, e) =>
        {
            if (player.Current is not { } t) return;
            var m = Pages.TrackMenu(t);
            m.PlacementTarget = left;
            m.IsOpen = true;
            e.Handled = true;
        };

        // middle: controls and progress
        var playBtn = Btn(playGlyph, player.Toggle, "Lecture / pause (Espace)", 10, Look.Current.IsClassic ? Brushes.White : Accent, 22);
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
        tools.Children.Add(IconBtn(GExpand, OpenFull, "Grand lecteur", 14));
        tools.Children.Add(IconBtn(GMini, ToggleMini, "Mini-lecteur"));

        var g = Columns((left, new GridLength(3, GridUnitType.Star)), (middle, new GridLength(4, GridUnitType.Star)), (tools, new GridLength(3, GridUnitType.Star)));
        return new Border { Background = Look.Current.IsClassic ? Hex("#1C1C22") : Card, BorderBrush = Look.Current.Line, BorderThickness = new Thickness(0, 1, 0, 0), Child = g };
    }

    public void ShowAlbumOfCurrent()
    {
        var t = player.Current;
        if (t == null || string.IsNullOrEmpty(t.AlbumId)) return;
        Navigate(t.IsCatalog ? () => Pages.CatalogAlbum(t.AlbumId) : () => Pages.Album(t.AlbumId));
    }

    public void ShowArtistOfCurrent()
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
        mini = NewMini();
        mini.Show();
        WindowState = WindowState.Minimized;
    }

    MiniPlayer NewMini() => new(player, () => { mini = null; Show(); WindowState = WindowState.Normal; Activate(); });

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
        full?.Refresh();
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
        full?.RefreshPosition();
    }

    readonly System.Windows.Threading.DispatcherTimer toastTimer = new() { Interval = TimeSpan.FromSeconds(3) };
    System.Windows.Controls.Primitives.Popup? toast;

    /// <summary>A short message at the bottom of the window.</summary>
    public void Toast(string text)
    {
        toast ??= new System.Windows.Controls.Primitives.Popup { Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom, AllowsTransparency = true };
        toast.Child = new Border { Background = Look.Current.IsClassic ? Hex("#2E2E38") : Card, BorderBrush = Look.Current.Line, BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(10), Padding = new Thickness(16, 10, 16, 10), Child = T(text, 13, Text, wrap: true), MaxWidth = 500 };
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
