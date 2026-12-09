using System.Net.Http;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using static Sillon.Ui;

namespace Sillon;

/// <summary>À la carte from Sillon: the download queue, the Apple account (with the 2FA code) and the maintenance jobs.</summary>
public static class AlacartePage
{
    static MainWindow Main => (MainWindow)Application.Current.MainWindow;

    static readonly (string key, string label)[] Maintenance =
    {
        ("animated-backfill", "Pochettes animées manquantes"),
        ("lyrics-backfill", "Paroles manquantes"),
        ("tag-backfill", "Étiquettes des fichiers"),
        ("artist-backfill", "Artistes des titres"),
    };

    public static Task<UIElement> Build()
    {
        var body = new StackPanel { Margin = new Thickness(32, 24, 32, 32) };
        body.Children.Add(T("Apple Music", 30, Text, FontWeights.Bold));
        body.Children.Add(T("Téléchargements, compte Apple, maintenance", 14, Dim));
        var error = T("", 13, Error, wrap: true);
        body.Children.Add(error);
        // Defined further down, once every part of the page exists
        Func<HttpMethod, string, object?, string?, Task> act = null!;
        Func<Task> refresh = null!;
        Task Act(HttpMethod m, string path, object? b = null, string? done = null) => act(m, path, b, done);

        var queueHead = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 20, 0, 8) };
        queueHead.Children.Add(T("Téléchargements", 20, Text, FontWeights.Bold));
        var pause = Btn(T("Mettre en pause", 13, Accent, FontWeights.SemiBold), () => { }, null, 6);
        pause.Margin = new Thickness(16, 0, 0, 0);
        queueHead.Children.Add(pause);
        var retryAll = Btn(T("Relancer les échecs", 13, Accent, FontWeights.SemiBold), () => { }, null, 6);
        retryAll.Margin = new Thickness(16, 0, 0, 0);
        retryAll.Visibility = Visibility.Collapsed;
        queueHead.Children.Add(retryAll);
        List<AlacarteJob> failedJobs = new();
        retryAll.Click += async (_, _) =>
        {
            var list = failedJobs.ToList();
            if (list.Count == 0) return;
            retryAll.IsEnabled = false;
            int ok = 0; string? err = null;
            foreach (var j in list)
            {
                try { await Retry(j); ok++; } catch (Exception e) { err = e.Message; }
                await Task.Delay(1500);
            }
            retryAll.IsEnabled = true;
            Main.Toast($"{ok} relancé(s)" + (err != null ? $" — {list.Count - ok} refusé(s) : {err}" : ""));
            await refresh();
        };
        body.Children.Add(queueHead);
        var dailyLine = T("", 13, Dim);
        dailyLine.Margin = new Thickness(0, 0, 0, 4);
        dailyLine.Visibility = Visibility.Collapsed;
        var dailyBar = new ProgressBar { Height = 4, Maximum = 1, Width = 320, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 0, 0, 10),
            Foreground = Accent, Background = Hex("#33FFFFFF"), BorderThickness = new Thickness(0), Visibility = Visibility.Collapsed };
        var blockLine = T("", 13, Accent, wrap: true);
        blockLine.Margin = new Thickness(0, 0, 0, 6);
        blockLine.Visibility = Visibility.Collapsed;
        body.Children.Add(blockLine);
        body.Children.Add(dailyLine);
        body.Children.Add(dailyBar);
        var jobs = new StackPanel();
        body.Children.Add(jobs);

        body.Children.Add(Title("Compte Apple"));
        var account = new StackPanel();
        body.Children.Add(Box(account));

        body.Children.Add(Title("Maintenance"));
        var maint = new StackPanel();
        body.Children.Add(maint);

        var paused = false;
        pause.Click += async (_, _) => { await Act(HttpMethod.Post, paused ? "queue/resume" : "queue/pause"); };

        // Apple account form (kept between refreshes)
        var status = T("", 14, Accent, wrap: true);
        var code = Input("Code à 6 chiffres");
        var codeRow = new StackPanel { Orientation = Orientation.Horizontal, Visibility = Visibility.Collapsed, Margin = new Thickness(0, 8, 0, 0) };
        code.Width = 160;
        codeRow.Children.Add(code);
        var ok = Pill("Valider", async () => { await Act(HttpMethod.Post, "settings/apple-credentials/2fa", new { code = code.Text.Trim() }); code.Text = ""; }, true);
        ok.Margin = new Thickness(8, 0, 0, 0);
        codeRow.Children.Add(ok);
        var cancel = Btn(T("Annuler", 13, Dim), async () => await Act(HttpMethod.Post, "settings/apple-credentials/cancel-login", null, "Connexion annulée"));
        codeRow.Children.Add(cancel);
        var accountLine = T("…", 15, Text, FontWeights.SemiBold);
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 8, 0, 0) };
        var reconnect = Pill("Reconnecter", async () => await Act(HttpMethod.Post, "settings/apple-credentials/login", null, "Reconnexion lancée"), true);
        buttons.Children.Add(reconnect);
        var email = Input("Identifiant Apple (e-mail)");
        var pass = Password();
        var change = new StackPanel { Visibility = Visibility.Collapsed, Margin = new Thickness(0, 10, 0, 0), MaxWidth = 420, HorizontalAlignment = HorizontalAlignment.Left };
        change.Children.Add(Labeled("Identifiant Apple (e-mail)", email));
        change.Children.Add(Labeled("Mot de passe Apple", pass));
        change.Children.Add(Pill("Enregistrer et se connecter", async () =>
        {
            await Act(HttpMethod.Post, "settings/apple-credentials", new { email = email.Text.Trim(), password = pass.Password }, "Connexion lancée");
            pass.Password = "";
            change.Visibility = Visibility.Collapsed;
        }, true));
        var changeBtn = Pill("Changer de compte", () => change.Visibility = change.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible);
        changeBtn.Margin = new Thickness(10, 0, 0, 0);
        buttons.Children.Add(changeBtn);
        account.Children.Add(accountLine);
        account.Children.Add(status);
        account.Children.Add(codeRow);
        account.Children.Add(buttons);
        account.Children.Add(change);
        var quality = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 14, 0, 0) };
        account.Children.Add(T("Qualité des téléchargements", 13, Dim));
        account.Children.Add(quality);
        var lyrics = new CheckBox { Content = "Télécharger les paroles", Margin = new Thickness(0, 10, 0, 0), Foreground = Ui.Text };
        lyrics.Click += async (_, _) => await Act(HttpMethod.Put, "settings", new { downloadLyrics = lyrics.IsChecked == true });
        account.Children.Add(lyrics);
        var auto = new CheckBox { Content = "Nouveautés des artistes suivis automatiquement", Margin = new Thickness(0, 6, 0, 0), Foreground = Ui.Text };
        auto.Click += async (_, _) => await Act(HttpMethod.Put, "settings", new { autoDownloadsEnabled = auto.IsChecked == true });
        account.Children.Add(auto);

        var maintRows = new Dictionary<string, (TextBlock line, Button btn, ProgressBar bar)>();
        foreach (var (key, label) in Maintenance)
        {
            var line = T("…", 12, Dim, wrap: true);
            var bar = new ProgressBar { Height = 4, Maximum = 1, Margin = new Thickness(0, 6, 0, 0), Visibility = Visibility.Collapsed, Foreground = Accent, Background = Hex("#33FFFFFF"), BorderThickness = new Thickness(0) };
            var running = false;
            var btn = Pill("Lancer", () => { });
            btn.Click += async (_, _) => await Act(HttpMethod.Post, running ? $"settings/{key}/stop" : $"settings/{key}", null, running ? null : label + " : lancé");
            btn.Tag = (Action<bool>)(r => running = r);
            var info = new StackPanel(); info.Children.Add(T(label, 14, Text, FontWeights.SemiBold)); info.Children.Add(line); info.Children.Add(bar);
            maint.Children.Add(Box(Columns((info, Star), (btn, Auto))));
            maintRows[key] = (line, btn, bar);
        }

        act = async (m, path, bodyObj, done) =>
        {
            try { await App.Api.Alacarte(m, path, bodyObj); if (done != null) Main.Toast(done); await refresh(); }
            catch (Exception e) { Main.Toast(e.Message); }
        };

        string currentQuality = "";
        refresh = async () =>
        {
            try
            {
                var q = JsonSerializer.Deserialize<AlacarteQueue>(await App.Api.Alacarte(HttpMethod.Get, "queue"), Json.Options) ?? new();
                paused = q.Paused;
                if (q.BlockPause is { Until: > 0 } bp)
                {
                    var left = DateTimeOffset.FromUnixTimeMilliseconds(bp.Until) - DateTimeOffset.UtcNow;
                    blockLine.Text = $"Pause automatique : {bp.Failed} albums de suite ont échoué entièrement, Apple bloque sûrement. " +
                        (left > TimeSpan.Zero ? $"Nouvel essai dans {(int)left.TotalHours} h {left.Minutes:00}" : "Nouvel essai dans un instant") +
                        " (« Reprendre » pour essayer avant).";
                    blockLine.Visibility = Visibility.Visible;
                }
                else blockLine.Visibility = Visibility.Collapsed;
                if (q.Daily is { Limit: > 0 } d)
                {
                    var line = $"Limite anti-blocage Apple : {d.Used} / {d.Limit} titres sur les dernières 24 h";
                    if (d.NextFreeAt is long at && d.Used > 0)
                    {
                        var left = DateTimeOffset.FromUnixTimeMilliseconds(at) - DateTimeOffset.UtcNow;
                        if (left > TimeSpan.Zero) line += $" · les plus anciens ne comptent plus dans {(left.TotalHours >= 1 ? $"{(int)left.TotalHours} h {left.Minutes:00}" : $"{Math.Max(1, (int)left.TotalMinutes)} min")}";
                    }
                    dailyLine.Text = line;
                    dailyLine.Foreground = d.Used >= d.Limit * 0.9 ? Accent : Dim;
                    dailyBar.Maximum = d.Limit;
                    dailyBar.Value = Math.Min(d.Used, d.Limit);
                    dailyLine.Visibility = dailyBar.Visibility = Visibility.Visible;
                }
                else dailyLine.Visibility = dailyBar.Visibility = Visibility.Collapsed;
                ((TextBlock)pause.Content).Text = paused ? "Reprendre" : "Mettre en pause";
                jobs.Children.Clear();
                var shown = q.Jobs.Where(j => j.Status is "running" or "queued" or "failed").ToList();
                failedJobs = q.Jobs.Where(j => j.Status == "failed").ToList();
                retryAll.Visibility = failedJobs.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                ((TextBlock)retryAll.Content).Text = $"Relancer les échecs ({failedJobs.Count})";
                if (shown.Count == 0) jobs.Children.Add(T(paused ? "File en pause" : "Rien en cours", 14, Dim));
                foreach (var j in shown.Concat(q.Jobs.Where(j => j.Status == "done").Take(8))) jobs.Children.Add(JobRow(j, Act));

                var s = JsonNode.Parse(await App.Api.Alacarte(HttpMethod.Get, "settings"))!;
                var hasCreds = s["hasAppleCreds"]?.GetValue<bool>() == true;
                accountLine.Text = hasCreds ? "Compte : " + (s["appleEmailMasked"]?.ToString() ?? "enregistré") : "Aucun compte Apple enregistré";
                reconnect.Visibility = hasCreds ? Visibility.Visible : Visibility.Collapsed;
                lyrics.IsChecked = s["downloadLyrics"]?.GetValue<bool>() == true;
                auto.IsChecked = s["autoDownloadsEnabled"]?.GetValue<bool>() == true;
                var qv = s["quality"]?.ToString() ?? "";
                if (qv != currentQuality)
                {
                    currentQuality = qv;
                    quality.Children.Clear();
                    foreach (var (v, l) in new[] { ("flac", "FLAC"), ("alac", "ALAC"), ("aac", "AAC") })
                    {
                        var b = Btn(T(l, 13, v == qv ? System.Windows.Media.Brushes.White : Ui.Text, FontWeights.SemiBold), async () => await Act(HttpMethod.Put, "settings", new { quality = v }), null, 0, v == qv ? Accent : Card, 14);
                        b.Padding = new Thickness(14, 6, 14, 6);
                        b.Margin = new Thickness(0, 6, 8, 0);
                        quality.Children.Add(b);
                    }
                }

                var login = JsonNode.Parse(await App.Api.Alacarte(HttpMethod.Get, "settings/apple-credentials/login-status"))!;
                var phase = login["status"]?["phase"]?.ToString();
                var inProgress = login["inProgress"]?.GetValue<bool>() == true;
                status.Text = !inProgress ? "" : phase switch
                {
                    "preparing" or "checking-network" => "Préparation de la connexion…",
                    "signing-in" => "Connexion à Apple…",
                    "2fa-required" => "Apple a envoyé un code sur tes appareils : saisis-le",
                    "verifying-2fa" => "Vérification du code…",
                    "ready" => "Connecté",
                    "failed" => "Échec : " + login["status"]?["error"],
                    _ => phase ?? "",
                };
                status.Foreground = phase == "failed" ? Error : Accent;
                codeRow.Visibility = phase == "2fa-required" ? Visibility.Visible : Visibility.Collapsed;

                foreach (var (key, label) in Maintenance)
                {
                    var b = JsonNode.Parse(await App.Api.Alacarte(HttpMethod.Get, "settings/" + key))!;
                    var running = b["running"]?.GetValue<bool>() == true;
                    int? I(string k) { try { return b[k]?.GetValue<int>(); } catch { return null; } }
                    var (line, btn, bar) = maintRows[key];
                    ((Action<bool>)btn.Tag)(running);
                    ((TextBlock)((StackPanel)btn.Content).Children[^1]).Text = running ? "Arrêter" : "Lancer";
                    var total = I("total") ?? 0; var scanned = I("scanned") ?? 0;
                    line.Text = b["error"] != null && b["error"]!.ToString() != "" ? "Erreur : " + b["error"]
                        : running ? (total > 0 ? $"{scanned} / {total}" : "En cours") + (b["current"] is JsonValue cv ? " · " + cv : "")
                        : b["finishedAt"] != null ? $"Dernier passage : {scanned} vérifiés · {I("added") ?? I("updated") ?? 0} ajoutés"
                        : "Jamais lancé";
                    bar.Visibility = running && total > 0 ? Visibility.Visible : Visibility.Collapsed;
                    bar.Value = total > 0 ? (double)scanned / total : 0;
                }
                error.Text = "";
            }
            catch (Exception e) { error.Text = e.Message; }
        };

        var timer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
        timer.Tick += async (_, _) => await refresh();
        var scroll = Scroll(body);
        scroll.Loaded += async (_, _) => { timer.Start(); await refresh(); };
        scroll.Unloaded += (_, _) => timer.Stop();
        return Task.FromResult<UIElement>(scroll);
    }

    static TextBlock Title(string text) { var t = T(text, 20, Text, FontWeights.Bold); t.Margin = new Thickness(0, 24, 0, 8); return t; }

    static Border Box(UIElement child) => new() { Background = Card, CornerRadius = new CornerRadius(14), Padding = new Thickness(16), Margin = new Thickness(0, 0, 0, 8), Child = child };

    /// <summary>
    /// A failed download asked again, in the same quality: a Dolby Atmos copy stays a Dolby Atmos copy (asked as
    /// lossless, à la carte would answer "already in library"). The failed line is then removed.
    /// </summary>
    static async Task Retry(AlacarteJob j)
    {
        if (j.Kind == "playlist" && !string.IsNullOrEmpty(j.PlaylistId)) await App.Api.Download("playlist", j.PlaylistId);
        else if (string.IsNullOrEmpty(j.AlbumId)) return;
        else if (j.Quality == "atmos") await App.Api.Alacarte(HttpMethod.Post, "download", new { albumId = j.AlbumId, quality = "atmos" });
        else await App.Api.Download("album", j.AlbumId);
        try { await App.Api.Alacarte(HttpMethod.Delete, "download/" + j.Id); } catch { }
    }

    static UIElement JobRow(AlacarteJob j, Func<HttpMethod, string, object?, string?, Task> act)
    {
        var info = new StackPanel { Margin = new Thickness(12, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
        info.Children.Add(T(j.AlbumTitle, 14, Text, FontWeights.Medium));
        info.Children.Add(T(j.Status switch
        {
            "queued" => j.Message?.StartsWith("Limite de") == true ? $"{j.Artist} · {j.Message}" : $"{j.Artist} · en attente",
            "running" => string.Join(" · ", new[] { j.Artist, j.CurrentTrack }.Where(x => !string.IsNullOrEmpty(x))),
            "failed" => "Échec : " + (j.Error ?? j.Message ?? "inconnu"),
            _ => j.Artist + " · terminé",
        }, 12, j.Status == "failed" ? Error : Dim));
        if (j.Status == "running")
            info.Children.Add(new ProgressBar { Height = 4, Maximum = 100, Value = j.Progress, Margin = new Thickness(0, 6, 0, 0), Foreground = Accent, Background = Hex("#33FFFFFF"), BorderThickness = new Thickness(0) });
        var actions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        if (j.Status == "failed")
            actions.Children.Add(IconBtn(GRefresh, async () =>
            {
                try { await Retry(j); Main.Toast("Relancé"); await act(HttpMethod.Get, "queue", null, null); }
                catch (Exception e) { Main.Toast(e.Message); }
            }, "Réessayer"));
        if (j.Status is "running" or "queued" or "failed")
            actions.Children.Add(IconBtn(GClose, () => _ = act(HttpMethod.Delete, "download/" + j.Id, null, "Annulé"), "Annuler"));
        return new Border
        {
            Padding = new Thickness(0, 6, 0, 6),
            Child = Columns((Img(j.ArtworkUrl, 48, 6), Auto), (info, Star), (actions, Auto)),
        };
    }
}
