using System.Windows;
using System.Windows.Controls;
using static Sillon.Ui;

namespace Sillon;

/// <summary>First start: the server address and the Sillon account (the password is not kept, only the account's key).</summary>
public class LoginWindow : Window
{
    public LoginWindow()
    {
        Title = "Sillon";
        Width = 420; Height = 470;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        ResizeMode = ResizeMode.NoResize;
        Background = Bg;
        TitleBar.Colour(this, Bg);
        Icon = new System.Windows.Media.Imaging.BitmapImage(new Uri("pack://application:,,,/sillon.ico"));

        var server = Input("Adresse du serveur", "https://");
        var user = Input("Utilisateur", "admin");
        var pass = Password();
        var error = T("", 13, Error, wrap: true);
        Button? go = null;
        go = Pill("Se connecter", async () =>
        {
            go!.IsEnabled = false;
            error.Text = "";
            try
            {
                await App.Api.SignIn(server.Text, user.Text, pass.Password);
                App.StartMain();
            }
            catch (Exception ex) { error.Text = ex.Message; }
            go.IsEnabled = true;
        }, primary: true);
        go.HorizontalAlignment = HorizontalAlignment.Stretch;

        var sp = new StackPanel { Margin = new Thickness(36) };
        sp.Children.Add(H("Sillon", 32));
        sp.Children.Add(new TextBlock { Text = "Connecte-toi à ton serveur", Foreground = Dim, FontSize = 14, Margin = new Thickness(0, 4, 0, 24) });
        sp.Children.Add(Labeled("Adresse du serveur (ton domaine, ou http://IP-DU-SERVEUR:4747)", server));
        sp.Children.Add(Labeled("Utilisateur", user));
        sp.Children.Add(Labeled("Mot de passe", pass));
        sp.Children.Add(error);
        go.Margin = new Thickness(0, 12, 0, 0);
        sp.Children.Add(go);
        Content = sp;
    }
}
