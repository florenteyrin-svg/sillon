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
        var body = new StackPanel { Margin = new Thickness(32, 24, 32, 32), MaxWidth = 640, HorizontalAlignment = HorizontalAlignment.Left };
        body.Children.Add(T("Réglages", 30, Text, FontWeights.Bold));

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
        return Task.FromResult<UIElement>(Scroll(body));
    }

    static TextBlock Sec(string t) { var b = T(t, 20, Text, FontWeights.Bold); b.Margin = new Thickness(0, 24, 0, 8); return b; }
}
