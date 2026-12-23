using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using static Sillon.Ui;

namespace Sillon;

/// <summary>A small player always on top: cover, title, controls, progress. Drag it anywhere; ⤢ brings the window back.</summary>
public class MiniPlayer : Window
{
    readonly Player player;
    readonly Image art = Img(null, 76, 8);
    readonly TextBlock title = T("", 14, Text, FontWeights.SemiBold), artist = T("", 12, Dim);
    readonly TextBlock play = Icon(GPlay, 18);
    readonly TextBlock shuffleGlyph = Icon(GShuffle, 14), repeatGlyph = Icon(GRepeat, 14);
    readonly ProgressBar progress = new() { Height = 3, Minimum = 0, Maximum = 1, Foreground = Ui.Text, Background = Look.Current.Track, BorderThickness = new Thickness(0) };

    public MiniPlayer(Player player, Action expand)
    {
        this.player = player;
        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ResizeMode = ResizeMode.NoResize;
        Width = 380; Height = 100;
        var wa = SystemParameters.WorkArea;
        Left = wa.Right - Width - 20; Top = wa.Bottom - Height - 20;

        var info = new StackPanel { Margin = new Thickness(12, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
        info.Children.Add(title); info.Children.Add(artist);
        var controls = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 4, 0, 4) };
        controls.Children.Add(Btn(shuffleGlyph, player.ToggleShuffle, "Aléatoire"));
        controls.Children.Add(IconBtn(GPrev, player.Previous, "Précédent", 14));
        controls.Children.Add(Btn(play, player.Toggle, "Lecture / pause"));
        controls.Children.Add(IconBtn(GNext, () => player.Next(), "Suivant", 14));
        controls.Children.Add(Btn(repeatGlyph, player.CycleRepeat, "Répéter"));
        info.Children.Add(controls);
        info.Children.Add(progress);
        var side = new StackPanel { VerticalAlignment = VerticalAlignment.Top };
        side.Children.Add(IconBtn(GExpand, () => { Close(); expand(); }, "Ouvrir Sillon", 12));
        var g = Columns((art, Auto), (info, Star), (side, Auto));
        Content = new Border { Background = Look.Current.IsClassic ? Hex("#E61C1C22") : Card, CornerRadius = new CornerRadius(16), Padding = new Thickness(12), Child = g, BorderBrush = Look.Current.IsClassic ? Hex("#33FFFFFF") : Look.Current.Line, BorderThickness = new Thickness(1) };
        MouseLeftButtonDown += (_, e) => { if (e.ButtonState == MouseButtonState.Pressed) DragMove(); };
        Refresh();
    }

    public void Refresh()
    {
        var t = player.Current;
        title.Text = t?.Title ?? "Rien en lecture";
        title.Foreground = QualityBrush(t?.Quality);
        artist.Text = t?.Artist ?? "";
        SetSource(art, t == null ? null : App.Api.ArtFor(t, 200), 150);
        play.Text = player.IsPlaying ? GPause : GPlay;
        shuffleGlyph.Foreground = player.Shuffle ? Accent : Dim;
        repeatGlyph.Text = player.Repeat == 2 ? GRepeatOne : GRepeat;
        repeatGlyph.Foreground = player.Repeat > 0 ? Accent : Dim;
        RefreshPosition();
    }

    public void RefreshPosition()
    {
        var d = player.Engine.Duration.TotalSeconds;
        progress.Value = d > 0 ? player.Engine.Position.TotalSeconds / d : 0;
    }
}
