using System.Globalization;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using static Sillon.Ui;

namespace Sillon;

/// <summary>What the server found in a song's file (server: spectrum.go).</summary>
public class SpectrumInfo
{
    public string Codec { get; set; } = "";
    public bool Lossless { get; set; }
    public int SampleRate { get; set; }
    public int BitDepth { get; set; }
    public int Bitrate { get; set; }
    public double Duration { get; set; }
    public int MaxHz { get; set; }
    public int CutoffHz { get; set; }
    public string Level { get; set; } = "info";
    public string Verdict { get; set; } = "";
    public string Detail { get; set; } = "";
    public string Version { get; set; } = "";
}

/// <summary>"Voir son spectre", like on the phone: the spectrogram of the real file, with the server's opinion on its quality.</summary>
public sealed class SpectrumWindow : Window
{
    static readonly Brush Soft = Hex("#A6A6B0");
    readonly Track track;
    readonly ContentControl body = new();

    public static void Open(Track t)
    {
        if (t.IsCatalog) { ((MainWindow)Application.Current.MainWindow).Toast("Pas de spectre pour un titre lu depuis Apple Music : le fichier n'est pas sur ton serveur"); return; }
        new SpectrumWindow(t).Show();
    }

    SpectrumWindow(Track t)
    {
        track = t;
        Title = "Spectre : " + t.Title;
        Width = 980; Height = 700; MinWidth = 560; MinHeight = 460;
        Background = Hex("#101014");
        TitleBar.Colour(this, Background);
        Owner = Application.Current.MainWindow;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        var head = new StackPanel { Margin = new Thickness(24, 18, 24, 0) };
        head.Children.Add(T(t.Title, 22, Brushes.White, FontWeights.Bold));
        head.Children.Add(T(t.Artist, 15, Soft));
        var g = new Grid();
        g.RowDefinitions.Add(new RowDefinition { Height = Auto });
        g.RowDefinitions.Add(new RowDefinition { Height = Star });
        g.Children.Add(head);
        Grid.SetRow(body, 1);
        g.Children.Add(body);
        Content = g;
        KeyDown += (_, e) => { if (e.Key == Key.Escape) Close(); };
        Loaded += (_, _) => _ = Load();
    }

    async Task Load()
    {
        body.Content = Middle(T("Le serveur analyse le titre en entier…", 15, Soft));
        try
        {
            var info = await App.Api.Spectrum(track.Id);
            var bytes = await App.Api.SpectrumImage(track.Id, info.Version);
            var picture = new BitmapImage();
            picture.BeginInit();
            picture.CacheOption = BitmapCacheOption.OnLoad;
            picture.StreamSource = new MemoryStream(bytes);
            picture.EndInit();
            picture.Freeze();
            var g = new Grid { Margin = new Thickness(24, 16, 24, 20) };
            g.RowDefinitions.Add(new RowDefinition { Height = Star });
            g.RowDefinitions.Add(new RowDefinition { Height = Auto });
            g.Children.Add(new Spectrogram(info, picture));
            var verdict = Verdict(info);
            Grid.SetRow(verdict, 1);
            g.Children.Add(verdict);
            body.Content = g;
        }
        catch (Exception e)
        {
            var sp = new StackPanel();
            sp.Children.Add(T("Spectre indisponible : " + (e is OperationCanceledException ? "le serveur met trop de temps à répondre" : e.Message), 15, Brushes.White, wrap: true));
            sp.Children.Add(Btn(T("Réessayer", 14, Accent), () => _ = Load(), padding: 10));
            body.Content = Middle(sp);
        }
    }

    static FrameworkElement Middle(FrameworkElement e)
    {
        e.HorizontalAlignment = HorizontalAlignment.Center; e.VerticalAlignment = VerticalAlignment.Center;
        e.Margin = new Thickness(32);
        return e;
    }

    static FrameworkElement Verdict(SpectrumInfo i)
    {
        var color = Hex(i.Level switch { "good" => "#4CC38A", "doubt" => "#F0A93B", "bad" => "#F2555A", _ => "#8AB4F8" });
        var sp = new StackPanel();
        var line = new StackPanel { Orientation = Orientation.Horizontal };
        line.Children.Add(new System.Windows.Shapes.Ellipse { Width = 10, Height = 10, Fill = color, Margin = new Thickness(0, 2, 10, 0), VerticalAlignment = VerticalAlignment.Center });
        line.Children.Add(T(i.Verdict, 18, Brushes.White, FontWeights.Bold));
        sp.Children.Add(line);
        void Add(string text, double size, Brush b) { var t = T(text, size, b, wrap: true); t.Margin = new Thickness(0, 6, 0, 0); sp.Children.Add(t); }
        Add(i.Detail, 14, Hex("#DCDCE2"));
        Add(string.Join(" · ", new[] { i.Codec, i.BitDepth > 0 && i.Lossless ? $"{i.BitDepth} bits" : "", Khz(i.SampleRate), i.Bitrate > 0 ? $"{i.Bitrate} kb/s" : "" }.Where(x => x != "")), 13, Soft);
        Add("Avis automatique, d'après l'image : il aide à repérer un faux, il ne le prouve pas.", 12, Soft);
        return new Border { Background = Hex("#1C1C22"), CornerRadius = new CornerRadius(14), Padding = new Thickness(18, 14, 18, 14), Margin = new Thickness(0, 14, 0, 0), Child = sp };
    }

    static string Khz(int hz) => (hz / 1000.0).ToString("0.#", CultureInfo.GetCultureInfo("fr-FR")) + " kHz";

    /// <summary>The picture between its scales: frequencies on the left, time below, a dashed line where the music stops.</summary>
    sealed class Spectrogram(SpectrumInfo i, ImageSource picture) : FrameworkElement
    {
        FormattedText Label(string s, Brush b, bool bold = false) => new(s, CultureInfo.GetCultureInfo("fr-FR"), FlowDirection.LeftToRight,
            new Typeface(new FontFamily("Segoe UI"), FontStyles.Normal, bold ? FontWeights.SemiBold : FontWeights.Normal, FontStretches.Normal), 12, b, VisualTreeHelper.GetDpi(this).PixelsPerDip);

        protected override void OnRender(DrawingContext d)
        {
            const double left = 52, bottom = 24;
            double w = ActualWidth - left, h = ActualHeight - bottom;
            if (w < 10 || h < 10) return;
            d.DrawRectangle(Brushes.Black, null, new Rect(left, 0, w, h));
            d.DrawImage(picture, new Rect(left, 0, w, h));
            if (i.MaxHz > 0)
            {
                var step = i.MaxHz <= 24_000 ? 5_000 : i.MaxHz <= 48_000 ? 10_000 : 20_000;
                var thin = new Pen(Hex("#24FFFFFF"), 1);
                for (var f = 0; f <= i.MaxHz; f += step)
                {
                    var y = h * (1 - f / (double)i.MaxHz);
                    var m = Label(f == 0 ? "0" : $"{f / 1000} kHz", Soft);
                    d.DrawText(m, new Point(left - m.Width - 6, Math.Clamp(y - m.Height / 2, 0, h - m.Height)));
                    if (f > 0) d.DrawLine(thin, new Point(left, y), new Point(ActualWidth, y));
                }
                if (i.CutoffHz > 0 && i.CutoffHz < i.MaxHz - 1000)
                {
                    var y = h * (1 - i.CutoffHz / (double)i.MaxHz);
                    d.DrawLine(new Pen(Brushes.White, 1.5) { DashStyle = new DashStyle(new double[] { 5, 3 }, 0) }, new Point(left, y), new Point(ActualWidth, y));
                    var m = Label(Khz(i.CutoffHz), Brushes.White, true);
                    d.DrawText(m, new Point(ActualWidth - m.Width - 6, y - m.Height - 3 >= 0 ? y - m.Height - 3 : y + 3));
                }
            }
            for (var k = 0; k <= 4; k++)
            {
                var s = (int)(i.Duration * k / 4);
                var m = Label($"{s / 60}:{s % 60:00}", Soft);
                d.DrawText(m, new Point(Math.Clamp(left + w * k / 4 - m.Width / 2, left, Math.Max(left, ActualWidth - m.Width)), h + 5));
            }
        }
    }
}
