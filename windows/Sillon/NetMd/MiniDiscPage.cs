// Sillon — MiniDisc (NetMD) support. GNU General Public License version 2 (LICENSE-GPL-2.0.txt).

using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using static Sillon.Ui;

namespace Sillon.NetMd;

/// <summary>The MiniDisc page: the recorder and its disc, the « À graver » list, sending.</summary>
public static class MiniDiscPage
{
    static MainWindow Main => (MainWindow)Application.Current.MainWindow;
    static Settings S => App.Settings;
    static bool autoRefreshed;
    static bool expanded;

    public static Wireformat Mode
    {
        get => S.MdMode switch { "sp" => Wireformat.Pcm, "lp4" => Wireformat.Lp4, _ => Wireformat.Lp2 };
        set { S.MdMode = value switch { Wireformat.Pcm => "sp", Wireformat.Lp4 => "lp4", _ => "lp2" }; S.Save(); }
    }

    /// <summary>Adds songs to « À graver » (library songs only: Apple Music songs must be downloaded first).</summary>
    public static int Add(IEnumerable<Track> tracks, string? name = null)
    {
        var have = S.MdBasket.Select(t => t.Id).ToHashSet();
        var added = 0;
        foreach (var t in tracks)
        {
            if (t.IsCatalog || have.Contains(t.Id)) continue;
            S.MdBasket.Add(t);
            have.Add(t.Id);
            added++;
        }
        if (string.IsNullOrWhiteSpace(S.MdTitle) && !string.IsNullOrWhiteSpace(name)) S.MdTitle = name;
        S.Save();
        return added;
    }

    /// <summary>From an album or a playlist: add it and open the MiniDisc page.</summary>
    public static void AddAndOpen(IEnumerable<Track> tracks, string name)
    {
        var n = Add(tracks, name);
        Main.Toast(n > 0 ? $"{n} titres ajoutés à « À graver »" : "Déjà dans « À graver »");
        Main.Navigate(Build);
    }

    public static Task<UIElement> Build()
    {
        var body = new StackPanel { Margin = new Thickness(32, 24, 32, 32) };
        body.Children.Add(T("MiniDisc", 30, Text, FontWeights.Bold));
        body.Children.Add(T("Envoie tes compiles sur un MiniDisc par USB (NetMD).", 14, Dim));

        var device = new StackPanel();
        var basket = new StackPanel();
        var progress = new StackPanel();
        var log = new TextBlock { FontFamily = new FontFamily("Consolas"), FontSize = 11, Foreground = Dim, TextWrapping = TextWrapping.Wrap };

        body.Children.Add(Section("Lecteur"));
        body.Children.Add(Card(device));
        body.Children.Add(Section("À graver"));
        var title = Input("Nom du disque", S.MdTitle);
        title.TextChanged += (_, _) => { S.MdTitle = title.Text; S.Save(); };
        var basketCard = new StackPanel();
        basketCard.Children.Add(Labeled("Nom du disque", title));
        basketCard.Children.Add(basket);
        basketCard.Children.Add(progress);
        body.Children.Add(Card(basketCard));
        body.Children.Add(Section("Journal"));
        var logRow = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 8) };
        logRow.Children.Add(Pill("Ouvrir le fichier du journal", () =>
        {
            try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("notepad.exe", MiniDisc.LogFile) { UseShellExecute = true }); }
            catch (Exception e) { Main.Toast(e.Message); }
        }));
        body.Children.Add(logRow);
        body.Children.Add(Card(log));

        string? shown = null;
        void Render()
        {
            // The recorder and the list only change with these: progress alone does not rebuild them
            var key = $"{MiniDisc.Status}|{MiniDisc.Current?.GetHashCode()}|{MiniDisc.Busy}|{MiniDisc.NeedsDriver}";
            if (key != shown)
            {
                shown = key;
                RenderDevice(device);
                RenderBasket(basket);
            }
            RenderProgress(progress);
            lock (MiniDisc.Log) log.Text = string.Join("\n", MiniDisc.Log.TakeLast(14));
        }
        Render();
        var root = Scroll(body);
        Action changed = () => Render();
        root.Loaded += (_, _) => { MiniDisc.Changed -= changed; MiniDisc.Changed += changed; };
        root.Unloaded += (_, _) => MiniDisc.Changed -= changed;
        if (MiniDisc.Current == null && !MiniDisc.Busy && !autoRefreshed) { autoRefreshed = true; _ = MiniDisc.Refresh(); }
        return Task.FromResult<UIElement>(root);
    }

    static TextBlock Section(string text)
    {
        var t = T(text, 20, Text, FontWeights.Bold);
        t.Margin = new Thickness(0, 22, 0, 10);
        return t;
    }

    static Border Card(UIElement child) => new() { Background = Ui.Card, CornerRadius = new CornerRadius(12), Padding = new Thickness(18), Child = child };

    static void RenderDevice(StackPanel sp)
    {
        sp.Children.Clear();
        var c = MiniDisc.Current;
        var head = new StackPanel();
        if (c == null)
        {
            head.Children.Add(T(MiniDisc.Status, 14, Text, wrap: true));
        }
        else
        {
            head.Children.Add(T(c.Device, 16, Text, FontWeights.SemiBold));
            if (!c.DiscPresent) head.Children.Add(T("Aucun disque dans le lecteur.", 14, Dim));
            else
            {
                head.Children.Add(T($"Disque « {(c.Title.Length > 0 ? c.Title : "sans nom")} » · {c.Tracks.Count} pistes{(c.WriteProtected ? " · protégé en écriture" : "")}", 14, Dim, wrap: true));
                head.Children.Add(T($"Libre : {Time(c.LeftSp)} en SP · {Time(c.LeftSp * 2)} en LP2 · {Time(c.LeftSp * 4)} en LP4", 14, Accent, FontWeights.SemiBold));
            }
        }
        var refresh = Pill("Actualiser", () => _ = MiniDisc.Refresh(), false, GRefresh);
        refresh.IsEnabled = !MiniDisc.Busy;
        sp.Children.Add(Columns((head, Star), (refresh, Auto)));

        if (c is { DiscPresent: true, Tracks.Count: > 0 })
        {
            var list = new StackPanel { Margin = new Thickness(0, 12, 0, 0) };
            var checks = new List<(CheckBox box, MiniDisc.DiscTrack track)>();
            var delSel = Pill("Supprimer la sélection", () => { }, false, GDelete);
            void UpdateSel()
            {
                var n = checks.Count(x => x.box.IsChecked == true);
                ((TextBlock)((StackPanel)delSel.Content).Children[^1]).Text = n > 0 ? $"Supprimer la sélection ({n})" : "Supprimer la sélection";
                delSel.IsEnabled = n > 0 && !MiniDisc.Busy;
            }
            foreach (var t in c.Tracks)
            {
                var box = new CheckBox { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 10, 0), IsEnabled = !MiniDisc.Busy };
                box.Checked += (_, _) => UpdateSel();
                box.Unchecked += (_, _) => UpdateSel();
                checks.Add((box, t));
                var n = T(t.Number.ToString(), 13, Dim); n.Width = 30; n.VerticalAlignment = VerticalAlignment.Center;
                var name = T(t.Title.Length > 0 ? t.Title : "(sans titre)", 13, Text); name.VerticalAlignment = VerticalAlignment.Center;
                var len = T(Time(t.Seconds), 13, Dim); len.VerticalAlignment = VerticalAlignment.Center;
                var row = Columns((box, Auto), (n, Auto), (name, Star), (len, Auto));
                row.Margin = new Thickness(0, 2, 0, 2);
                list.Children.Add(row);
            }
            delSel.Click += (_, _) =>
            {
                var sel = checks.Where(x => x.box.IsChecked == true).Select(x => x.track).ToList();
                if (sel.Count == 0) return;
                var names = string.Join("\n", sel.Take(8).Select(x => $"{x.Number}. {x.Title}")) + (sel.Count > 8 ? $"\n… et {sel.Count - 8} autres" : "");
                if (MessageBox.Show(Main, $"Supprimer {sel.Count} piste{(sel.Count > 1 ? "s" : "")} du MiniDisc ?\n\n{names}\n\nC'est définitif.",
                        "MiniDisc", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) == MessageBoxResult.Yes)
                    _ = MiniDisc.Erase(sel.Select(x => x.Number).ToList());
            };
            var eraseAll = Pill("Effacer tout le disque", () =>
            {
                if (MessageBox.Show(Main, $"Effacer tout le MiniDisc « {(c.Title.Length > 0 ? c.Title : "sans nom")} » ({c.Tracks.Count} pistes) ?\n\nToutes les pistes et le nom du disque seront supprimés. C'est définitif.",
                        "MiniDisc", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) == MessageBoxResult.Yes)
                    _ = MiniDisc.Erase(null);
            }, false, GDelete);
            eraseAll.Margin = new Thickness(10, 0, 0, 0);
            eraseAll.IsEnabled = !MiniDisc.Busy;
            UpdateSel();
            var actions = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 12, 0, 0) };
            actions.Children.Add(delSel);
            actions.Children.Add(eraseAll);
            list.Children.Add(actions);
            var exp = new Expander { Header = T("Contenu du disque", 13, Accent), Content = list, Margin = new Thickness(0, 10, 0, 0), Foreground = Text, IsExpanded = expanded };
            exp.Expanded += (_, _) => expanded = true;
            exp.Collapsed += (_, _) => expanded = false;
            sp.Children.Add(exp);
        }

        if (MiniDisc.NeedsDriver || c == null)
        {
            var help = new StackPanel { Margin = new Thickness(0, 14, 0, 0) };
            help.Children.Add(T("Première fois : installer le pilote WinUSB (une seule fois)", 13, Text, FontWeights.SemiBold));
            foreach (var line in new[]
            {
                "1. Télécharge Zadig sur zadig.akeo.ie et lance-le (pas besoin de l'installer).",
                "2. Branche le MZ-N707 allumé, avec un disque. Dans Zadig : menu Options → « List All Devices ».",
                "3. Choisis le lecteur dans la liste (souvent « NetMD Walkman » ou « Net MD », id 054C 0086).",
                "4. À droite de la flèche, choisis « WinUSB », puis « Replace Driver » (ou « Install Driver »). Attends la fin.",
                "5. Débranche et rebranche le lecteur, puis « Actualiser » ici.",
                "SonicStage n'utilisera plus ce lecteur ensuite (Web MiniDisc et Sillon, oui).",
            })
                help.Children.Add(T(line, 13, Dim, wrap: true));
            sp.Children.Add(help);
        }
    }

    static void RenderBasket(StackPanel sp)
    {
        sp.Children.Clear();
        var tracks = S.MdBasket;
        var mode = Mode;

        var modes = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 4, 0, 4) };
        foreach (var (w, label) in new[] { (Wireformat.Pcm, "SP"), (Wireformat.Lp2, "LP2"), (Wireformat.Lp4, "LP4") })
        {
            var b = Pill(label, () => { Mode = w; RenderBasket(sp); }, mode == w);
            b.Margin = new Thickness(0, 0, 8, 0);
            b.IsEnabled = !MiniDisc.Busy;
            modes.Children.Add(b);
        }
        sp.Children.Add(modes);
        sp.Children.Add(T(mode switch
        {
            Wireformat.Pcm => "SP : la meilleure qualité, 74/80 min par disque. Le lecteur encode lui-même (envoi plus lent).",
            Wireformat.Lp2 => "LP2 : très bonne qualité (ATRAC3 132 kb/s), deux fois plus de musique.",
            _ => "LP4 : qualité correcte (ATRAC3 66 kb/s), quatre fois plus de musique.",
        }, 12, Dim, wrap: true));

        var need = MiniDisc.NeededSeconds(tracks, mode);
        var free = MiniDisc.FreeSeconds(mode);
        var fits = free == null || need <= free;
        var summary = $"{tracks.Count} titres · {Time(tracks.Sum(t => t.Duration))}";
        if (free != null) summary += fits ? $" · ça rentre (il reste {Time(free.Value)} en {MiniDisc.ModeName(mode)})" : $" · trop long : il reste {Time(free.Value)} en {MiniDisc.ModeName(mode)}";
        var sum = T(summary, 14, fits ? Text : Error, FontWeights.SemiBold, wrap: true);
        sum.Margin = new Thickness(0, 12, 0, 8);
        sp.Children.Add(sum);

        if (tracks.Count == 0)
        {
            sp.Children.Add(T("Vide. Sur un album ou une playlist, clique « MiniDisc » ; sur un titre, clic droit → « Ajouter à graver (MiniDisc) ».", 13, Dim, wrap: true));
            return;
        }

        var list = new StackPanel();
        for (var i = 0; i < tracks.Count; i++)
        {
            var idx = i;
            var t = tracks[i];
            var n = T((i + 1).ToString(), 13, Dim); n.Width = 30; n.VerticalAlignment = VerticalAlignment.Center;
            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            info.Children.Add(T(t.Title, 13, Text));
            info.Children.Add(T(t.Artist, 12, Dim));
            var d = T(Time(t.Duration), 12, Dim); d.VerticalAlignment = VerticalAlignment.Center; d.Margin = new Thickness(8, 0, 8, 0);
            var up = IconBtn("", () => { if (idx > 0) { (tracks[idx - 1], tracks[idx]) = (tracks[idx], tracks[idx - 1]); S.Save(); RenderBasket(sp); } }, "Monter", 12, Dim);
            var down = IconBtn("", () => { if (idx < tracks.Count - 1) { (tracks[idx + 1], tracks[idx]) = (tracks[idx], tracks[idx + 1]); S.Save(); RenderBasket(sp); } }, "Descendre", 12, Dim);
            var del = IconBtn(GDelete, () => { tracks.RemoveAt(idx); S.Save(); RenderBasket(sp); }, "Retirer", 13, Dim);
            foreach (var b in new[] { up, down, del }) b.IsEnabled = !MiniDisc.Busy;
            list.Children.Add(Columns((n, Auto), (info, Star), (d, Auto), (up, Auto), (down, Auto), (del, Auto)));
        }
        sp.Children.Add(list);

        var actions = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 14, 0, 0) };
        var send = Pill("Envoyer sur le MiniDisc", () =>
        {
            if (MiniDisc.Current is not { DiscPresent: true }) { Main.Toast("Branche le lecteur avec un disque, puis « Actualiser »."); return; }
            if (!fits) { Main.Toast("La compile est trop longue pour la place libre : enlève des titres ou passe en LP2/LP4."); return; }
            _ = MiniDisc.Send(tracks.ToList(), mode, S.MdTitle);
        }, true, GUpload);
        send.IsEnabled = !MiniDisc.Busy;
        actions.Children.Add(send);
        var clear = Pill("Vider la liste", () => { tracks.Clear(); S.MdTitle = ""; S.Save(); Main.ReloadPage(); });
        clear.Margin = new Thickness(10, 0, 0, 0);
        clear.IsEnabled = !MiniDisc.Busy;
        actions.Children.Add(clear);
        sp.Children.Add(actions);
    }

    static void RenderProgress(StackPanel sp)
    {
        sp.Children.Clear();
        if (MiniDisc.Progress.Length == 0) return;
        var box = new StackPanel { Margin = new Thickness(0, 14, 0, 0) };
        box.Children.Add(T(MiniDisc.Progress, 13, MiniDisc.Busy ? Text : Dim, wrap: true));
        if (MiniDisc.Busy)
        {
            box.Children.Add(new ProgressBar { Minimum = 0, Maximum = 1, Value = MiniDisc.Fraction, Height = 6, Margin = new Thickness(0, 8, 0, 8), Foreground = Accent, Background = CardHover, BorderThickness = new Thickness(0) });
            var stop = Pill("Arrêter après ce titre", MiniDisc.CancelAfterTrack);
            stop.HorizontalAlignment = HorizontalAlignment.Left;
            box.Children.Add(stop);
            box.Children.Add(T("Ne débranche pas le lecteur pendant l'envoi.", 12, Dim));
        }
        sp.Children.Add(box);
    }
}
