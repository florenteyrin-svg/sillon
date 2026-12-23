using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace Sillon;

/// <summary>
/// The "objet" player, like on the phone (RetroFull.kt): a record for Hi-Res, a CD for Lossless, a cassette for
/// MP3 / AAC / Apple Music, a reel-to-reel for Dolby Atmos. Drawn in code; turns only while the music plays.
/// </summary>
public abstract class SpinObject : FrameworkElement
{
    protected Track Track = new();
    protected ImageSource? Art;
    protected double Progress;
    protected bool Playing;
    protected double Clock; // seconds, runs while playing
    TimeSpan last;
    bool hooked;
    double lastProgress = -1;

    protected SpinObject(double w, double h)
    {
        Width = w; Height = h;
        IsVisibleChanged += (_, _) => Hook();
        Loaded += (_, _) => Hook();
        Unloaded += (_, _) => Hook(true);
    }

    public static SpinObject For(Track t) => t.IsCatalog ? new CassetteObject() : t.Quality switch
    {
        "hires" => new VinylObject(), "cd" => new CdObject(), "atmos" => new ReelObject(), _ => new CassetteObject(),
    };

    public void Set(Track t, ImageSource? art) { Track = t; Art = art; InvalidateVisual(); }

    public void Set(double progress, bool playing)
    {
        Progress = double.IsNaN(progress) ? 0 : Math.Clamp(progress, 0, 1);
        if (Playing != playing) { Playing = playing; Hook(); InvalidateVisual(); }
        else if (!Playing && Math.Abs(Progress - lastProgress) > 0.002) InvalidateVisual();
    }

    static readonly double MinFrame = RenderCapability.Tier >> 16 == 0 ? 0.032 : 0.012;

    void Hook(bool off = false)
    {
        var want = !off && IsVisible && IsLoaded && (Playing || Moving);
        if (want == hooked) return;
        hooked = want;
        if (want) { last = TimeSpan.Zero; CompositionTarget.Rendering += Frame; } else CompositionTarget.Rendering -= Frame;
    }

    void Frame(object? s, EventArgs e)
    {
        var now = ((RenderingEventArgs)e).RenderingTime;
        // Fast screens (120, 144 Hz) do not need more pictures, and a PC without a graphics card gets half as many
        if (last != TimeSpan.Zero && (now - last).TotalSeconds < MinFrame) return;
        var dt = last == TimeSpan.Zero ? 0 : Math.Min((now - last).TotalSeconds, 0.1);
        last = now;
        if (Playing) Clock += dt;
        Step(dt);
        InvalidateVisual();
        if (!Playing && !Moving) Hook();
    }

    /// <summary>Something still moves after the pause (the tonearm going back).</summary>
    protected virtual bool Moving => false;
    protected virtual void Step(double dt) { }

    protected sealed override void OnRender(DrawingContext d) { lastProgress = Progress; Draw(d); }
    protected abstract void Draw(DrawingContext d);

    // ---- drawing helpers ----

    protected static SolidColorBrush B(string hex) { if (!brushes.TryGetValue(hex, out var b)) brushes[hex] = b = Ui.Hex(hex); return b; }
    static readonly Dictionary<string, SolidColorBrush> brushes = new();
    static readonly Dictionary<string, Pen> pens = new();
    protected static Pen P(string hex, double w, bool round = false)
    {
        var key = $"{hex}|{w}|{round}";
        if (pens.TryGetValue(key, out var p)) return p;
        p = new Pen(B(hex), w);
        if (round) p.StartLineCap = p.EndLineCap = PenLineCap.Round;
        p.Freeze();
        return pens[key] = p;
    }
    protected static Brush Grad(Point a, Point b, params (string c, double at)[] stops)
    {
        var g = new LinearGradientBrush { StartPoint = a, EndPoint = b };
        foreach (var (c, at) in stops) g.GradientStops.Add(new GradientStop((Color)ColorConverter.ConvertFromString(c), at));
        g.Freeze();
        return g;
    }
    protected static readonly Point Zero = new(0, 0), Down = new(0, 1), Right = new(1, 0);
    protected static void Circle(DrawingContext d, Brush? b, Pen? p, double x, double y, double r) => d.DrawEllipse(b, p, new Point(x, y), r, r);

    protected static void Picture(DrawingContext d, ImageSource? art, double x, double y, double r)
    {
        if (art == null) return;
        d.PushClip(new EllipseGeometry(new Point(x, y), r, r));
        d.DrawImage(art, new Rect(x - r, y - r, 2 * r, 2 * r));
        d.Pop();
    }

    protected static FormattedText Text(string s, FontFamily f, double size, Brush b, double max = 0, bool bold = false)
    {
        var t = new FormattedText(s, CultureInfo.CurrentUICulture, FlowDirection.LeftToRight,
            new Typeface(f, FontStyles.Normal, bold ? FontWeights.Bold : FontWeights.Normal, FontStretches.Normal), size, b, 1.5) { MaxLineCount = 1, Trimming = TextTrimming.CharacterEllipsis };
        if (max > 0) t.MaxTextWidth = max;
        return t;
    }
    /// <summary>Draws a text with its baseline at y, like on Android.</summary>
    protected static void At(DrawingContext d, FormattedText t, double x, double y) => d.DrawText(t, new Point(x, y - t.Baseline));

    /// <summary>Light reflections that stay still over a turning disc: thin slices of a cone.</summary>
    protected static Drawing Sheen(double c, double r, params (string color, double at)[] stops)
    {
        var g = new DrawingGroup();
        RenderOptions.SetEdgeMode(g, EdgeMode.Aliased); // no seam between two slices
        using (var d = g.Open())
        {
            const int n = 360;
            for (var i = 0; i < n; i++)
            {
                var at = (i + 0.5) / n; var k = 0;
                while (k < stops.Length - 2 && stops[k + 1].at < at) k++;
                var a = (Color)ColorConverter.ConvertFromString(stops[k].color); var b = (Color)ColorConverter.ConvertFromString(stops[k + 1].color);
                var f = Math.Clamp((at - stops[k].at) / (stops[k + 1].at - stops[k].at), 0, 1);
                byte M(byte x, byte y) => (byte)(x + (y - x) * f);
                var col = Color.FromArgb(M(a.A, b.A), M(a.R, b.R), M(a.G, b.G), M(a.B, b.B));
                if (col.A == 0) continue;
                double a0 = i * 2 * Math.PI / n, a1 = (i + 1.0) * 2 * Math.PI / n;
                var geo = new StreamGeometry();
                using (var ctx = geo.Open())
                {
                    ctx.BeginFigure(new Point(c, c), true, true);
                    ctx.LineTo(new Point(c + r * Math.Cos(a0), c + r * Math.Sin(a0)), false, false);
                    ctx.ArcTo(new Point(c + r * Math.Cos(a1), c + r * Math.Sin(a1)), new Size(r, r), 0, false, SweepDirection.Clockwise, false, false);
                }
                geo.Freeze();
                var br = new SolidColorBrush(col); br.Freeze();
                d.DrawGeometry(br, null, geo);
            }
        }
        g.Freeze();
        return g;
    }

    /// <summary>A drawing that never changes, kept as a picture: only its rotation is left to do at each frame.</summary>
    protected static ImageSource Bake(double x, double y, double w, double h, Action<DrawingContext> draw)
    {
        const double k = 3;
        var v = new DrawingVisual();
        using (var d = v.RenderOpen()) { d.PushTransform(new ScaleTransform(k, k)); d.PushTransform(new TranslateTransform(-x, -y)); draw(d); }
        var b = new System.Windows.Media.Imaging.RenderTargetBitmap((int)(w * k), (int)(h * k), 96, 96, PixelFormats.Pbgra32);
        b.Render(v);
        b.Freeze();
        return b;
    }

    protected static double Level(double t, double seed) =>
        Math.Clamp(0.55 + 0.25 * Math.Sin(t * 7.1 + seed) + 0.15 * Math.Sin(t * 13.3 + seed * 2.3) + 0.08 * Math.Sin(t * 2.1 + seed), 0, 1);
}

/// <summary>The record: 33⅓ turns a minute, the needle goes from the edge to the label as the song plays.</summary>
public sealed class VinylObject() : SpinObject(330, 330)
{
    const double Px = 318, Py = 52, Len = 236;
    double arm = 2;
    static readonly Rect All = new(0, 0, 330, 330);
    static readonly ImageSource Disc = Bake(0, 0, 330, 330, d =>
    {
        Circle(d, B("#0E0E0E"), null, 165, 165, 147);
        for (var r = 147 * 0.38; r < 147 * 0.97; r += 1.6) Circle(d, null, P("#1F1F1F", 0.7), 165, 165, r);
        d.DrawDrawing(Sheen(165, 147, ("#00FFFFFF", 0), ("#22FFFFFF", 0.14), ("#00FFFFFF", 0.28), ("#00FFFFFF", 0.57), ("#18FFFFFF", 0.71), ("#00FFFFFF", 0.85), ("#00FFFFFF", 1)));
    });
    static readonly ImageSource Platter = Bake(0, 0, 330, 330, d =>
    {
        Circle(d, B("#2B2B2E"), null, 165, 165, 165);
        Circle(d, B("#1A1A1C"), null, 165, 165, 163);
        for (var k = 0; k < 100; k++) { var a = k * Math.PI / 50; Circle(d, B("#5A5A60"), null, 165 + 158 * Math.Cos(a), 165 + 158 * Math.Sin(a), 1.6); }
    });
    static readonly Brush Tube = Grad(Zero, Right, ("#8A8A8A", 0), ("#F4F4F4", 0.5), ("#8A8A8A", 1));
    static readonly Brush Block = Grad(Zero, Right, ("#555555", 0), ("#CCCCCC", 0.5), ("#555555", 1));

    double Target => Playing ? ArmAngle(142 - 78 * Progress) : 2;
    static double ArmAngle(double r)
    {
        double lo = 0, hi = 70;
        for (var i = 0; i < 30; i++)
        {
            var m = (lo + hi) / 2; var a = m * Math.PI / 180;
            var x = Px - Len * Math.Sin(a) - 165; var y = Py + Len * Math.Cos(a) - 165;
            if (Math.Sqrt(x * x + y * y) > r) lo = m; else hi = m;
        }
        return (lo + hi) / 2;
    }
    protected override bool Moving => Math.Abs(arm - Target) > 0.05;
    protected override void Step(double dt) => arm += (Target - arm) * Math.Min(1, dt * 5);

    protected override void Draw(DrawingContext d)
    {
        var angle = Clock * 200 % 360;
        Circle(d, B("#66000000"), null, 165, 176, 165);
        d.PushTransform(new RotateTransform(angle, 165, 165));
        d.DrawImage(Platter, All);
        d.Pop();
        d.DrawImage(Disc, All);
        d.PushTransform(new RotateTransform(angle, 165, 165));
        Circle(d, B("#7A2E2E"), null, 165, 165, 53);
        Picture(d, Art, 165, 165, 53);
        d.Pop();
        Circle(d, null, P("#050505", 1), 165, 165, 53);
        Circle(d, B("#DDDDDD"), P("#555555", 1.5), 165, 165, 3.5);

        d.DrawRoundedRectangle(Block, null, new Rect(Px - 12, 8, 24, 34), 4, 4);
        d.PushTransform(new RotateTransform(arm, Px, Py));
        d.DrawLine(P("#555555", 15, true), new Point(Px, Py), new Point(Px, Py - Len * 0.16));
        d.DrawLine(P("#55000000", 7, true), new Point(Px + 7, Py + 7), new Point(Px + 7, Py + Len + 7));
        d.DrawRoundedRectangle(Tube, null, new Rect(Px - 3.5, Py - 3, 7, Len + 6), 3.5, 3.5);
        d.DrawRoundedRectangle(B("#2A2A2A"), P("#6A6A6E", 1), new Rect(Px - 10, Py + Len - 3.5, 20, 31), 3, 3);
        d.Pop();
        Circle(d, B("#8E8E90"), P("#5A5A5C", 1), Px, Py, 23);
        Circle(d, B("#D8D8DA"), null, Px - 2, Py - 2, 14);
    }
}

/// <summary>The CD: the cover printed on the disc, the light staying still over it.</summary>
public sealed class CdObject() : SpinObject(310, 310)
{
    static readonly Rect All = new(10, 10, 290, 290);
    static readonly ImageSource Bare = Bake(10, 10, 290, 290, d => d.DrawDrawing(Sheen(155, 145, ("#E9ECEF", 0), ("#FBE6F3", 0.09), ("#DFF3FF", 0.18), ("#F2F9E3", 0.27), ("#E9ECEF", 0.36), ("#CFD3D8", 0.45),
        ("#F6E1F6", 0.55), ("#D9F1FF", 0.64), ("#EEF8D8", 0.73), ("#E9ECEF", 0.82), ("#D7DADF", 0.91), ("#E9ECEF", 1))));
    static readonly ImageSource Rainbow = Bake(10, 10, 290, 290, d => d.DrawDrawing(Sheen(155, 145, ("#00FFFFFF", 0), ("#40F5C8E8", 0.12), ("#40C6E9FF", 0.25), ("#00FFFFFF", 0.37), ("#00FFFFFF", 0.5),
        ("#38E8F7C3", 0.62), ("#40F0D2F6", 0.75), ("#00FFFFFF", 0.87), ("#00FFFFFF", 1))));

    protected override void Draw(DrawingContext d)
    {
        Circle(d, B("#66000000"), null, 155, 166, 155);
        Circle(d, B("#333333"), null, 155, 155, 155);
        Circle(d, B("#111111"), null, 155, 155, 153);
        d.PushTransform(new RotateTransform(Clock * 300 % 360, 155, 155));
        d.DrawImage(Bare, All);
        Picture(d, Art, 155, 155, 141);
        d.Pop();
        if (Art != null)
        {
            d.DrawImage(Rainbow, All);
            Circle(d, B("#D9CFD3D8"), P("#66FFFFFF", 1.5), 155, 155, 43);
            Circle(d, null, P("#B9BDC2", 4), 155, 155, 143);
        }
        Circle(d, B("#D9DCE0"), null, 155, 155, 23);
        Circle(d, B("#9BA0A6"), null, 155, 155, 16.5);
        Circle(d, B("#0F0F10"), null, 155, 155, 11);
    }
}

/// <summary>The cassette: the same red one as the phone's (Cassette.kt), the tape going from the left reel to the right one.</summary>
public sealed class CassetteObject() : SpinObject(320, 210)
{
    static FontFamily Typed => new(new Uri("pack://application:,,,/"), "./Fonts/#Sillon Typed");
    static FontFamily Hand => new(new Uri("pack://application:,,,/"), "./Fonts/#Sillon Marker");
    static readonly FontFamily Serif = new("Georgia");
    static readonly Brush Shell = Grad(Zero, Down, ("#B0302F", 0), ("#9A2627", 0.5), ("#821E21", 1));
    static readonly Brush Window = Grad(Zero, Down, ("#D9DCDE", 0), ("#B7BCC0", 1));
    static readonly Brush Glass = Grad(Zero, Down, ("#40FFFFFF", 0), ("#00FFFFFF", 1));
    static readonly Geometry WindowClip = Frozen(new RectangleGeometry(new Rect(10, 52, 300, 90), 3, 3));
    static readonly Geometry Lower = Frozen(Geometry.Parse("M54,209 L70,150 250,150 266,209 Z"));
    static Geometry Frozen(Geometry g) { g.Freeze(); return g; }
    string label = ""; FormattedText? album, time, song;

    static readonly ImageSource Reel = Bake(-41, -41, 82, 82, d =>
    {
            Circle(d, B("#A3A8AC"), P("#6E7377", 1.5), 0, 0, 40);
            Circle(d, null, P("#33FFFFFF", 1), 0, 0, 36);
            for (var k = 0; k < 12; k++) { var a = k * Math.PI / 6; Circle(d, B("#6A6F73"), null, 30 * Math.Cos(a), 30 * Math.Sin(a), 4.4); }
            Circle(d, B("#B8BCC0"), null, 0, 0, 22);
            Circle(d, B("#1B1B1C"), null, 0, 0, 15);
            for (var k = 0; k < 6; k++) { d.PushTransform(new RotateTransform(k * 60)); d.DrawRectangle(B("#E8E8E6"), null, new Rect(-1.4, -12.5, 2.8, 5.5)); d.Pop(); }
            Circle(d, B("#F2F2F0"), null, 0, 0, 3.6);
    });
    /// <summary>The shell, and everything that lies on it and never moves.</summary>
    static readonly ImageSource Body = Bake(0, 0, 320, 210, d =>
    {
        d.DrawRoundedRectangle(Shell, P("#55000000", 1.5), new Rect(1, 1, 318, 208), 11, 11);
        d.DrawRoundedRectangle(null, P("#30FFFFFF", 1), new Rect(3, 3, 314, 204), 9, 9);
        d.DrawGeometry(B("#22000000"), P("#33000000", 1), Lower);
        d.PushClip(Lower);
        for (var x = 52.0; x < 270; x += 3) d.DrawLine(P("#14FFFFFF", 0.5), new Point(x, 150), new Point(x, 210));
        for (var y = 151.0; y < 210; y += 3) d.DrawLine(P("#14FFFFFF", 0.5), new Point(50, y), new Point(270, y));
        d.Pop();
        Circle(d, B("#1A0E0E"), null, 108, 190, 6); Circle(d, B("#1A0E0E"), null, 212, 190, 6);
        d.DrawRectangle(B("#1A0E0E"), null, new Rect(136, 184, 11, 11)); d.DrawRectangle(B("#1A0E0E"), null, new Rect(173, 184, 11, 11));
        d.DrawRectangle(null, P("#30000000", 1), new Rect(16, 162, 24, 24));
        At(d, Text("A", Serif, 20, B("#30000000")), 21, 181);
        foreach (var (x, y) in new[] { (14.0, 14.0), (306, 14), (14, 196), (306, 196), (160, 165) })
        {
            Circle(d, B("#2A1414"), null, x, y, 5.5); Circle(d, B("#4A2A2A"), null, x, y, 4.2);
            d.DrawLine(P("#1A0A0A", 1.1), new Point(x - 2.6, y), new Point(x + 2.6, y));
            d.DrawLine(P("#1A0A0A", 1.1), new Point(x, y - 2.6), new Point(x, y + 2.6));
        }
        d.DrawRectangle(B("#F7F1EA"), null, new Rect(14, 27, 292, 19));
        d.DrawRectangle(B("#22000000"), null, new Rect(14, 45, 292, 1));
        At(d, Text("TYPE I", Typed, 6.2, B("#F5E6DD")), 272, 14);
        At(d, Text("NORMAL", Typed, 6.2, B("#F5E6DD")), 272, 21);
        At(d, Text("A", Serif, 13, B("#B0302F"), bold: true), 22, 41);
        d.DrawLine(P("#55000000", 0.6), new Point(260, 41), new Point(298, 41));
    });

    protected override void Draw(DrawingContext d)
    {
        d.DrawRoundedRectangle(B("#66000000"), null, new Rect(0, 10, 320, 210), 12, 12);
        d.DrawImage(Body, new Rect(0, 0, 320, 210));

        // the window, the tape on each side, the reels
        double left = 64 - 22 * Progress, right = 42 + 22 * Progress;
        d.PushClip(WindowClip);
        d.DrawRectangle(Window, null, new Rect(10, 52, 300, 90));
        Circle(d, B("#3C3A3A"), null, 86, 97, left);
        Circle(d, B("#3C3A3A"), null, 234, 97, right);
        for (var r = 44.0; r < left; r += 5) Circle(d, null, P("#18FFFFFF", 0.6), 86, 97, r);
        for (var r = 44.0; r < right; r += 5) Circle(d, null, P("#18FFFFFF", 0.6), 234, 97, r);
        d.DrawLine(P("#2E2C2C", 1), new Point(86 - left, 97), new Point(18, 142));
        d.DrawLine(P("#2E2C2C", 1), new Point(234 + right, 97), new Point(302, 142));
        foreach (var x in new[] { 150, 156, 164, 170 }) d.DrawLine(P("#22000000", 0.8), new Point(x, 52), new Point(x, 142));
        foreach (var x in new[] { 86, 234 })
        {
            d.PushTransform(new TranslateTransform(x, 97)); d.PushTransform(new RotateTransform(-(Clock * 140 % 360)));
            d.DrawImage(Reel, new Rect(-41, -41, 82, 82));
            d.Pop(); d.Pop();
        }
        d.DrawRectangle(Glass, null, new Rect(10, 52, 300, 30));
        d.Pop();
        d.DrawGeometry(null, P("#66000000", 1.5), WindowClip);

        // typed on top, and the song written by hand on the strip
        var key = Track.Id + Track.Title;
        if (album == null || label != key)
        {
            label = key;
            time = Text(Track.Duration > 0 ? " ..." + Ui.Time(Track.Duration) : "", Typed, 13, B("#F5E6DD"));
            album = Text(Track.Album.Length > 0 ? Track.Album : Track.Title, Typed, 13, B("#F5E6DD"), 186 - time.WidthIncludingTrailingWhitespace);
            var s = string.Join(" – ", new[] { Track.Title, Track.Artist }.Where(x => x.Length > 0));
            song = Text(s.Length > 0 ? s : "Sillon", Hand, 11, B("#2B3F8F"), 200);
        }
        At(d, album, 78, 21);
        At(d, time!, 78 + album.WidthIncludingTrailingWhitespace, 21);
        At(d, song!, 154 - song!.Width / 2, 41);

        // the cover, stuck on a little crooked
        d.PushTransform(new RotateTransform(-8, 48, 18));
        d.DrawRectangle(B("#55000000"), null, new Rect(33.5, 4.5, 32, 32));
        d.DrawRectangle(B("#FAF8F4"), null, new Rect(32, 2, 32, 32));
        if (Art != null) d.DrawImage(Art, new Rect(34, 4, 28, 28)); else d.DrawRectangle(B("#2B3F8F"), null, new Rect(34, 4, 28, 28));
        d.Pop();

    }
}

/// <summary>The reel-to-reel recorder, for Dolby Atmos.</summary>
public sealed class ReelObject() : SpinObject(300, 340)
{
    static readonly Brush Face = Grad(Zero, Down, ("#2A2A2C", 0), ("#1B1B1D", 1));
    static readonly Brush Heads = Grad(Zero, Down, ("#BFC1C5", 0), ("#8C8F94", 1));
    static readonly Brush Key = Grad(Zero, Down, ("#E5E5E8", 0), ("#A9ABB0", 1));
    static readonly FontFamily Mono = new("Consolas");

    protected override void Draw(DrawingContext d)
    {
        d.DrawRoundedRectangle(B("#66000000"), null, new Rect(0, 10, 300, 340), 12, 12);
        d.DrawRoundedRectangle(Face, P("#3A3A3E", 1), new Rect(0, 0, 300, 340), 12, 12);
        d.DrawLine(P("#4A2E1A", 2), new Point(76, 130), new Point(150, 178));
        d.DrawLine(P("#4A2E1A", 2), new Point(224, 130), new Point(150, 178));
        foreach (var (x, amount) in new[] { (76.0, 1 - Progress), (224.0, Progress) })
        {
            Circle(d, B("#C9C9CC"), null, x, 80, 64);
            Circle(d, B("#5A3A24"), null, x, 80, 22 + 38 * amount);
            d.PushTransform(new RotateTransform(Clock * 90 % 360, x, 80));
            for (var k = 0; k < 3; k++)
            {
                double a0 = (k * 120 - 20) * Math.PI / 180, a1 = (k * 120 + 20) * Math.PI / 180;
                var g = new StreamGeometry();
                using (var c = g.Open())
                {
                    c.BeginFigure(new Point(x, 80), true, true);
                    c.LineTo(new Point(x + 58 * Math.Cos(a0), 80 + 58 * Math.Sin(a0)), false, false);
                    c.ArcTo(new Point(x + 58 * Math.Cos(a1), 80 + 58 * Math.Sin(a1)), new Size(58, 58), 0, false, SweepDirection.Clockwise, false, false);
                }
                g.Freeze();
                d.DrawGeometry(B("#EB1B1B1D"), null, g);
            }
            d.Pop();
            Circle(d, B("#AAAAAA"), P("#555555", 3), x, 80, 11);
        }
        d.DrawRoundedRectangle(Heads, null, new Rect(96, 162, 108, 40), 5, 5);
        Vu(d, 18, Playing ? Level(Clock, 0.4) : 0);
        Vu(d, 186, Playing ? Level(Clock, 2.2) : 0);
        d.DrawRoundedRectangle(B("#06100D"), null, new Rect(124, 236, 52, 24), 3, 3);
        var t = Text(((int)(Progress * Track.Duration) % 10000).ToString("0000"), Mono, 14, B("#7DFCD6"));
        d.DrawText(t, new Point(150 - t.Width / 2, 248 - t.Height / 2));
        for (var k = 0; k < 5; k++) d.DrawRoundedRectangle(Key, null, new Rect(27 + k * 52, 304, 38, 14), 3, 3);
    }

    static void Vu(DrawingContext d, double x, double level)
    {
        d.DrawRoundedRectangle(B("#F3E3B5"), P("#0C0C0C", 2), new Rect(x, 222, 96, 52), 4, 4);
        d.PushClip(new RectangleGeometry(new Rect(x + 1, 223, 94, 50)));
        for (var k = 0; k <= 10; k++)
        {
            var a = (-45 + k * 9) * Math.PI / 180;
            d.DrawLine(P(k > 7 ? "#C22B1C" : "#3A2F1C", 1.4), new Point(x + 48 + 40 * Math.Sin(a), 276 - 40 * Math.Cos(a)), new Point(x + 48 + 45 * Math.Sin(a), 276 - 45 * Math.Cos(a)));
        }
        var n = (-45 + 90 * level) * Math.PI / 180;
        d.DrawLine(P("#B0231A", 1.6), new Point(x + 48, 278), new Point(x + 48 + 43 * Math.Sin(n), 278 - 43 * Math.Cos(n)));
        d.Pop();
    }
}
