using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using static Sillon.Ui;

namespace Sillon;

/// <summary>
/// The big player over the whole window, like the phone's: the cover, or the object of the song's quality (record,
/// CD, cassette), on the colours of the cover; lyrics on the right. Escape or the arrow closes it.
/// </summary>
public sealed class FullPlayer : Grid
{
    static readonly Brush Ink = Brushes.White, Soft = Hex("#B8FFFFFF"), Faint = Hex("#40FFFFFF");
    readonly Player player;
    readonly MainWindow main;
    readonly Grid stage = new();
    readonly TextBlock title, artist, spec, elapsed = T("0:00", 12, Soft), remaining = T("0:00", 12, Soft);
    readonly TextBlock play = Icon(GPlay, 26, Brushes.Black), shuffle = Icon(GShuffle, 17, Soft), repeat = Icon(GRepeat, 17, Soft), heart = Icon(GHeart, 18, Soft);
    readonly TextBlock lyricsIcon = Icon(GLyrics, 18, Soft);
    readonly Slider seek = new() { Minimum = 0, Maximum = 1 };
    readonly ContentControl lyricsBox = new() { Margin = new Thickness(0, 0, 0, 18) };
    readonly RowDefinition lyricsRow = new() { Height = new GridLength(0) };
    readonly TextBlock skinLabel = T("", 13, Soft, FontWeights.SemiBold);
    SpinObject? obj;
    readonly RowDefinition padding = new() { Height = new GridLength(0) };
    /// <summary>Room left at the top for the buttons of the window.</summary>
    public double Padding { set => padding.Height = new GridLength(value); }
    string shown = "";
    bool dragging;
    Color high = Color.FromRgb(70, 60, 60), low = Color.FromRgb(24, 20, 22);

    static bool Objet => App.Settings.PlayerSkin != "original";

    public FullPlayer(Player player, MainWindow main)
    {
        this.player = player;
        this.main = main;
        Background = Brushes.Black;
        Focusable = true; FocusVisualStyle = null;
        // white on the dark colours of the cover, whatever the theme
        Resources["FillB"] = Brushes.White; Resources["TrackB"] = Faint; Resources["ThumbB"] = Faint;
        title = H("", 34, Ink, true); title.MaxHeight = 130;
        artist = T("", 20, Soft); spec = T("", 11.5, Soft, FontWeights.SemiBold);

        RowDefinitions.Add(padding);
        RowDefinitions.Add(new RowDefinition { Height = Auto });
        RowDefinitions.Add(new RowDefinition { Height = Star });
        var top = new DockPanel { Margin = new Thickness(18, 14, 18, 0), LastChildFill = false };
        var close = IconBtn("\uE70D", main.CloseFull, "Fermer (Échap)", 18, Ink);
        DockPanel.SetDock(close, Dock.Left);
        top.Children.Add(close);
        var screen = IconBtn(GExpand, main.ToggleFullScreen, "Plein écran (F11)", 16, Ink);
        DockPanel.SetDock(screen, Dock.Right);
        top.Children.Add(screen);
        var skin = Btn(skinLabel, () => { App.Settings.PlayerSkin = Objet ? "original" : "objet"; App.Settings.Save(); shown = ""; Refresh(); }, "Choisir entre la pochette et l'objet de la qualité du titre", 8);
        DockPanel.SetDock(skin, Dock.Right);
        top.Children.Add(skin);
        SetRow(top, 1);
        Children.Add(top);

        var right = new Grid { Margin = new Thickness(0, 10, 56, 40), MaxWidth = 520 };
        right.RowDefinitions.Add(lyricsRow);
        right.RowDefinitions.Add(new RowDefinition { Height = Auto });
        right.Children.Add(lyricsBox);
        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        title.Cursor = artist.Cursor = Cursors.Hand;
        title.MouseLeftButtonUp += (_, _) => { main.CloseFull(); main.ShowAlbumOfCurrent(); };
        artist.MouseLeftButtonUp += (_, _) => { main.CloseFull(); main.ShowArtistOfCurrent(); };
        info.Children.Add(title); info.Children.Add(artist);
        spec.Margin = new Thickness(0, 10, 0, 18);
        info.Children.Add(spec);
        seek.AddHandler(Thumb.DragStartedEvent, new DragStartedEventHandler((_, _) => dragging = true));
        seek.AddHandler(Thumb.DragCompletedEvent, new DragCompletedEventHandler((_, _) => { dragging = false; player.Seek(TimeSpan.FromSeconds(seek.Value)); }));
        seek.PreviewMouseLeftButtonUp += (_, _) => { if (!dragging) player.Seek(TimeSpan.FromSeconds(seek.Value)); };
        info.Children.Add(seek);
        remaining.HorizontalAlignment = HorizontalAlignment.Right;
        info.Children.Add(Columns((elapsed, Star), (remaining, Auto)));

        var playBtn = Btn(play, player.Toggle, "Lecture / pause (Espace)", 10, Brushes.White, 34);
        playBtn.Width = playBtn.Height = 68; playBtn.Margin = new Thickness(22, 0, 22, 0);
        var controls = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 16, 0, 8) };
        controls.Children.Add(Btn(shuffle, player.ToggleShuffle, "Aléatoire", 10));
        controls.Children.Add(IconBtn(GPrev, player.Previous, "Précédent", 26, Ink));
        controls.Children.Add(playBtn);
        controls.Children.Add(IconBtn(GNext, () => player.Next(), "Suivant", 26, Ink));
        controls.Children.Add(Btn(repeat, player.CycleRepeat, "Répéter", 10));
        info.Children.Add(controls);
        var tools = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
        tools.Children.Add(Btn(heart, main.HeartCurrent, "Favori", 12));
        tools.Children.Add(Btn(lyricsIcon, () => ShowLyrics(lyricsBox.Content == null), "Paroles", 12));
        tools.Children.Add(IconBtn(GQueue, () => { main.CloseFull(); main.OpenPanel("queue"); }, "À suivre", 18, Soft));
        tools.Children.Add(IconBtn("\uE9D9", () => { if (player.Current is { } t) SpectrumWindow.Open(t); }, "Voir son spectre", 18, Soft));
        info.Children.Add(tools);
        SetRow(info, 1);
        right.Children.Add(info);
        right.VerticalAlignment = VerticalAlignment.Center;

        stage.Margin = new Thickness(56, 10, 56, 46);
        var body = Columns((stage, new GridLength(5, GridUnitType.Star)), (right, new GridLength(4, GridUnitType.Star)));
        SetRow(body, 2);
        Children.Add(body);
        Refresh();
    }

    void ShowLyrics(bool on)
    {
        lyricsBox.Content = on ? new LyricsPanel(player, Ink) : null;
        lyricsRow.Height = on ? Star : new GridLength(0);
        ((Grid)lyricsBox.Parent).VerticalAlignment = on ? VerticalAlignment.Stretch : VerticalAlignment.Center;
        lyricsIcon.Foreground = on ? Ink : Soft;
    }

    public void Refresh()
    {
        var t = player.Current;
        title.Text = Up(t?.Title ?? "Rien en lecture", Look.Current.Upper);
        artist.Text = t?.Artist ?? "";
        var label = t == null ? null : t.IsCatalog ? "Apple Music" : QualityLabel(t.Quality);
        spec.Text = (label?.ToUpperInvariant() ?? "") + (player.Engine.OutputInfo.Length > 0 ? (label != null ? "   ·   " : "") + player.Engine.OutputInfo : "");
        play.Text = player.IsPlaying ? GPause : GPlay;
        shuffle.Foreground = player.Shuffle ? Ink : Soft; shuffle.Opacity = player.Shuffle ? 1 : 0.6;
        repeat.Text = player.Repeat == 2 ? GRepeatOne : GRepeat;
        repeat.Foreground = player.Repeat > 0 ? Ink : Soft; repeat.Opacity = player.Repeat > 0 ? 1 : 0.6;
        var fav = t != null && main.Favorites.Contains(t.Id);
        heart.Text = fav ? GHeartFill : GHeart;
        heart.Foreground = fav ? Hex("#FF4D6D") : Soft;
        skinLabel.Text = Objet ? "Voir la pochette" : "Voir l'objet";
        var key = (t?.Id ?? "") + "|" + (t?.Quality ?? "") + "|" + Objet;
        if (key != shown) { shown = key; _ = ShowTrack(t, key); }
        RefreshPosition();
    }

    async Task ShowTrack(Track? t, string key)
    {
        stage.Children.Clear();
        obj = null;
        if (t == null) return;
        var url = App.Api.ArtFor(t, 1000);
        FrameworkElement made;
        Image? picture = null;
        if (Objet)
        {
            obj = SpinObject.For(t);
            obj.Set(t, null);
            obj.Margin = new Thickness(4, 4, 24, 14);
            made = new Viewbox { Child = obj, Stretch = Stretch.Uniform, MaxWidth = 900, MaxHeight = 900 };
        }
        else
        {
            var g = new Grid { Width = 500, Height = 500 };
            picture = new Image { Stretch = Stretch.UniformToFill, Width = 500, Height = 500, Clip = new RectangleGeometry(new Rect(0, 0, 500, 500), 14, 14) };
            g.Children.Add(new Border { CornerRadius = new CornerRadius(14), Background = Hex("#30FFFFFF"), Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 40, ShadowDepth = 12, Direction = 270, Opacity = 0.5 } });
            g.Children.Add(picture);
            made = new Viewbox { Child = g, Stretch = Stretch.Uniform, MaxWidth = 900, MaxHeight = 900 };
        }
        stage.Children.Add(made);
        RefreshPosition();
        if (string.IsNullOrEmpty(url) || !LocalCache.IsWeb(url)) return;
        var art = await LocalCache.Cover(url, 1000);
        if (shown != key || art == null) return;
        obj?.Set(t, art);
        if (picture != null) picture.Source = art;
        (high, low) = Colors2(art);
        Paint();
    }

    /// <summary>The colours of the top and of the bottom of the cover, darkened so that white stays readable.</summary>
    static (Color, Color) Colors2(BitmapSource art)
    {
        try
        {
            var small = new FormatConvertedBitmap(new TransformedBitmap(art, new ScaleTransform(16.0 / art.PixelWidth, 16.0 / art.PixelHeight)), PixelFormats.Bgra32, null, 0);
            int w = small.PixelWidth, h = small.PixelHeight;
            var px = new byte[w * h * 4];
            small.CopyPixels(px, w * 4, 0);
            Color Avg(int from, int to)
            {
                double r = 0, g = 0, b = 0, n = 0;
                for (var i = from * w; i < to * w; i++)
                {
                    double B = px[i * 4], G = px[i * 4 + 1], R = px[i * 4 + 2];
                    var sat = 0.15 + (Math.Max(R, Math.Max(G, B)) - Math.Min(R, Math.Min(G, B))) / 255; // vivid pixels count more
                    r += R * sat; g += G * sat; b += B * sat; n += sat;
                }
                return Color.FromRgb((byte)(r / n), (byte)(g / n), (byte)(b / n));
            }
            return (Avg(0, h / 2), Avg(h / 2, h));
        }
        catch { return (Color.FromRgb(70, 60, 60), Color.FromRgb(24, 20, 22)); }
    }

    static Color Dark(Color c, double max)
    {
        var lum = (0.299 * c.R + 0.587 * c.G + 0.114 * c.B) / 255;
        var k = lum > max ? max / lum : 1;
        return Color.FromRgb((byte)(c.R * k), (byte)(c.G * k), (byte)(c.B * k));
    }

    void Paint()
    {
        if (Objet)
        {
            var g = new RadialGradientBrush { Center = new Point(0.32, 0.5), GradientOrigin = new Point(0.32, 0.5), RadiusX = 0.8, RadiusY = 1 };
            g.GradientStops.Add(new GradientStop(Dark(high, 0.26), 0));
            g.GradientStops.Add(new GradientStop(Dark(low, 0.13), 0.6));
            g.GradientStops.Add(new GradientStop(Dark(low, 0.06), 1));
            Background = g;
        }
        else Background = new LinearGradientBrush(Dark(high, 0.36), Dark(low, 0.16), 90);
    }

    public void RefreshPosition()
    {
        var pos = player.Engine.Position.TotalSeconds;
        var dur = player.Engine.Duration.TotalSeconds;
        if (dur <= 0 && player.Current != null) dur = player.Current.Duration;
        if (!dragging) { seek.Maximum = Math.Max(dur, 1); seek.Value = Math.Min(pos, seek.Maximum); }
        var at = dragging ? seek.Value : pos;
        elapsed.Text = Time(at);
        remaining.Text = "-" + Time(Math.Max(dur - at, 0));
        obj?.Set(dur > 0 ? pos / dur : 0, player.IsPlaying);
        (lyricsBox.Content as LyricsPanel)?.Update();
    }
}
