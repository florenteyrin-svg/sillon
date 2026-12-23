using System.Windows;
using System.Windows.Media;

namespace Sillon;

/// <summary>
/// A theme: the same 13 as the phone and the Apple TV (Styles.kt, Look.swift). "classic" is the look Sillon for
/// Windows always had. The choice is shared by all the user's devices through the server.
/// </summary>
public sealed class Look
{
    public string Id = "", Name = "", Blurb = "";
    public Brush Bg = null!, Text = null!, Dim = null!, Card = null!, Hover = null!, Line = null!, Accent = null!, OnAccent = null!;
    /// <summary>The menu on the left: background, words, chosen page.</summary>
    public Brush Nav = null!, NavText = null!, NavOn = null!, NavHover = null!;
    public FontFamily? Title, SectionFont;
    public double TitleScale = 1;
    public bool Upper, SectionUpper;
    /// <summary>Colour of the section titles; the title in the band has its own.</summary>
    public Brush SectionInk = null!, HeaderInk = null!, HeaderSub = null!;
    public Brush? SectionChip;
    public Color? Glow;
    /// <summary>Corner of the covers for a 170 px tile; round covers: 1000.</summary>
    public double Radius;
    public Brush? Ring; public double RingWidth;
    public Brush? HardShadow;
    /// <summary>Draws the band behind the big title; null: no band.</summary>
    public Action<DrawingContext, double, double>? Header;

    public bool IsClassic => Id == "classic";
    /// <summary>What a progress bar runs on.</summary>
    public Brush Track => trackBrush ??= Fade(Text, 0x33);
    Brush? trackBrush;

    static Color C(string hex) => (Color)ColorConverter.ConvertFromString(hex);
    static SolidColorBrush B(string hex) => Ui.Hex(hex);
    static Brush Fade(Brush b, byte a) { var c = ((SolidColorBrush)b).Color; var n = new SolidColorBrush(Color.FromArgb(a, c.R, c.G, c.B)); n.Freeze(); return n; }
    static Brush V(params string[] colors) => G(90, colors);
    static Brush G(double angle, params string[] colors)
    {
        var g = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = angle == 90 ? new Point(0, 1) : angle == 0 ? new Point(1, 0) : new Point(1, 1) };
        for (var i = 0; i < colors.Length; i++) g.GradientStops.Add(new GradientStop(C(colors[i]), colors.Length == 1 ? 0 : (double)i / (colors.Length - 1)));
        g.Freeze();
        return g;
    }
    static FontFamily F(string name) => new(new Uri("pack://application:,,,/"), "./Fonts/#Sillon " + name);

    static Look Make(string id, string name, string blurb, string bg, string text, string dim, string card, string line, string accent, string onAccent,
        string nav, string navText, string navOn)
    {
        var t = B(text);
        return new Look
        {
            Id = id, Name = name, Blurb = blurb, Bg = B(bg), Text = t, Dim = B(dim), Card = B(card), Hover = Fade(t, 0x1C), Line = B(line),
            Accent = B(accent), OnAccent = B(onAccent), Nav = B(nav), NavText = B(navText), NavOn = B(navOn), NavHover = Fade(B(navText), 0x26),
            SectionInk = t, HeaderInk = t, HeaderSub = B(dim), Radius = 8,
        };
    }

    static void Rect(DrawingContext d, Brush b, double x, double y, double w, double h) { if (w > 0 && h > 0) d.DrawRectangle(b, null, new Rect(x, y, w, h)); }

    public static readonly List<Look> All = Build();
    public static Look Current { get; private set; } = All[0];
    public static Look? ById(string id) => All.FirstOrDefault(l => l.Id == id);

    /// <summary>Makes a theme the current one; the windows are then built again by <see cref="MainWindow.Rebuild"/>.</summary>
    public static void Apply(string id)
    {
        Current = ById(id) ?? All[0];
        var r = Application.Current.Resources;
        r["TextB"] = Current.Text;
        r["FillB"] = Current.IsClassic ? Current.Text : Current.Accent;
        r["TrackB"] = Current.Track;
        r["ThumbB"] = Fade(Current.Text, 0x44);
        r["MenuB"] = Current.IsClassic ? B("#24242C") : Current.Card;
        r["LineB"] = Current.IsClassic ? B("#33333C") : Current.Line;
    }

    static List<Look> Build()
    {
        var all = new List<Look>();
        Look Add(Look l, Action<Look>? more = null) { more?.Invoke(l); l.SectionFont ??= l.Title; all.Add(l); return l; }

        Add(Make("classic", "Sillon (classique)", "Le look d'origine, sombre", "#121216", "#F2F2F5", "#9A9AA5", "#202027", "#2A2A33", "#FA2D48", "#FFFFFF",
            "#18181D", "#F2F2F5", "#F2F2F5"), l => { l.Hover = B("#2A2A33"); l.NavHover = B("#2A2A33"); });

        Add(Make("salon", "Salon", "Bois sombre, crème, ambre, titres à empattement", "#1E1611", "#F3EAD8", "#CDB998", "#2C2018", "#4A3526", "#E0A04A", "#1E1611",
            "#17110D", "#A8957A", "#E0A04A"), l =>
        {
            l.Title = F("Serif"); l.TitleScale = 1.12; l.Radius = 3; l.SectionInk = l.HeaderInk = B("#F6E7C8");
            var wood = V("#3B2A1F", "#2A1D15"); var plank = B("#29000000");
            var lamp = new RadialGradientBrush(C("#44E0A04A"), C("#00E0A04A")); lamp.Freeze();
            l.Header = (d, w, h) =>
            {
                Rect(d, wood, 0, 0, w, h);
                for (var x = 0.0; x < w; x += 46) Rect(d, plank, x, 0, 2, h);
                d.DrawEllipse(lamp, null, new Point(w * 0.85, h * 0.3), 320, 320);
            };
        });

        Add(Make("hifi", "Hi-Fi 70s", "Façade alu brossé, noir, orange ampli, vu-mètre", "#121212", "#EEEEEE", "#9A9A9A", "#1C1C1C", "#2E2E2E", "#FF7A1A", "#111111",
            "#0B0B0B", "#8A8A8A", "#FF7A1A"), l =>
        {
            l.Title = F("Oswald"); l.Upper = l.SectionUpper = true; l.Radius = 2; l.Ring = B("#2C2C2C"); l.RingWidth = 1;
            l.HeaderInk = B("#1A1A1A"); l.HeaderSub = B("#333333");
            var alu = V("#D9D9D6", "#B5B5B1"); var brush = B("#2EFFFFFF"); var on = B("#FF7A1A"); var off = B("#2A2A2A");
            l.Header = (d, w, h) =>
            {
                Rect(d, alu, 0, 0, w, h);
                for (var y = 0.0; y < h; y += 3) Rect(d, brush, 0, y, w, 1);
                Rect(d, on, 0, h - 3, w, 3);
                // the row of lights of an amplifier, on the right
                if (w > 500) for (var i = 0; i < 24; i++) Rect(d, i < 15 ? on : off, w - 32 - 24 * 11 + i * 11, h - 24, 8, 9);
            };
        });

        Add(Make("pochette", "Pochette", "Papier crème, encre noire, rouge — style magazine", "#F2EBDD", "#1B1714", "#6F655A", "#FFFAF0", "#1B1714", "#C8202F", "#FFFFFF",
            "#E9E0CE", "#6A6055", "#C8202F"), l =>
        {
            l.Title = F("Serif"); l.TitleScale = 1.2; l.Radius = 0; l.HardShadow = B("#2E1B1714");
            var ink = B("#1B1714");
            l.Header = (d, w, h) => Rect(d, ink, 32, h - 2, w - 64, 2);
        });

        Add(Make("cassette", "Cassette 80s", "Plastique beige et brun, bandes arc-en-ciel", "#E9DFCC", "#2A2420", "#7B6D60", "#FFFAF0", "#B9A98F", "#D9352B", "#FFFFFF",
            "#3A332D", "#B8A990", "#F6A21A"), l =>
        {
            l.Title = F("Righteous"); l.Radius = 6; l.Ring = B("#FFFAF0"); l.RingWidth = 3;
            l.HeaderInk = B("#F1E7D2"); l.HeaderSub = B("#CBBDA3");
            var brown = B("#3A332D"); var bands = new[] { "#F6A21A", "#EF6A1F", "#D9352B", "#8F2A5C" }.Select(B).ToArray();
            l.Header = (d, w, h) => { Rect(d, brown, 0, 0, w, h); for (var i = 0; i < 4; i++) Rect(d, bands[i], 0, h - 4 * (4 - i), w, 4); };
        });

        Add(Make("jukebox", "Juke-box 50s", "Rouge diner, chrome, néon rose et cyan, pochettes rondes", "#1A0D12", "#FBEFE3", "#D9B9A8", "#2A1219", "#7D6A70", "#66E3FF", "#1A0D12",
            "#12080C", "#B79A9A", "#66E3FF"), l =>
        {
            l.Title = F("Pacifico"); l.TitleScale = 1.05; l.Radius = 1000; l.Ring = B("#C9C9C9"); l.RingWidth = 2; l.Glow = C("#FF6EAA");
            l.SectionInk = B("#FF8FC0"); l.HeaderInk = B("#FFF4E0"); l.HeaderSub = B("#F3C9C9");
            var red = new RadialGradientBrush { Center = new Point(0.5, 1.2), GradientOrigin = new Point(0.5, 1.2), RadiusX = 0.75, RadiusY = 2.6 };
            red.GradientStops.Add(new GradientStop(C("#B3132B"), 0)); red.GradientStops.Add(new GradientStop(C("#5E0A18"), 1)); red.Freeze();
            var chrome = V("#FFFFFF", "#C8CCCC", "#99AAAA");
            l.Header = (d, w, h) => { Rect(d, red, 0, 0, w, h); Rect(d, chrome, 0, h - 6, w, 6); };
        });

        Add(Make("studio", "Studio", "Console de mixage la nuit, LED vert menthe, faders", "#0F1720", "#DDE6EE", "#7F93A5", "#18222D", "#2A3846", "#2EE6A6", "#0F1720",
            "#0B1118", "#7F93A5", "#2EE6A6"), l =>
        {
            l.Title = F("Mono"); l.TitleScale = 0.86; l.SectionUpper = true; l.Radius = 6; l.SectionInk = B("#8FA3B5"); l.HeaderInk = B("#E8F1F8");
            var desk = B("#18222D"); var rail = B("#2A3846"); var led = B("#2EE6A6");
            l.Header = (d, w, h) =>
            {
                Rect(d, desk, 0, 0, w, h); Rect(d, rail, 0, h - 1, w, 1);
                var pos = new[] { 0.55, 0.8, 0.35, 0.65, 0.9, 0.45, 0.7, 0.3 };
                for (var i = 0; w > 500 && i < pos.Length; i++)
                {
                    var x = w - 40 - (pos.Length - i) * 24;
                    d.DrawRoundedRectangle(rail, null, new Rect(x, h - 56, 6, 40), 2, 2);
                    d.DrawRoundedRectangle(led, null, new Rect(x - 5, h - 56 + 34 * (1 - pos[i]), 16, 6), 1, 1);
                }
            };
        });

        Add(Make("velours", "Velours noir & or", "Noir profond à micro-sillons, or, italique élégante", "#0B0A0A", "#EFE6D2", "#9B917E", "#141211", "#3A3122", "#E4C27A", "#0B0A0A",
            "#080707", "#8D8369", "#E4C27A"), l =>
        {
            l.Title = F("Playfair"); l.TitleScale = 1.15; l.Radius = 2; l.Ring = B("#3A3122"); l.RingWidth = 1; l.SectionInk = l.HeaderInk = B("#E4C27A");
            var black = B("#0B0A0A"); var gold = B("#B8964F"); var groove = new Pen(B("#1C1816"), 2); groove.Freeze();
            l.Header = (d, w, h) =>
            {
                Rect(d, black, 0, 0, w, h);
                var c = new Point(w / 2, -0.8 * h); var far = Math.Sqrt(w * w / 4 + 1.8 * h * 1.8 * h);
                for (var r = 0.8 * h; r < far; r += 5) d.DrawEllipse(null, groove, c, r, r);
                Rect(d, gold, 0, h - 1, w, 1);
            };
        });

        Add(Make("disquaire", "Disquaire", "Carton kraft, tampons machine à écrire, étiquettes jaunes", "#C9A676", "#2B1F14", "#5D4630", "#E8D3AD", "#7A5F40", "#A3261B", "#FFFFFF",
            "#2B1F14", "#A88F6B", "#F4E04D"), l =>
        {
            l.Title = F("Typed"); l.Radius = 1; l.HardShadow = B("#592B1F14"); l.SectionChip = B("#2B1F14"); l.SectionInk = B("#E8D3AD");
            var kraft = B("#142B1F14"); var line = B("#802B1F14");
            l.Header = (d, w, h) => { for (var y = 3.0; y < h; y += 7) Rect(d, kraft, 0, y, w, 1); Rect(d, line, 32, h - 2, w - 64, 2); };
        });

        Add(Make("synthwave", "Synthwave", "Violet nuit, coucher de soleil rose, grille cyan, néon", "#140A2A", "#F4E9FF", "#B9A3D6", "#22113F", "#66327A", "#FF7AD9", "#140A2A",
            "#0D061C", "#A08CC0", "#FF7AD9"), l =>
        {
            l.Title = F("Neon"); l.SectionFont = F("Grotesk"); l.TitleScale = 0.95; l.SectionUpper = true; l.Radius = 6; l.Glow = C("#FF4FD8");
            l.SectionInk = G(0, "#FF7AD9", "#5FF0FF"); l.HeaderInk = B("#FFE3F6"); l.HeaderSub = B("#F0D2F0");
            var sky = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(0, 1) };
            sky.GradientStops.Add(new GradientStop(C("#2A0F4F"), 0)); sky.GradientStops.Add(new GradientStop(C("#561A6E"), 0.7)); sky.GradientStops.Add(new GradientStop(C("#FF5FA2"), 1));
            sky.Freeze();
            var cyan = new Pen(B("#B350F0FF"), 1.5); cyan.Freeze();
            l.Header = (d, w, h) =>
            {
                Rect(d, sky, 0, 0, w, h);
                var top = h - 26; var mid = w / 2;
                if (w < 500) return;
                for (var i = 0; i <= 5; i++) { var y = top + 26 * (i / 5.0) * (i / 5.0); d.DrawLine(cyan, new Point(0, y), new Point(w, y)); }
                for (var k = -60; k <= 60; k++) d.DrawLine(cyan, new Point(mid + k * 18, top), new Point(mid + k * 48, h));
            };
        });

        Add(Make("jazz", "Jazz graphique", "Aplats bleu, orange et noir, grosses capitales", "#F1EDE4", "#111111", "#555555", "#E6E0D4", "#111111", "#1F4E9C", "#FFFFFF",
            "#111111", "#A5A5A5", "#F28C28"), l =>
        {
            l.Title = F("Archivo"); l.Upper = l.SectionUpper = true; l.Radius = 0; l.HeaderInk = Brushes.White; l.HeaderSub = B("#CFE0FF");
            var blue = B("#1F4E9C"); var orange = B("#F28C28"); var black = B("#111111");
            l.Header = (d, w, h) => { Rect(d, blue, 0, 0, w, h); var r = Math.Min(90, h * 0.8); d.DrawEllipse(orange, null, new Point(w + 10, h * 0.55), r, r); if (w > 500) Rect(d, black, w - 190, h * 0.55, 90, 90); };
        });

        Add(Make("scandinave", "Scandinave", "Chêne clair, crème, vert sauge, coins très arrondis", "#F6F2EA", "#2F3A33", "#7D857E", "#FFFFFF", "#E8E1D4", "#6F8F72", "#FFFFFF",
            "#EFE8DC", "#7E7F74", "#58785B"), l =>
        {
            l.Title = F("Nunito"); l.Radius = 16; l.HeaderInk = B("#3C3326"); l.HeaderSub = B("#6B5B44");
            var oak = V("#E3C9A0", "#D8BB8D"); var grain = B("#12784F28");
            l.Header = (d, w, h) => { Rect(d, oak, 0, 0, w, h); for (var x = 0.0; x < w; x += 11) Rect(d, grain, x, 0, 3, h); };
        });

        Add(Make("platine", "Platine", "Alu de platine, points stroboscopiques, voyant rouge", "#1B1C1E", "#E9E9EA", "#9A9B9F", "#26272A", "#3A3B3E", "#FF4040", "#FFFFFF",
            "#111214", "#8B8C90", "#FF4040"), l =>
        {
            l.Title = F("Bebas"); l.TitleScale = 1.35; l.Radius = 4; l.Ring = B("#3A3B3E"); l.RingWidth = 1; l.HeaderInk = B("#111111"); l.HeaderSub = B("#333333");
            var alu = G(45, "#8E9095", "#C9CBCF", "#7C7E83"); var dot = B("#8C222222"); var led = B("#FF2D2D");
            var halo = new RadialGradientBrush(C("#99FF2D2D"), C("#00FF2D2D")); halo.Freeze();
            l.Header = (d, w, h) =>
            {
                Rect(d, alu, 0, 0, w, h);
                for (var x = 32.0; x < w - 32; x += 9) Rect(d, dot, x, h - 13, 4, 8);
                d.DrawEllipse(halo, null, new Point(w - 40, h * 0.4), 18, 18); d.DrawEllipse(led, null, new Point(w - 40, h * 0.4), 7, 7);
            };
        });
        return all;
    }
}

/// <summary>The decorated band behind the title of a page.</summary>
public sealed class HeaderArt : FrameworkElement
{
    readonly Look look;
    public HeaderArt(Look look) { this.look = look; ClipToBounds = true; IsHitTestVisible = false; }
    protected override void OnRender(DrawingContext d) { if (ActualWidth > 0) look.Header?.Invoke(d, ActualWidth, ActualHeight); }
}

/// <summary>The theme shared by the phone, the PC and the Apple TV, through the server.</summary>
public static class LookSync
{
    static bool busy;

    public static void Pick(string id)
    {
        var s = App.Settings;
        s.Theme = id; s.ThemeToSend = true; s.Save();
        Show(id);
        _ = Run();
    }

    static void Show(string id)
    {
        Look.Apply(id);
        (Application.Current.MainWindow as MainWindow)?.Rebuild();
    }

    /// <summary>Sends the theme picked here, or takes the one picked on another device.</summary>
    public static async Task Run()
    {
        if (busy) return;
        busy = true;
        var s = App.Settings;
        try
        {
            while (s.ThemeToSend)
            {
                var sent = s.Theme;
                await App.Api.SetLook(sent);
                if (s.Theme == sent) { s.ThemeToSend = false; s.Save(); return; }
            }
            var v = await App.Api.Look();
            if (s.ThemeToSend) return; // picked here meanwhile: it goes at the next pass
            if (v == "") { if (s.Theme != "classic") await App.Api.SetLook(s.Theme); }
            else if (v != s.Theme && Look.ById(v) != null) { s.Theme = v; s.Save(); Show(v); }
        }
        catch { } // server away or not updated yet: tried again later
        finally { busy = false; }
    }
}
