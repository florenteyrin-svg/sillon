using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Sillon;

/// <summary>Small helpers to build the screens in code (the colours and fonts come from the theme, <see cref="Look"/>).</summary>
public static class Ui
{
    // The colours of the current theme (Look.cs)
    public static Brush Bg => Look.Current.Bg;
    public static Brush Card => Look.Current.Card;
    public static Brush CardHover => Look.Current.Hover;
    public static Brush Text => Look.Current.Text;
    public static Brush Dim => Look.Current.Dim;
    public static Brush Accent => Look.Current.Accent;
    public static Brush OnAccent => Look.Current.OnAccent;
    public static readonly Brush Error = Hex("#FF6B7F");
    public static readonly FontFamily Icons = new("Segoe Fluent Icons, Segoe MDL2 Assets");

    public static SolidColorBrush Hex(string hex)
    {
        var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
        b.Freeze();
        return b;
    }

    /// <summary>Titles stay in the normal colour: the quality is told by <see cref="QualityTag"/>, like on the phone.</summary>
    public static Brush QualityBrush(string? quality, Brush? normal = null) => normal ?? Text;

    /// <summary>"Hi-Res · 24/96", "Lossless · CD", "Dolby Atmos", "Standard · MP3 320"; the detail only when it is known.</summary>
    public static string? QualityLabel(string? quality, int bitDepth = 0, int samplingRate = 0, string suffix = "", int bitRate = 0)
    {
        var khz = samplingRate > 0 ? (samplingRate % 1000 == 0 ? (samplingRate / 1000).ToString() : (samplingRate / 1000.0).ToString("0.0", System.Globalization.CultureInfo.InvariantCulture)) : null;
        string? fmt = string.IsNullOrEmpty(suffix) ? null : suffix.Equals("m4a", StringComparison.OrdinalIgnoreCase) ? "AAC" : suffix.ToUpperInvariant();
        return quality switch
        {
            "hires" => "Hi-Res" + (bitDepth > 0 && khz != null ? $" · {bitDepth}/{khz}" : ""),
            "cd" => "Lossless" + (bitDepth is > 0 and <= 16 ? " · CD" : ""),
            "atmos" => "Dolby Atmos",
            "lossy" => "Standard" + (string.Join(" ", new[] { fmt, bitRate > 0 ? bitRate.ToString() : null }.Where(x => x != null)) is { Length: > 0 } d ? " · " + d : ""),
            _ => null,
        };
    }

    /// <summary>The discreet quality line: thin icon + small capitals, dimmed (nothing for an unknown quality).</summary>
    public static FrameworkElement QualityTag(string? quality, string? label = null)
    {
        var text = label ?? QualityLabel(quality);
        if (text == null) return new Border { Visibility = Visibility.Collapsed };
        var glyph = quality switch { "hires" => "\uE9E9", "atmos" => "\uE7F5", "lossy" => "\uEC4F", _ => GDisc };
        var sp = new StackPanel { Orientation = Orientation.Horizontal, Opacity = 0.8, Margin = new Thickness(0, 2, 0, 0) };
        var i = Icon(glyph, 10, Dim);
        i.Margin = new Thickness(0, 0, 4, 0);
        i.VerticalAlignment = VerticalAlignment.Center;
        sp.Children.Add(i);
        var t = T(text.ToUpperInvariant(), 9.5, Dim, FontWeights.SemiBold);
        t.VerticalAlignment = VerticalAlignment.Center;
        sp.Children.Add(t);
        return sp;
    }

    public static TextBlock T(string text, double size = 14, Brush? color = null, FontWeight? weight = null, bool wrap = false) => new()
    {
        Text = text, FontSize = size, Foreground = color ?? Text, FontWeight = weight ?? FontWeights.Normal,
        TextTrimming = TextTrimming.CharacterEllipsis, TextWrapping = wrap ? TextWrapping.Wrap : TextWrapping.NoWrap,
    };

    public static string Up(string s, bool upper) => upper ? s.ToUpper(new System.Globalization.CultureInfo("fr-FR")) : s;

    /// <summary>A title in the theme's lettering: 28 and more for a page, less for a section.</summary>
    public static TextBlock H(string text, double size, Brush? color = null, bool wrap = false)
    {
        var l = Look.Current;
        var page = size >= 28;
        var font = page ? l.Title : l.SectionFont;
        var t = T(Up(text, page ? l.Upper : l.SectionUpper), size, color ?? (page ? Text : l.SectionInk), font == null ? FontWeights.Bold : FontWeights.Normal, wrap);
        if (font == null) return t;
        t.FontFamily = font;
        t.FontSize = size * (page || l.SectionFont == l.Title ? l.TitleScale : 0.9);
        if (page && l.Glow is { } glow && !wrap) t.Effect = new System.Windows.Media.Effects.DropShadowEffect { Color = glow, BlurRadius = 18, ShadowDepth = 0, Opacity = 0.9 };
        if (!page && l.SectionChip != null && color == null) { t.Background = l.SectionChip; t.Padding = new Thickness(10, 5, 10, 3); t.HorizontalAlignment = HorizontalAlignment.Left; }
        return t;
    }

    /// <summary>The big title of a page on its decorated band, which fills the page's margins (32, 24).</summary>
    public static FrameworkElement Banner(string title, string? subtitle = null, FrameworkElement? above = null, bool fill = true)
    {
        var l = Look.Current;
        var sp = new StackPanel();
        if (above != null) sp.Children.Add(above);
        var t = H(title, l.IsClassic ? 30 : 34, l.HeaderInk);
        t.HorizontalAlignment = HorizontalAlignment.Left;
        if (l.Id == "disquaire") sp.Children.Add(new Border { Child = t, BorderBrush = l.HeaderInk, BorderThickness = new Thickness(3), Padding = new Thickness(12, 8, 12, 2), HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 6, 0, 8), RenderTransformOrigin = new Point(0, 0.5), RenderTransform = new RotateTransform(-2) });
        else sp.Children.Add(t);
        if (subtitle != null) sp.Children.Add(T(subtitle, 14, l.HeaderSub));
        if (l.Header == null) { sp.Margin = fill ? new Thickness(0, 0, 0, 18) : new Thickness(32, 24, 32, 12); return sp; }
        sp.Margin = new Thickness(32, 26, 32, 26);
        var g = new Grid { Margin = fill ? new Thickness(-32, -24, -32, 20) : new Thickness(0, 0, 0, 16) };
        g.Children.Add(new HeaderArt(l));
        g.Children.Add(sp);
        return g;
    }

    public static TextBlock Icon(string glyph, double size = 16, Brush? color = null) => new()
    {
        Text = glyph, FontFamily = Icons, FontSize = size, Foreground = color ?? Text,
        VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center,
    };

    // Segoe MDL2 / Fluent glyphs
    public const string GPlay = "", GPause = "", GPrev = "", GNext = "", GShuffle = "",
        GRepeat = "", GRepeatOne = "", GVolume = "", GHeart = "", GHeartFill = "",
        GLyrics = "", GQueue = "", GDevices = "", GMini = "", GBack = "", GSearch = "",
        GHome = "", GAlbum = "", GPerson = "", GLibrary = "", GServer = "", GSettings = "",
        GPhone = "", GPc = "", GSpeaker = "", GClose = "", GRefresh = "", GPlaylist = "",
        GSongs = "", GStar = "", GCheck = "", GExpand = "",
        GDisc = "\uE8D6", GUpload = "\uE898", GDelete = "\uE74D";

    /// <summary>An image loaded from the server (or Apple), cached by WPF, decoded at the size shown.</summary>
    public static Image Img(string? url, double size, double radius = 6)
    {
        var img = new Image { Width = size, Height = size, Stretch = Stretch.UniformToFill };
        SetSource(img, url, (int)(size * 1.5));
        img.Clip = new RectangleGeometry(new Rect(0, 0, size, size), radius, radius);
        return img;
    }

    /// <summary>A cover in the shape of the theme: square, rounded, round with a chrome ring, with its hard shadow...</summary>
    public static FrameworkElement Cover(string? url, double size, double radius = 8)
    {
        var l = Look.Current;
        if (l.IsClassic) return Img(url, size, radius);
        var r = Math.Min(l.Radius * Math.Max(size / 170, 0.6), size / 2);
        var img = Img(url, size, r);
        if (l.Ring == null && l.HardShadow == null) return img;
        var g = new Grid { Width = size, Height = size };
        if (l.HardShadow != null) g.Children.Add(new Border { Background = l.HardShadow, Margin = new Thickness(5, 5, -5, -5) });
        g.Children.Add(img);
        if (l.Ring != null) g.Children.Add(new Border { BorderBrush = l.Ring, BorderThickness = new Thickness(l.RingWidth), CornerRadius = new CornerRadius(r) });
        return g;
    }

    public static void SetSource(Image img, string? url, int decode = 300)
    {
        if (string.IsNullOrEmpty(url)) { img.Tag = null; img.Source = null; return; }
        if (img.Tag as string == url && img.Source != null) return;
        img.Tag = url;
        if (!LocalCache.IsWeb(url))
        {
            try
            {
                var bi = new BitmapImage();
                bi.BeginInit();
                bi.UriSource = new Uri(url);
                bi.DecodePixelWidth = decode;
                bi.CacheOption = BitmapCacheOption.OnLoad;
                bi.EndInit();
                img.Source = bi;
            }
            catch { img.Source = null; }
            return;
        }
        // covers are kept on the disk: read at once next time instead of asking the server again
        img.Source = null;
        _ = Load();
        async Task Load()
        {
            var bi = await LocalCache.Cover(url, decode);
            if (img.Tag as string == url) img.Source = bi;
        }
    }

    /// <summary>A flat clickable area (no Windows 95 button look).</summary>
    public static Button Btn(UIElement content, Action onClick, string? tip = null, double padding = 8, Brush? bg = null, double radius = 8)
    {
        var b = new Button { Content = content, Padding = new Thickness(padding), ToolTip = tip, Cursor = Cursors.Hand, Background = bg ?? Brushes.Transparent };
        b.Template = FlatTemplate(radius);
        b.Click += (_, _) => onClick();
        return b;
    }

    public static Button IconBtn(string glyph, Action onClick, string tip, double size = 16, Brush? color = null) =>
        Btn(Icon(glyph, size, color), onClick, tip, 8, null, 20);

    public static Button Pill(string text, Action onClick, bool primary = false, string? glyph = null)
    {
        var sp = new StackPanel { Orientation = Orientation.Horizontal };
        if (glyph != null) { var i = Icon(glyph, 14, primary ? OnAccent : Accent); i.Margin = new Thickness(0, 0, 8, 0); sp.Children.Add(i); }
        sp.Children.Add(T(text, 14, primary ? OnAccent : Accent, FontWeights.SemiBold));
        var b = Btn(sp, onClick, null, 0, primary ? Accent : Card, 10);
        b.Padding = new Thickness(18, 9, 18, 9);
        return b;
    }

    static ControlTemplate FlatTemplate(double radius)
    {
        var t = new ControlTemplate(typeof(Button));
        var border = new FrameworkElementFactory(typeof(Border), "bd");
        border.SetValue(Border.CornerRadiusProperty, new CornerRadius(radius));
        border.SetBinding(Border.BackgroundProperty, new System.Windows.Data.Binding("Background") { RelativeSource = System.Windows.Data.RelativeSource.TemplatedParent });
        border.SetBinding(Border.PaddingProperty, new System.Windows.Data.Binding("Padding") { RelativeSource = System.Windows.Data.RelativeSource.TemplatedParent });
        var cp = new FrameworkElementFactory(typeof(ContentPresenter));
        cp.SetValue(ContentPresenter.HorizontalAlignmentProperty, HorizontalAlignment.Center);
        cp.SetValue(ContentPresenter.VerticalAlignmentProperty, VerticalAlignment.Center);
        border.AppendChild(cp);
        t.VisualTree = border;
        var hover = new Trigger { Property = UIElement.IsMouseOverProperty, Value = true };
        hover.Setters.Add(new Setter(UIElement.OpacityProperty, 0.8));
        t.Triggers.Add(hover);
        var off = new Trigger { Property = UIElement.IsEnabledProperty, Value = false };
        off.Setters.Add(new Setter(UIElement.OpacityProperty, 0.35));
        t.Triggers.Add(off);
        return t;
    }

    /// <summary>A row or tile that reacts to the mouse and to clicks.</summary>
    public static Border Clickable(UIElement child, Action onClick, double radius = 8, Thickness? padding = null)
    {
        var b = new Border { Child = child, CornerRadius = new CornerRadius(radius), Background = Brushes.Transparent, Cursor = Cursors.Hand, Padding = padding ?? new Thickness(6) };
        b.MouseEnter += (_, _) => b.Background = CardHover;
        b.MouseLeave += (_, _) => b.Background = Brushes.Transparent;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return b;
    }

    public static ScrollViewer Scroll(UIElement content) => new()
    {
        Content = content, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
        PanningMode = PanningMode.VerticalOnly,
    };

    /// <summary>
    /// A horizontal row (albums, playlists). The mouse wheel scrolls the page, not the row: a row would catch it
    /// and the page would not move. Shift + wheel scrolls the row sideways.
    /// </summary>
    public static ScrollViewer HScroll(UIElement content)
    {
        var sv = new ScrollViewer
        {
            Content = content, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
        };
        sv.PreviewMouseWheel += (o, e) =>
        {
            if (Keyboard.Modifiers.HasFlag(ModifierKeys.Shift))
            {
                sv.ScrollToHorizontalOffset(sv.HorizontalOffset - e.Delta);
                e.Handled = true;
                return;
            }
            e.Handled = true;
            if (VisualTreeHelper.GetParent(sv) is UIElement parent)
                parent.RaiseEvent(new MouseWheelEventArgs(e.MouseDevice, e.Timestamp, e.Delta) { RoutedEvent = UIElement.MouseWheelEvent, Source = sv });
        };
        return sv;
    }

    public static TextBox Input(string placeholder, string value = "", bool password = false)
    {
        var tb = new TextBox
        {
            Text = value, FontSize = 14, Padding = new Thickness(10, 8, 10, 8), Background = Card, Foreground = Text,
            BorderBrush = CardHover, CaretBrush = Text, Tag = placeholder, ToolTip = placeholder,
        };
        return tb;
    }

    public static PasswordBox Password() => new()
    {
        FontSize = 14, Padding = new Thickness(10, 8, 10, 8), Background = Card, Foreground = Text, BorderBrush = CardHover, CaretBrush = Text,
    };

    public static FrameworkElement Labeled(string label, FrameworkElement field)
    {
        var sp = new StackPanel { Margin = new Thickness(0, 0, 0, 10) };
        sp.Children.Add(T(label, 12, Dim));
        field.Margin = new Thickness(0, 4, 0, 0);
        sp.Children.Add(field);
        return sp;
    }

    public static string Time(double seconds)
    {
        if (double.IsNaN(seconds) || seconds < 0) seconds = 0;
        var s = (int)seconds;
        return s >= 3600 ? $"{s / 3600}:{s / 60 % 60:00}:{s % 60:00}" : $"{s / 60}:{s % 60:00}";
    }

    public static Grid Columns(params (UIElement el, GridLength width)[] cols)
    {
        var g = new Grid();
        for (var i = 0; i < cols.Length; i++)
        {
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = cols[i].width });
            Grid.SetColumn(cols[i].el, i);
            g.Children.Add(cols[i].el);
        }
        return g;
    }

    public static GridLength Star => new(1, GridUnitType.Star);
    public static GridLength Auto => GridLength.Auto;
    public static GridLength Px(double v) => new(v);
}
