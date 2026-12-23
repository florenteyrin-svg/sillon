using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using static Sillon.Ui;

namespace Sillon;

/// <summary>The pages of the main window. Each one loads what it needs from the server, then shows it.</summary>
public static class Pages
{
    static MainWindow Main => (MainWindow)Application.Current.MainWindow;
    static Api Api => App.Api;
    static Player Player => App.Player;

    // ---- building blocks ----

    static StackPanel PageBody() => new() { Margin = new Thickness(32, 24, 32, 32) };

    static UIElement Header(string title, string? subtitle = null, bool back = true)
    {
        return Banner(title, subtitle, back ? BackButton(Look.Current.IsClassic ? null : Look.Current.HeaderInk) : null);
    }

    /// <summary>The same title as the first line of a long list (which has no margins of its own).</summary>
    public static UIElement ListHeader(string title, string? subtitle = null, bool back = false) =>
        Banner(title, subtitle, back ? BackButton(Look.Current.IsClassic ? null : Look.Current.HeaderInk) : null, fill: false);

    /// <summary>A list whose rows are only made when they come on screen.</summary>
    public static ListBox VirtualList()
    {
        var list = new ListBox { Background = Brushes.Transparent, BorderThickness = new Thickness(0), Padding = new Thickness(0, 0, 0, 24) };
        VirtualizingPanel.SetIsVirtualizing(list, true);
        VirtualizingPanel.SetVirtualizationMode(list, VirtualizationMode.Recycling);
        ScrollViewer.SetCanContentScroll(list, true);
        ScrollViewer.SetHorizontalScrollBarVisibility(list, ScrollBarVisibility.Disabled);
        list.ItemContainerStyle = PlainItem();
        return list;
    }

    /// <summary>Fills a list again (fresher copy from the server) without moving it on screen.</summary>
    static void KeepPlace(ListBox list, Action fill)
    {
        var offset = list.FindVisualScroll()?.VerticalOffset ?? 0;
        fill();
        if (offset > 0) list.Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, () => list.FindVisualScroll()?.ScrollToVerticalOffset(offset));
    }

    static FrameworkElement BackButton(Brush? color = null)
    {
        var b = IconBtn(GBack, Main.Back, "Retour", 16, color ?? Accent);
        b.HorizontalAlignment = HorizontalAlignment.Left;
        b.Margin = new Thickness(-8, 0, 0, 6);
        return b;
    }

    static TextBlock Section(string text)
    {
        var t = H(text, 20);
        t.Margin = new Thickness(0, 22, 0, 10);
        return t;
    }

    public static FrameworkElement AlbumTile(string title, string? subtitle, string? art, string? quality, Action onClick, double size = 170, Action? play = null, bool square = false)
    {
        var sp = new StackPanel { Width = size };
        FrameworkElement cover = square ? Img(art, size, 6) : Cover(art, size, 8);
        FrameworkElement? playBtn = null;
        if (play == null) sp.Children.Add(cover);
        else
        {
            playBtn = CoverPlay(play);
            var over = new Grid { Width = size, Height = size };
            over.Children.Add(cover);
            over.Children.Add(playBtn);
            sp.Children.Add(over);
        }
        var t = T(title, 13, QualityBrush(quality), FontWeights.SemiBold);
        t.Margin = new Thickness(0, 6, 0, 0);
        sp.Children.Add(t);
        if (subtitle != null) sp.Children.Add(T(subtitle, 12, Dim));
        sp.Children.Add(QualityTag(quality));
        var c = Clickable(sp, onClick, 10, new Thickness(6));
        c.Margin = new Thickness(0, 0, 8, 8);
        if (playBtn != null)
        {
            c.MouseEnter += (_, _) => playBtn.Visibility = Visibility.Visible;
            c.MouseLeave += (_, _) => playBtn.Visibility = Visibility.Hidden;
        }
        return c;
    }

    /// <summary>The round play button that comes on a cover under the mouse: plays everything without opening it.</summary>
    static FrameworkElement CoverPlay(Action play)
    {
        var triangle = new System.Windows.Shapes.Path { Data = Geometry.Parse("M0,0 L15,9 L0,18 Z"), Fill = OnAccent, Margin = new Thickness(4, 0, 0, 0) };
        var b = Btn(triangle, play, "Lecture", 0, Accent, 22);
        b.Width = b.Height = 44;
        b.HorizontalAlignment = HorizontalAlignment.Right;
        b.VerticalAlignment = VerticalAlignment.Bottom;
        b.Margin = new Thickness(0, 0, 10, 10);
        b.Visibility = Visibility.Hidden;
        b.Focusable = false;
        b.Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 10, ShadowDepth = 2, Opacity = 0.45 };
        return b;
    }

    static int playAsked;

    /// <summary>Gets the songs, then plays them from the first; if another cover was clicked meanwhile, that one wins.</summary>
    static async void PlayAll(Func<Task<List<Track>>> songs)
    {
        var asked = ++playAsked;
        try
        {
            var tracks = await songs();
            if (asked != playAsked) return;
            if (tracks.Count == 0) Main.Toast("Aucun titre à lire"); else Player.PlayList(tracks);
        }
        catch (Exception e) { Main.Toast("Lecture impossible : " + e.Message); }
    }

    static Action PlayAlbum(string id) => () => PlayAll(async () => (await Api.Album(id)).Song.Select(s => s.ToTrack()).ToList());
    static Action PlayPlaylist(string id) => () => PlayAll(async () => (await Api.Playlist(id)).Entry.Select(s => s.ToTrack()).ToList());
    static Action PlayCatalogAlbum(CatalogAlbum a) => a.InLibrary && a.LibraryId != null ? PlayAlbum(a.LibraryId)
        : () => PlayAll(async () => CatalogAlbumTracks(await Api.CatalogAlbum(a.Id) ?? throw new ApiException("Album introuvable")));
    static Action PlayCatalogPlaylist(string id) => () => PlayAll(async () =>
        (await Api.CatalogPlaylist(id) ?? throw new ApiException("Playlist introuvable")).Tracks.Select(s => s.ToTrack()).ToList());

    static List<Track> CatalogAlbumTracks(CatalogAlbum a) => a.Tracks.Select(s =>
    {
        s.AlbumId ??= a.Id;
        if (string.IsNullOrEmpty(s.AlbumName)) s.AlbumName = a.Name;
        s.ArtworkTemplate ??= a.ArtworkTemplate;
        return s.ToTrack();
    }).ToList();

    static WrapPanel Grid() => new() { Orientation = Orientation.Horizontal };

    static UIElement Row(IEnumerable<UIElement> items)
    {
        var sp = new StackPanel { Orientation = Orientation.Horizontal };
        foreach (var i in items) sp.Children.Add(i);
        return HScroll(sp);
    }

    /// <summary>A song in a list: tap plays the list from it; right click for the rest.</summary>
    public static FrameworkElement TrackRow(Track t, int? number, Action play, Action? download = null)
    {
        var playing = Player.Current?.Id == t.Id;
        UIElement lead = number != null
            ? new TextBlock { Text = number > 0 ? number.ToString() : "", Width = 28, Foreground = Dim, FontSize = 13, VerticalAlignment = VerticalAlignment.Center }
            : Img(Api.ArtFor(t, 120), 40, 5);
        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(12, 0, 0, 0) };
        info.Children.Add(T(t.Title, 14, playing ? Accent : QualityBrush(t.Quality), FontWeights.Medium));
        var sub = new StackPanel { Orientation = Orientation.Horizontal };
        sub.Children.Add(T(t.IsCatalog ? $"{t.Artist} · Apple Music" : t.Artist, 12, Dim));
        var tag = QualityTag(t.Quality);
        tag.Margin = new Thickness(10, 1, 0, 0);
        tag.VerticalAlignment = VerticalAlignment.Center;
        sub.Children.Add(tag);
        info.Children.Add(sub);
        var dur = T(t.Duration > 0 ? Time(t.Duration) : "", 12, Dim);
        dur.VerticalAlignment = VerticalAlignment.Center;
        dur.Margin = new Thickness(12, 0, 8, 0);
        UIElement end = download != null ? IconBtn(GServer, download, "Télécharger sur le serveur", 15, Accent) : new Border();
        var g = Columns((lead, Auto), (info, Star), (dur, Auto), (end, Auto));
        var row = Clickable(g, play, 6, new Thickness(8, 5, 8, 5));
        row.ContextMenu = TrackMenu(t);
        return row;
    }

    public static ContextMenu TrackMenu(Track t)
    {
        var m = new ContextMenu();
        void Add(string label, Action a) { var i = new MenuItem { Header = label }; i.Click += (_, _) => a(); m.Items.Add(i); }
        Add("Lire ensuite", () => { Player.PlayNext(t); Main.Toast("Lira ensuite : " + t.Title); });
        Add("Ajouter à la file d'attente", () => { Player.AddToQueue(t); Main.Toast("Ajouté à la file : " + t.Title); });
        if (!t.IsCatalog)
        {
            if (!string.IsNullOrEmpty(t.AlbumId)) Add("Aller à l'album", () => Main.Navigate(() => Album(t.AlbumId)));
            Add("Aller à l'artiste", () => Main.Navigate(async () =>
            {
                var id = string.IsNullOrEmpty(t.ArtistId) ? (await Api.Song(t.Id)).ArtistId : t.ArtistId;
                return await Artist(id);
            }));
            Add(Main.Favorites.Contains(t.Id) ? "Retirer des Favoris" : "Ajouter aux Favoris", () => _ = Main.ToggleFavorite(t.Id, false));
            Add("Voir son spectre", () => SpectrumWindow.Open(t));
            Add("Ajouter à graver (MiniDisc / CD)", () => Main.Toast(NetMd.MiniDiscPage.Add(new[] { t }) > 0 ? "Ajouté à « À graver » : " + t.Title : "Déjà dans « À graver »"));
        }
        else if (!string.IsNullOrEmpty(t.AlbumId)) Add("Voir l'album sur Apple Music", () => Main.Navigate(() => CatalogAlbum(t.AlbumId)));
        return m;
    }

    static UIElement PlayButtons(List<Track> tracks, string? minidiscName = null)
    {
        var sp = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 12, 0, 12) };
        sp.Children.Add(Pill("Lecture", () => Player.PlayList(tracks), true, GPlay));
        var s = Pill("Aléatoire", () => Player.PlayList(tracks, 0, true), false, GShuffle);
        s.Margin = new Thickness(10, 0, 0, 0);
        sp.Children.Add(s);
        if (minidiscName != null && tracks.Any(t => !t.IsCatalog))
        {
            var md = Pill("Graver", () => NetMd.MiniDiscPage.AddAndOpen(tracks, minidiscName), false, GDisc);
            md.Margin = new Thickness(10, 0, 0, 0);
            md.ToolTip = "Ajouter à « À graver » pour un MiniDisc ou un CD audio";
            sp.Children.Add(md);
        }
        return sp;
    }

    static UIElement Tracks(List<Track> tracks, bool numbers = false, List<int>? nums = null)
    {
        var sp = new StackPanel();
        for (var i = 0; i < tracks.Count; i++)
        {
            var idx = i;
            sp.Children.Add(TrackRow(tracks[i], numbers ? nums?[i] ?? i + 1 : null, () => Player.PlayList(tracks, idx)));
        }
        return sp;
    }

    // ---- pages ----

    public static async Task<UIElement> Home()
    {
        var body = PageBody();
        body.Children.Add(Banner("Écouter", null, T(DateTime.Now.ToString("dddd d MMMM", new System.Globalization.CultureInfo("fr-FR")).ToUpper(), 12, Look.Current.HeaderSub)));

        var recentTask = Api.Recent(30);
        var topTask = Safe(() => Api.Playlist("pl-plus-ecoutes"));
        var playlistsTask = Api.Playlists();
        var newestTask = Api.AlbumList("newest", 24);

        var recent = await recentTask;
        if (recent.Count > 0)
        {
            body.Children.Add(Section("Récemment écoutés"));
            var tracks = recent.Select(r => r.Kind == "catalog"
                ? new Track { Id = "apple:" + r.Id, Title = r.Title, Artist = r.Artist, Album = r.Album, AlbumId = r.AlbumId ?? "", Artwork = Api.AppleArtwork(r.Artwork, 300), Duration = (int)r.Duration }
                : new Track { Id = r.Id, Title = r.Title, Artist = r.Artist, Album = r.Album, AlbumId = r.AlbumId ?? "", Duration = (int)r.Duration, Quality = r.Quality ?? "" }).ToList();
            body.Children.Add(Row(tracks.Select((t, i) => AlbumTile(t.Title, t.IsCatalog ? "Apple Music · " + t.Artist : t.Artist, Api.ArtFor(t, 300), t.Quality, () => Player.PlayList(tracks, i), 150))));
        }
        var top = await topTask;
        if (top != null && top.Entry.Count > 0)
        {
            var row = Columns((Section("Les plus écoutés"), Star), (Btn(T("Tout voir", 13, Accent), () => Main.Navigate(() => Playlist("pl-plus-ecoutes"))), Auto));
            body.Children.Add(row);
            var tracks = top.Entry.Select(s => s.ToTrack()).ToList();
            body.Children.Add(Row(tracks.Take(20).Select((t, i) => AlbumTile(t.Title, t.Artist, Api.ArtFor(t, 300), t.Quality, () => Player.PlayList(tracks, i), 150))));
        }
        var pls = await playlistsTask;
        if (pls.Count > 0)
        {
            body.Children.Add(Section("Playlists"));
            body.Children.Add(Row(pls.Select(p => AlbumTile(p.Name, $"{p.SongCount} titres", Api.CoverUrl(p.Id, 300), null, () => Main.Navigate(() => Playlist(p.Id)), 150, PlayPlaylist(p.Id)))));
        }
        var newest = await newestTask;
        if (newest.Count > 0)
        {
            body.Children.Add(Section("Ajouts récents"));
            var g = Grid();
            foreach (var a in newest) g.Children.Add(AlbumTile(a.Name, a.Artist, Api.CoverUrl(a.Id, 300), a.Quality, () => Main.Navigate(() => Album(a.Id)), play: PlayAlbum(a.Id)));
            body.Children.Add(g);
        }
        return Scroll(body);
    }

    static async Task<T?> Safe<T>(Func<Task<T>> f) where T : class { try { return await f(); } catch { return null; } }

    public static async Task<UIElement> Playlists()
    {
        var pls = await Api.Playlists();
        var body = PageBody();
        body.Children.Add(Header("Playlists", $"{pls.Count} playlists", back: false));
        var g = Grid();
        foreach (var p in pls) g.Children.Add(AlbumTile(p.Name, p.Smart ? $"Intelligente · {p.SongCount} titres" : $"{p.SongCount} titres", Api.CoverUrl(p.Id, 300), null, () => Main.Navigate(() => Playlist(p.Id)), play: PlayPlaylist(p.Id)));
        body.Children.Add(g);
        return Scroll(body);
    }

    /// <summary>Every album: the copy kept on the PC is shown at once, the server's list replaces it if it changed.</summary>
    public static async Task<UIElement> Albums()
    {
        Action<List<Album>>? update = null;
        var all = await LocalCache.Load("albums", AllAlbums, fresh => update?.Invoke(fresh));
        return AlbumGrid("Albums", all, back: false, out update);
    }

    static async Task<List<Album>> AllAlbums()
    {
        var all = new List<Album>();
        for (var offset = 0; ; offset += 500)
        {
            var page = await Api.AlbumList("alphabeticalByArtist", 500, offset);
            all.AddRange(page);
            if (page.Count < 500) break;
        }
        foreach (var a in all) a.Song = new();
        // artist A→Z, then that artist's albums A→Z (accents and case ignored)
        var cmp = StringComparer.Create(new System.Globalization.CultureInfo("fr-FR"), System.Globalization.CompareOptions.IgnoreCase | System.Globalization.CompareOptions.IgnoreNonSpace);
        return all.OrderBy(a => a.Artist, cmp).ThenBy(a => a.Name, cmp).ToList();
    }

    public static async Task<UIElement> FavoriteAlbums()
    {
        Action<List<Album>>? update = null;
        var all = await LocalCache.Load("starred-albums", Api.StarredAlbums, fresh => update?.Invoke(fresh));
        var list = AlbumGrid("Albums préférés", all, back: false, out update, empty: "Clique sur le cœur d'un album pour l'ajouter ici");
        ((FrameworkElement)list).Tag = MainWindow.NotKept; // a heart may change on the album's page
        return list;
    }

    static UIElement AlbumGrid(string title, List<Album> albums, bool back, string? empty = null) =>
        AlbumGrid(title, albums, back, out _, empty);

    /// <summary>Albums by rows of tiles in a virtualized list, so thousands of albums scroll smoothly.</summary>
    static UIElement AlbumGrid(string title, List<Album> albums, bool back, out Action<List<Album>> update, string? empty = null)
    {
        var list = VirtualList();
        var lastPer = 0;
        void Fill()
        {
            list.Items.Clear();
            list.Items.Add(ListHeader(title, $"{albums.Count} albums", back));
            if (albums.Count == 0 && empty != null) list.Items.Add(new Border { Padding = new Thickness(32, 0, 32, 0), Child = T(empty, 14, Dim) });
            var per = Math.Max(1, (int)((list.ActualWidth - 60) / 190));
            for (var i = 0; i < albums.Count; i += per)
            {
                // the tiles (and their covers) are only made for the rows on screen
                var chunk = albums.GetRange(i, Math.Min(per, albums.Count - i));
                list.Items.Add(new LazyRow(() =>
                {
                    var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(26, 0, 0, 0) };
                    foreach (var a in chunk)
                        row.Children.Add(AlbumTile(a.Name, a.Artist, Api.CoverUrl(a.Id, 300), a.Quality, () => Main.Navigate(() => Album(a.Id)), play: PlayAlbum(a.Id)));
                    return row;
                }, 238));
            }
        }
        update = fresh =>
        {
            KeepPlace(list, () => { albums = fresh; if (lastPer > 0) Fill(); });
        };
        list.SizeChanged += (_, _) =>
        {
            var per = Math.Max(1, (int)((list.ActualWidth - 60) / 190));
            if (per == lastPer) return;
            // Another width: the same albums stay on screen
            var top = list.FindVisualScroll()?.VerticalOffset ?? 0;
            var kept = top > 1 && lastPer > 0 ? 1 + (top - 1) * lastPer / per : top;
            lastPer = per;
            Fill();
            if (kept > 0) list.Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, () => list.FindVisualScroll()?.ScrollToVerticalOffset(kept));
        };
        return list;
    }

    public static Style PlainItem()
    {
        var s = new Style(typeof(ListBoxItem));
        var t = new ControlTemplate(typeof(ListBoxItem));
        t.VisualTree = new FrameworkElementFactory(typeof(ContentPresenter));
        s.Setters.Add(new Setter(Control.TemplateProperty, t));
        s.Setters.Add(new Setter(UIElement.FocusableProperty, false));
        return s;
    }

    public static async Task<UIElement> Artists()
    {
        var list = VirtualList();
        void Fill(List<Artist> all)
        {
            var artists = all.OrderBy(a => a.Name, StringComparer.CurrentCultureIgnoreCase).ToList();
            list.Items.Clear();
            list.Items.Add(ListHeader("Artistes", $"{artists.Count} artistes"));
            foreach (var a in artists)
                list.Items.Add(new LazyRow(() => Clickable(
                    Columns((T(a.Name, 15), Star), (T(a.AlbumCount > 0 ? $"{a.AlbumCount} albums" : "", 12, Dim), Auto)),
                    () => Main.Navigate(() => Artist(a.Id)), 6, new Thickness(10, 9, 10, 9)), 38) { Margin = new Thickness(24, 0, 24, 0) });
        }
        Fill(await LocalCache.Load("artists", Api.Artists, fresh => KeepPlace(list, () => Fill(fresh))));
        return list;
    }

    public static async Task<UIElement> Songs()
    {
        var body = PageBody();
        body.Children.Add(Header("Titres", null, back: false));
        var songs = new List<Track>();
        var list = new StackPanel();
        body.Children.Add(PlayButtonsLazy(songs));
        body.Children.Add(list);
        Button? more = null;
        async Task LoadMore()
        {
            var page = await Api.AllSongs(300, songs.Count);
            var start = songs.Count;
            songs.AddRange(page.Select(s => s.ToTrack()));
            for (var i = start; i < songs.Count; i++)
            {
                var idx = i;
                list.Children.Add(TrackRow(songs[i], null, () => Player.PlayList(songs, idx)));
            }
            if (more != null) more.Visibility = page.Count < 300 ? Visibility.Collapsed : Visibility.Visible;
        }
        more = Pill("Afficher plus", () => _ = LoadMore());
        more.HorizontalAlignment = HorizontalAlignment.Left;
        more.Margin = new Thickness(0, 12, 0, 0);
        await LoadMore();
        body.Children.Add(more);
        return Scroll(body);
    }

    static UIElement PlayButtonsLazy(List<Track> tracks)
    {
        var sp = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 12) };
        // Shuffle over the whole library: a random selection from the server
        sp.Children.Add(Pill("Aléatoire sur toute la bibliothèque", async () =>
        {
            try { Player.PlayList((await Api.RandomSongs(300)).Select(s => s.ToTrack()).ToList()); }
            catch (Exception e) { Main.Toast(e.Message); }
        }, true, GShuffle));
        return sp;
    }

    public static async Task<UIElement> Playlist(string id)
    {
        var p = await Api.Playlist(id);
        var tracks = p.Entry.Select(s => s.ToTrack()).ToList();
        var body = PageBody();
        body.Children.Add(BackButton());
        var head = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(24, 0, 0, 0) };
        head.Children.Add(T(p.Smart ? "PLAYLIST INTELLIGENTE" : "PLAYLIST", 12, Dim, FontWeights.SemiBold));
        head.Children.Add(H(p.Name, 30));
        head.Children.Add(T($"{tracks.Count} titres · {Time(p.Duration)}", 14, Dim));
        head.Children.Add(PlayButtons(tracks, p.Name));
        body.Children.Add(Columns((Cover(Api.CoverUrl(p.Id, 500), 200, 10), Auto), (head, Star)));
        body.Children.Add(new Border { Height = 12 });
        body.Children.Add(Tracks(tracks));
        return Scroll(body);
    }

    public static async Task<UIElement> Album(string id)
    {
        UIElement? shown = null;
        var a = await LocalCache.Load("album:" + id, () => Api.Album(id), _ => { if (shown != null) Main.ReloadIfShowing(shown); });
        var tracks = a.Song.Select(s => s.ToTrack()).ToList();
        var body = PageBody();
        body.Children.Add(BackButton());
        var head = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(24, 0, 0, 0) };
        head.Children.Add(H(a.Name, 30, wrap: true));
        var artist = T(a.Artist, 18, Accent, FontWeights.SemiBold);
        artist.Cursor = Cursors.Hand;
        artist.MouseLeftButtonUp += (_, _) => Main.Navigate(() => Artist(a.ArtistId));
        head.Children.Add(artist);
        var first = a.Song.FirstOrDefault(s => s.Quality == a.Quality);
        var albumTag = QualityTag(a.Quality, QualityLabel(a.Quality, first?.BitDepth ?? 0, first?.SamplingRate ?? 0, first?.Suffix ?? "", first?.BitRate ?? 0));
        albumTag.Margin = new Thickness(0, 4, 0, 6);
        head.Children.Add(albumTag);
        var meta = new StackPanel { Orientation = Orientation.Horizontal };
        meta.Children.Add(T(string.Join(" · ", new[] { a.Year > 0 ? a.Year.ToString() : null, $"{a.SongCount} titres", Time(a.Duration) }.Where(x => x != null)), 14, Dim));
        var fav = Main.FavoriteAlbums.Contains(a.Id);
        var heart = Icon(fav ? GHeartFill : GHeart, 16, fav ? Accent : Dim);
        var heartBtn = Btn(heart, async () =>
        {
            await Main.ToggleFavorite(a.Id, true);
            var on = Main.FavoriteAlbums.Contains(a.Id);
            heart.Text = on ? GHeartFill : GHeart;
            heart.Foreground = on ? Accent : Dim;
        }, "Album préféré");
        heartBtn.Margin = new Thickness(8, -6, 0, -6);
        meta.Children.Add(heartBtn);
        head.Children.Add(meta);
        head.Children.Add(PlayButtons(tracks, a.Name));
        body.Children.Add(Columns((Cover(Api.CoverUrl(a.Id, 600), 220, 10), Auto), (head, Star)));
        body.Children.Add(new Border { Height = 12 });
        // An album plays in order: numbers instead of covers
        body.Children.Add(Tracks(tracks, true, a.Song.Select(s => s.Track).ToList()));
        return shown = Scroll(body);
    }

    public static async Task<UIElement> Artist(string id)
    {
        var a = await Api.Artist(id);
        var body = PageBody();
        // Like Apple Music: the artist's photo across the top, the name over it
        var photo = new Image { Stretch = Stretch.UniformToFill, Height = 320 };
        var top = new Grid { Height = 320, Margin = new Thickness(-32, -24, -32, 12), ClipToBounds = true };
        top.Children.Add(photo);
        top.Children.Add(new Border
        {
            Background = new LinearGradientBrush(new GradientStopCollection
            {
                new GradientStop(Color.FromArgb(90, 0, 0, 0), 0), new GradientStop(Colors.Transparent, 0.3),
                new GradientStop(Colors.Transparent, 0.55), new GradientStop(((SolidColorBrush)Bg).Color, 1),
            }, 90),
        });
        var name = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(32, 0, 0, 14) };
        name.Children.Add(H(a.Name, 40));
        name.Children.Add(T(string.Join(" · ", ByKind(a.Album).Select(k => $"{k.list.Count} " + (k.list.Count > 1 ? k.many : k.one))), 14, Dim));
        top.Children.Add(name);
        var back = BackButton();
        ((FrameworkElement)back).Margin = new Thickness(24, 16, 0, 0);
        ((FrameworkElement)back).VerticalAlignment = VerticalAlignment.Top;
        top.Children.Add(back);
        photo.ImageFailed += (_, _) => { top.Height = 170; photo.Visibility = Visibility.Collapsed; };
        SetSource(photo, Api.ArtistImageUrl(a.Id), 1400);
        body.Children.Add(top);
        var sp = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 8) };
        sp.Children.Add(Pill("Lecture", () => _ = PlayAlbums(a.Album, false), true, GPlay));
        var shuffle = Pill("Aléatoire", () => _ = PlayAlbums(a.Album, true), false, GShuffle);
        shuffle.Margin = new Thickness(10, 0, 0, 0);
        sp.Children.Add(shuffle);
        body.Children.Add(sp);
        // Sorted like the folders: Albums, Singles, Compilations
        foreach (var k in ByKind(a.Album))
        {
            body.Children.Add(Section(k.title));
            var g = Grid();
            foreach (var al in k.list) g.Children.Add(AlbumTile(al.Name, al.Year > 0 ? al.Year.ToString() : null, Api.CoverUrl(al.Id, 300), al.Quality, () => Main.Navigate(() => Album(al.Id)), play: PlayAlbum(al.Id)));
            body.Children.Add(g);
        }
        return Scroll(body);
    }

    static List<(string title, string one, string many, List<Album> list)> ByKind(List<Album> all) => new List<(string title, string one, string many, List<Album> list)>
    {
        ("Albums", "album", "albums", all.Where(a => a.Kind is not ("single" or "compilation")).ToList()),
        ("Singles et EP", "single", "singles", all.Where(a => a.Kind == "single").ToList()),
        ("Compilations", "compilation", "compilations", all.Where(a => a.Kind == "compilation").ToList()),
    }.Where(k => k.list.Count > 0).ToList();

    static async Task PlayAlbums(List<Album> albums, bool shuffle)
    {
        try
        {
            var all = new List<Track>();
            foreach (var al in albums) all.AddRange((await Api.Album(al.Id)).Song.Select(s => s.ToTrack()));
            Player.PlayList(all, 0, shuffle);
        }
        catch (Exception e) { Main.Toast(e.Message); }
    }

    // ---- search: the library and Apple Music ----

    public static async Task<UIElement> Search(string q)
    {
        var libTask = Api.Search(q);
        var catTask = Safe(() => Api.CatalogSearch(q));
        var body = PageBody();
        body.Children.Add(Header($"« {q} »", null, back: true));
        var (artists, albums, songs) = await libTask;
        body.Children.Add(Section("Ta bibliothèque"));
        if (artists.Count + albums.Count + songs.Count == 0) body.Children.Add(T("Rien dans ta bibliothèque", 14, Dim));
        if (artists.Count > 0)
        {
            body.Children.Add(Kind("Artistes"));
            body.Children.Add(Row(artists.Select(a => ArtistTile(a.Name, Api.ArtistImageUrl(a.Id), () => Main.Navigate(() => Artist(a.Id))))));
        }
        foreach (var k in ByKind(albums))
        {
            body.Children.Add(Kind(k.title));
            body.Children.Add(Row(k.list.Select(a => AlbumTile(a.Name, a.Artist, Api.CoverUrl(a.Id, 300), a.Quality, () => Main.Navigate(() => Album(a.Id)), 140, PlayAlbum(a.Id), square: true))));
        }
        if (songs.Count > 0) body.Children.Add(Kind("Titres"));
        var lib = songs.Select(s => s.ToTrack()).ToList();
        body.Children.Add(Tracks(lib));

        body.Children.Add(Section("Apple Music"));
        var cat = await catTask;
        if (cat == null) { body.Children.Add(T("Apple Music indisponible", 14, Dim)); return Scroll(body); }
        if (cat.Artists.Count > 0) body.Children.Add(Row(cat.Artists.Take(10).Select(a => ArtistTile(a.Name, Api.AppleArtwork(a.ArtworkTemplate, 300), () => Main.Navigate(() => CatalogArtist(a.Id))))));
        if (cat.Albums.Count > 0)
            body.Children.Add(Row(cat.Albums.Select(a => AlbumTile(a.Name, a.ArtistLine, Api.AppleArtwork(a.ArtworkTemplate, 300), null,
                () => Main.Navigate(() => CatalogAlbum(a.Id)), 140, PlayCatalogAlbum(a), square: true))));
        var ctracks = cat.Songs.Select(s => s.ToTrack()).ToList();
        var list = new StackPanel();
        for (var i = 0; i < ctracks.Count; i++)
        {
            var idx = i;
            var s = cat.Songs[i];
            list.Children.Add(TrackRow(ctracks[i], null, () => Player.PlayList(ctracks, idx),
                s.InLibrary ? null : () => _ = DownloadToServer("song", s.Id, s.AlbumId)));
        }
        body.Children.Add(list);
        return Scroll(body);
    }

    static async Task DownloadToServer(string type, string id, string? albumId = null)
    {
        try { await Api.Download(type, id, albumId); Main.Toast("Téléchargement lancé sur le serveur : il arrivera dans ta bibliothèque"); }
        catch (Exception e) { Main.Toast("Téléchargement impossible : " + e.Message); }
    }

    public static async Task<UIElement> CatalogAlbum(string id)
    {
        var a = await Api.CatalogAlbum(id) ?? throw new ApiException("Album introuvable");
        _ = Safe(async () => { await Api.CatalogPrepare(a.Tracks.Select(x => { x.AlbumId ??= a.Id; return x; }).ToList()); return ""; });
        var tracks = CatalogAlbumTracks(a);
        var body = PageBody();
        body.Children.Add(BackButton());
        var head = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(24, 0, 0, 0) };
        head.Children.Add(T("APPLE MUSIC", 12, Dim, FontWeights.SemiBold));
        head.Children.Add(H(a.Name, 30, wrap: true));
        var artistName = T(a.ArtistName, 18, Accent, FontWeights.SemiBold);
        head.Children.Add(a.ArtistId != null ? Clickable(artistName, () => Main.Navigate(() => CatalogArtist(a.ArtistId)), 6, new Thickness(0)) : artistName);
        head.Children.Add(T(string.Join(" · ", new[] { a.Year, $"{tracks.Count} titres" }.Where(x => !string.IsNullOrEmpty(x))), 14, Dim));
        if (a.HasAtmos)
        {
            var atmos = new Border { Background = CardHover, CornerRadius = new CornerRadius(5), Padding = new Thickness(8, 2, 8, 3), Margin = new Thickness(0, 6, 0, 0), HorizontalAlignment = HorizontalAlignment.Left,
                Child = T("Dolby Atmos", 12, Text, FontWeights.SemiBold), ToolTip = "Un cœur sur un titre télécharge aussi cette version, dans « Mes Dolby Atmos »" };
            head.Children.Add(atmos);
        }
        var buttons = (StackPanel)PlayButtons(tracks);
        var dl = Pill(a.InLibrary ? "Déjà dans ma bibliothèque" : "Télécharger l'album sur le serveur", () => { if (!a.InLibrary) _ = DownloadToServer("album", a.Id); }, false, GServer);
        dl.Margin = new Thickness(10, 0, 0, 0);
        dl.IsEnabled = !a.InLibrary;
        buttons.Children.Add(dl);
        head.Children.Add(buttons);
        body.Children.Add(Columns((Img(Api.AppleArtwork(a.ArtworkTemplate, 600), 220, 10), Auto), (head, Star)));
        body.Children.Add(new Border { Height = 12 });
        var list = new StackPanel();
        for (var i = 0; i < tracks.Count; i++)
        {
            var idx = i;
            var s = a.Tracks[i];
            list.Children.Add(TrackRow(tracks[i], i + 1, () => Player.PlayList(tracks, idx), s.InLibrary ? null : () => _ = DownloadToServer("song", s.Id, a.Id)));
        }
        body.Children.Add(list);
        return Scroll(body);
    }

    // ---- Apple Music: home, playlists, artists (like the phone) ----

    /// <summary>An artist: the photo in a circle, bigger than the covers, so that it is not taken for an album.</summary>
    static FrameworkElement ArtistTile(string name, string? photo, Action open)
    {
        const double size = 170;
        var round = new Grid { Width = size, Height = size };
        round.Children.Add(new System.Windows.Shapes.Ellipse { Fill = CardHover });
        round.Children.Add(Icon(GPerson, 56, Dim)); // seen while the photo loads, or when Apple Music has none
        round.Children.Add(Img(photo, size, size / 2));
        var sp = new StackPanel { Width = size };
        sp.Children.Add(round);
        var t = T(name, 15, Text, FontWeights.Bold, wrap: true);
        t.TextAlignment = TextAlignment.Center;
        t.Margin = new Thickness(0, 8, 0, 0);
        sp.Children.Add(t);
        var c = Clickable(sp, open, 10, new Thickness(6));
        c.Margin = new Thickness(0, 0, 8, 8);
        return c;
    }

    /// <summary>What a row of the search holds: artists, albums, singles...</summary>
    static TextBlock Kind(string text)
    {
        var t = T(text, 15, Dim, FontWeights.SemiBold);
        t.Margin = new Thickness(6, 10, 0, 6);
        return t;
    }

    static FrameworkElement PlaylistTile(CatalogPlaylist p) =>
        AlbumTile(p.Name, p.CuratorName, Api.AppleArtwork(p.ArtworkTemplate, 300), null, () => Main.Navigate(() => CatalogPlaylist(p.Id)), 150, PlayCatalogPlaylist(p.Id));

    static StackPanel CatalogTracks(List<CatalogSong> songs, bool numbers = false)
    {
        var tracks = songs.Select(x => x.ToTrack()).ToList();
        var list = new StackPanel();
        for (var i = 0; i < tracks.Count; i++)
        {
            var idx = i;
            var s = songs[i];
            list.Children.Add(TrackRow(tracks[i], numbers ? i + 1 : null, () => Player.PlayList(tracks, idx),
                s.InLibrary ? null : () => _ = DownloadToServer("song", s.Id, s.AlbumId)));
        }
        return list;
    }

    static Discover? discoverCache;
    static DateTime discoverAt;

    /// <summary>Apple Music's home: top songs, top albums, playlists of the moment, playlists by mood.</summary>
    public static async Task<UIElement> Discover()
    {
        var body = PageBody();
        body.Children.Add(Header("Apple Music", "Les tops du moment et les playlists", back: false));
        if (discoverCache == null || DateTime.Now - discoverAt > TimeSpan.FromHours(1))
        {
            discoverCache = await Api.Discover();
            discoverAt = DateTime.Now;
        }
        var d = discoverCache;
        if (d.TopSongs.Count > 0)
        {
            body.Children.Add(Section("Top titres du moment"));
            var top = d.TopSongs.Take(10).ToList();
            body.Children.Add(CatalogTracks(top, numbers: true));
        }
        if (d.TopAlbums.Count > 0)
        {
            body.Children.Add(Section("Top albums"));
            body.Children.Add(Row(d.TopAlbums.Select(a => AlbumTile(a.Name, a.ArtistLine, Api.AppleArtwork(a.ArtworkTemplate, 300), null,
                () => Main.Navigate(() => a.InLibrary && a.LibraryId != null ? Album(a.LibraryId) : CatalogAlbum(a.Id)), 150, PlayCatalogAlbum(a)))));
        }
        foreach (var (title, list) in new[] { ("Playlists du moment", d.TopPlaylists) }.Concat(d.Moods.Select(m => (m.Title, m.Playlists))))
        {
            if (list.Count == 0) continue;
            body.Children.Add(Section(title));
            body.Children.Add(Row(list.Select(PlaylistTile)));
        }
        return Scroll(body);
    }

    public static async Task<UIElement> CatalogPlaylist(string id)
    {
        var p = await Api.CatalogPlaylist(id) ?? throw new ApiException("Playlist introuvable");
        _ = Safe(async () => { await Api.CatalogPrepare(p.Tracks); return ""; });
        var tracks = p.Tracks.Select(x => x.ToTrack()).ToList();
        var body = PageBody();
        body.Children.Add(BackButton());
        var head = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(24, 0, 0, 0) };
        head.Children.Add(T("PLAYLIST APPLE MUSIC", 12, Dim, FontWeights.SemiBold));
        head.Children.Add(H(p.Name, 30, wrap: true));
        head.Children.Add(T(p.CuratorName, 18, Accent, FontWeights.SemiBold));
        head.Children.Add(T($"{tracks.Count} titres", 14, Dim));
        if (p.Description.Length > 0) head.Children.Add(T(p.Description, 13, Dim, wrap: true));
        var buttons = (StackPanel)PlayButtons(tracks);
        var dl = Pill("Télécharger la playlist sur le serveur", () => _ = DownloadToServer("playlist", p.Id), false, GServer);
        dl.Margin = new Thickness(10, 0, 0, 0);
        buttons.Children.Add(dl);
        head.Children.Add(buttons);
        body.Children.Add(Columns((Img(Api.AppleArtwork(p.ArtworkTemplate, 600), 220, 10), Auto), (head, Star)));
        body.Children.Add(new Border { Height = 12 });
        body.Children.Add(CatalogTracks(p.Tracks));
        return Scroll(body);
    }

    /// <summary>An Apple Music artist: photo, top songs, albums, singles.</summary>
    public static async Task<UIElement> CatalogArtist(string id)
    {
        var pageTask = Api.CatalogArtist(id);
        var topTask = Safe(() => Api.CatalogArtistTop(id));
        var p = await pageTask;
        var body = PageBody();
        body.Children.Add(BackButton());
        var head = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(24, 0, 0, 0) };
        head.Children.Add(T("ARTISTE · APPLE MUSIC", 12, Dim, FontWeights.SemiBold));
        head.Children.Add(H(p.Artist?.Name ?? "", 34, wrap: true));
        var top = await topTask ?? new List<CatalogSong>();
        _ = Safe(async () => { await Api.CatalogPrepare(top); return ""; });
        if (top.Count > 0) head.Children.Add(PlayButtons(top.Select(x => x.ToTrack()).ToList()));
        body.Children.Add(Columns((Img(Api.AppleArtwork(p.Artist?.ArtworkTemplate, 600), 220, 110), Auto), (head, Star)));
        if (top.Count > 0)
        {
            body.Children.Add(Section("Classement des morceaux"));
            body.Children.Add(CatalogTracks(top.Take(10).ToList(), numbers: true));
        }
        foreach (var (title, list) in new[] { ("Albums", p.Albums.Where(a => !a.IsSingle).ToList()), ("Singles et EP", p.Albums.Where(a => a.IsSingle).ToList()) })
        {
            if (list.Count == 0) continue;
            body.Children.Add(Section(title));
            body.Children.Add(Row(list.Select(a => AlbumTile(a.Name, a.Year, Api.AppleArtwork(a.ArtworkTemplate, 300), null,
                () => Main.Navigate(() => a.InLibrary && a.LibraryId != null ? Album(a.LibraryId) : CatalogAlbum(a.Id)), 150, PlayCatalogAlbum(a)))));
        }
        return Scroll(body);
    }
}

/// <summary>A list row made only when it comes on screen (a list of thousands of albums would otherwise make every tile and load every cover).</summary>
public class LazyRow : ContentControl
{
    public LazyRow(Func<UIElement> make, double height)
    {
        MinHeight = height;
        Loaded += (_, _) => { Content ??= make(); };
    }
}

public static class VisualExtensions
{
    public static ScrollViewer? FindVisualScroll(this DependencyObject d)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(d); i++)
        {
            var c = VisualTreeHelper.GetChild(d, i);
            if (c is ScrollViewer sv) return sv;
            if (c.FindVisualScroll() is { } found) return found;
        }
        return null;
    }
}
