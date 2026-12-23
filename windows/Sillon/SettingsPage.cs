using System.Windows;
using System.Windows.Controls;
using static Sillon.Ui;

namespace Sillon;

/// <summary>Sound card and bit-perfect mode, Music Assistant, account.</summary>
public static class SettingsPage
{
    public static Task<UIElement> Build()
    {
        var s = App.Settings;
        var page = new StackPanel { Margin = new Thickness(32, 24, 32, 32) };
        page.Children.Add(Banner("Réglages"));
        page.Children.Add(Sec("Thème"));
        page.Children.Add(T("Le même sur ton téléphone, ton PC et ton Apple TV : change-le ici, les autres suivent.", 13, Dim, wrap: true));
        page.Children.Add(Themes());
        var body = new StackPanel { MaxWidth = 640, HorizontalAlignment = HorizontalAlignment.Left };
        page.Children.Add(body);

        body.Children.Add(Sec("Grand lecteur"));
        var skins = new StackPanel { Orientation = Orientation.Horizontal };
        foreach (var (key, label) in new[] { ("objet", "Objet"), ("original", "Pochette") })
        {
            var b = Pill(label, () => { s.PlayerSkin = key; s.Save(); ((MainWindow)Application.Current.MainWindow).ReloadPage(); }, s.PlayerSkin == key);
            b.Margin = new Thickness(0, 0, 8, 8);
            skins.Children.Add(b);
        }
        body.Children.Add(skins);
        body.Children.Add(T("Clique sur la pochette en bas à gauche pour l'ouvrir. Objet : vinyle pour le Hi-Res, CD pour le Lossless, cassette pour le MP3, bande magnétique pour le Dolby Atmos.", 12, Dim, wrap: true));

        body.Children.Add(Sec("Son"));
        var devices = AudioEngine.Devices();
        var combo = new ComboBox { Margin = new Thickness(0, 4, 0, 0) };
        combo.Items.Add(new ComboBoxItem { Content = "Sortie par défaut de Windows", Tag = null });
        foreach (var (id, name) in devices) combo.Items.Add(new ComboBoxItem { Content = name, Tag = id });
        combo.SelectedIndex = Math.Max(0, devices.FindIndex(d => d.id == s.OutputDeviceId) + 1);
        combo.SelectionChanged += (_, _) =>
        {
            s.OutputDeviceId = (combo.SelectedItem as ComboBoxItem)?.Tag as string;
            s.Save();
            App.Player.ReopenOutput();
        };
        body.Children.Add(Labeled("Carte son / DAC", combo));
        var exclusive = new CheckBox { Content = "Bit-perfect (mode exclusif) : le son part tel quel, sans le mixeur de Windows", IsChecked = s.Exclusive, Foreground = Ui.Text };
        exclusive.Click += (_, _) => { s.Exclusive = exclusive.IsChecked == true; s.Save(); App.Player.ReopenOutput(); };
        body.Children.Add(exclusive);
        body.Children.Add(T("Bit-perfect : pendant que Sillon joue, la carte son est à lui seul (Windows ne peut pas mélanger d'autres sons sans toucher " +
            "à la musique). Dès que tu mets en pause, elle est rendue à Windows : un jeu ou une vidéo s'entend de nouveau. Le volume est celui de la carte son. " +
            "Décoché : Sillon passe par le mixeur de Windows, avec les autres sons en même temps, mais Windows convertit la musique au format de la carte. " +
            "Sous le titre, « Bit-perfect » confirme que le fichier arrive intact ; « Mode partagé » que la carte est occupée ou refuse ce format.", 12, Dim, wrap: true));

        body.Children.Add(Sec("Music Assistant"));
        var ma = Input("Adresse", s.MaUrl);
        var token = Password();
        token.Password = s.MaToken;
        body.Children.Add(Labeled("Adresse de Music Assistant", ma));
        body.Children.Add(Labeled("Jeton (si demandé)", token));
        body.Children.Add(Pill("Enregistrer", () => { s.MaUrl = ma.Text.Trim(); s.MaToken = token.Password; s.Save(); ((MainWindow)Application.Current.MainWindow).Toast("Enregistré"); }));

        body.Children.Add(Sec("Compte"));
        body.Children.Add(T($"{s.UserName} sur {s.ServerUrl}", 14, Dim));
        var logout = Pill("Se déconnecter", () =>
        {
            s.ApiKey = ""; s.Save();
            App.Player.Engine.Close();
            var login = new LoginWindow();
            var old = Application.Current.MainWindow;
            Application.Current.MainWindow = login;
            login.Show();
            old?.Close();
        });
        logout.HorizontalAlignment = HorizontalAlignment.Left;
        logout.Margin = new Thickness(0, 8, 0, 0);
        body.Children.Add(logout);
        body.Children.Add(T($"Sillon pour Windows {typeof(SettingsPage).Assembly.GetName().Version?.ToString(3)}", 12, Dim));
        return Task.FromResult<UIElement>(Scroll(page));
    }

    static UIElement Themes()
    {
        var g = new WrapPanel { Margin = new Thickness(0, 10, 0, 0) };
        foreach (var l in Look.All)
        {
            var on = l == Look.Current;
            var name = new TextBlock { Text = Up(l.Name, l.Upper), FontSize = 17 * Math.Min(l.TitleScale, 1.2), Foreground = l.HeaderInk, Margin = new Thickness(12, 10, 12, 0), TextTrimming = TextTrimming.CharacterEllipsis };
            if (l.Title != null) name.FontFamily = l.Title; else name.FontWeight = FontWeights.Bold;
            var band = new Grid { Height = 52, ClipToBounds = true };
            band.Children.Add(new HeaderArt(l));
            band.Children.Add(name);
            var foot = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(12, 9, 12, 9) };
            foreach (var c in new[] { l.Accent, l.Card, l.Dim })
                foot.Children.Add(new Border { Width = 16, Height = 16, CornerRadius = new CornerRadius(8), Background = c, BorderBrush = l.Line, BorderThickness = new Thickness(1), Margin = new Thickness(0, 0, 6, 0) });
            var sp = new StackPanel();
            sp.Children.Add(band); sp.Children.Add(foot);
            var card = new Border { Width = 200, Child = sp, Background = l.Bg, BorderBrush = on ? Accent : Look.Current.Line, BorderThickness = new Thickness(on ? 3 : 1), Margin = new Thickness(on ? 0 : 2), ToolTip = l.Blurb };
            g.Children.Add(Clickable(card, () => LookSync.Pick(l.Id), 6, new Thickness(4)));
        }
        return g;
    }

    static TextBlock Sec(string t) { var b = H(t, 20); b.Margin = new Thickness(0, 24, 0, 8); return b; }
}
