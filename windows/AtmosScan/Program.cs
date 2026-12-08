using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace AtmosScan;

// A small tool, to delete once used: it looks up each album of the Sillon library on Apple Music, lists the ones
// that exist in Dolby Atmos, and asks à la carte to download the ones ticked (one at a time, in « Mes Dolby Atmos »).
// Looking up only uses Apple Music's catalogue (no download, no decryption).

static class Program
{
    [STAThread]
    static void Main()
    {
        ApplicationConfiguration.Initialize();
        Application.Run(new MainForm());
    }
}

/// <summary>What is known of one library album (kept between runs).</summary>
class Result
{
    public string Status { get; set; } = "";      // atmos | none | notfound | owned | error
    public string? AppleId { get; set; }
    public string? AppleName { get; set; }
    public string? AppleArtist { get; set; }
    public string? Year { get; set; }
    public bool Requested { get; set; }
    public string? Error { get; set; }
}

class LibAlbum
{
    public string Id = "", Name = "", Artist = "";
}

class MainForm : Form
{
    static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Sillon");
    static readonly string CacheFile = Path.Combine(Dir, "atmos-scan.json");
    static readonly JsonSerializerOptions JsonOpts = new() { PropertyNameCaseInsensitive = true, WriteIndented = false };

    readonly HttpClient http = new() { Timeout = TimeSpan.FromSeconds(60) };
    string server = "", key = "";
    Dictionary<string, Result> cache = new();
    List<LibAlbum> albums = new();
    CancellationTokenSource? cts;

    readonly DataGridView grid = new();
    readonly Label status = new() { AutoSize = false, Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft };
    readonly Button scanBtn = new() { Text = "Scanner", AutoSize = true };
    readonly Button stopBtn = new() { Text = "Arrêter", AutoSize = true, Enabled = false };
    readonly Button dlBtn = new() { Text = "Télécharger en Atmos", AutoSize = true };
    readonly CheckBox onlyAtmos = new() { Text = "Seulement les albums en Atmos", AutoSize = true, Checked = true };
    readonly ProgressBar progress = new() { Width = 220 };

    public MainForm()
    {
        Text = "Sillon — Scan Dolby Atmos";
        Width = 1150; Height = 720;
        StartPosition = FormStartPosition.CenterScreen;
        try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

        var bar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 44, Padding = new Padding(6), WrapContents = false };
        bar.Controls.AddRange(new Control[] { scanBtn, stopBtn, dlBtn, onlyAtmos, progress });
        var bottom = new Panel { Dock = DockStyle.Bottom, Height = 30, Padding = new Padding(8, 0, 8, 0) };
        bottom.Controls.Add(status);

        grid.Dock = DockStyle.Fill;
        grid.AllowUserToAddRows = false;
        grid.AllowUserToDeleteRows = false;
        grid.RowHeadersVisible = false;
        grid.SelectionMode = DataGridViewSelectionMode.FullRowSelect;
        grid.AutoSizeColumnsMode = DataGridViewAutoSizeColumnsMode.Fill;
        grid.Columns.Add(new DataGridViewCheckBoxColumn { Name = "pick", HeaderText = "Choisir", FillWeight = 12 });
        grid.Columns.Add(new DataGridViewTextBoxColumn { Name = "artist", HeaderText = "Artiste", ReadOnly = true, FillWeight = 40 });
        grid.Columns.Add(new DataGridViewTextBoxColumn { Name = "album", HeaderText = "Album (ta bibliothèque)", ReadOnly = true, FillWeight = 55 });
        grid.Columns.Add(new DataGridViewTextBoxColumn { Name = "apple", HeaderText = "Album sur Apple Music", ReadOnly = true, FillWeight = 55 });
        grid.Columns.Add(new DataGridViewTextBoxColumn { Name = "year", HeaderText = "Année", ReadOnly = true, FillWeight = 12 });
        grid.Columns.Add(new DataGridViewTextBoxColumn { Name = "state", HeaderText = "État", ReadOnly = true, FillWeight = 30 });
        grid.CurrentCellDirtyStateChanged += (_, _) => { if (grid.IsCurrentCellDirty) grid.CommitEdit(DataGridViewDataErrorContexts.Commit); };
        grid.CellValueChanged += (_, _) => UpdateDownloadButton();

        Controls.Add(grid);
        Controls.Add(bottom);
        Controls.Add(bar);

        scanBtn.Click += async (_, _) => await Scan();
        stopBtn.Click += (_, _) => cts?.Cancel();
        dlBtn.Click += async (_, _) => await Download();
        onlyAtmos.CheckedChanged += (_, _) => Fill();
        Shown += async (_, _) => await Start();
        FormClosing += (_, _) => { cts?.Cancel(); SaveCache(); };
    }

    // ---- sign-in: the Sillon Windows app's account if it is on this PC, else asked ----

    async Task Start()
    {
        LoadCache();
        try
        {
            var path = Path.Combine(Dir, "settings.json");
            if (File.Exists(path))
            {
                var s = JsonNode.Parse(File.ReadAllText(path));
                server = s?["serverUrl"]?.GetValue<string>()?.TrimEnd('/') ?? "";
                key = s?["apiKey"]?.GetValue<string>() ?? "";
            }
        }
        catch { }
        while (true)
        {
            if (server != "" && key != "")
            {
                try
                {
                    var me = JsonNode.Parse(await Get("/api/me"));
                    if (me?["admin"]?.GetValue<bool>() == false)
                        Say("Attention : le téléchargement demande le compte administrateur de Sillon.");
                    else Say($"Connecté à {server}. Clique sur « Scanner ».");
                    break;
                }
                catch (Exception e) { Say("Connexion : " + e.Message); }
            }
            if (!AskLogin()) { Close(); return; }
        }
        await LoadLibrary();
    }

    bool AskLogin()
    {
        using var f = new Form { Text = "Connexion à Sillon", Width = 460, Height = 260, FormBorderStyle = FormBorderStyle.FixedDialog, StartPosition = FormStartPosition.CenterParent, MaximizeBox = false, MinimizeBox = false };
        var t = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, Padding = new Padding(12) };
        t.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 120));
        t.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        var srv = new TextBox { Text = server, Dock = DockStyle.Fill, PlaceholderText = "http://192.168.1.20:4747" };
        var usr = new TextBox { Dock = DockStyle.Fill };
        var pwd = new TextBox { Dock = DockStyle.Fill, UseSystemPasswordChar = true };
        var ok = new Button { Text = "Se connecter", DialogResult = DialogResult.OK, AutoSize = true };
        t.Controls.Add(new Label { Text = "Serveur", AutoSize = true }, 0, 0); t.Controls.Add(srv, 1, 0);
        t.Controls.Add(new Label { Text = "Utilisateur", AutoSize = true }, 0, 1); t.Controls.Add(usr, 1, 1);
        t.Controls.Add(new Label { Text = "Mot de passe", AutoSize = true }, 0, 2); t.Controls.Add(pwd, 1, 2);
        t.Controls.Add(ok, 1, 3);
        f.Controls.Add(t);
        f.AcceptButton = ok;
        if (f.ShowDialog(this) != DialogResult.OK) return false;
        var url = srv.Text.Trim().TrimEnd('/');
        if (!url.StartsWith("http")) url = "http://" + url;
        try
        {
            var req = new HttpRequestMessage(HttpMethod.Get, url + "/api/me");
            req.Headers.Authorization = new AuthenticationHeaderValue("Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes($"{usr.Text}:{pwd.Text}")));
            var res = http.Send(req);
            if (res.StatusCode == HttpStatusCode.Unauthorized) { MessageBox.Show(this, "Utilisateur ou mot de passe incorrect"); return true; }
            res.EnsureSuccessStatusCode();
            var me = JsonNode.Parse(res.Content.ReadAsStringAsync().Result);
            server = url;
            key = me?["apiKey"]?.GetValue<string>() ?? "";
        }
        catch (Exception e) { MessageBox.Show(this, "Connexion impossible : " + e.Message); }
        return true;
    }

    // ---- server ----

    async Task<string> Get(string path, CancellationToken ct = default)
    {
        var req = new HttpRequestMessage(HttpMethod.Get, server + path);
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
        using var res = await http.SendAsync(req, ct);
        var text = await res.Content.ReadAsStringAsync(ct);
        if (!res.IsSuccessStatusCode) throw new HttpRequestException(ErrorOf(text) ?? $"le serveur répond {(int)res.StatusCode}", null, res.StatusCode);
        return text;
    }

    async Task<string> Post(string path, object body)
    {
        var req = new HttpRequestMessage(HttpMethod.Post, server + path)
        {
            Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json"),
        };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
        using var res = await http.SendAsync(req);
        var text = await res.Content.ReadAsStringAsync();
        if (!res.IsSuccessStatusCode) throw new HttpRequestException(ErrorOf(text) ?? $"le serveur répond {(int)res.StatusCode}", null, res.StatusCode);
        return text;
    }

    static string? ErrorOf(string text)
    {
        try { return JsonNode.Parse(text)?["error"]?.GetValue<string>(); } catch { return null; }
    }

    async Task LoadLibrary()
    {
        Say("Lecture de ta bibliothèque…");
        albums = new();
        try
        {
            for (var offset = 0; ; offset += 500)
            {
                var root = JsonNode.Parse(await Get($"/rest/getAlbumList2?f=json&type=alphabeticalByArtist&size=500&offset={offset}&c=atmos-scan&v=1.16.1"));
                var list = root?["subsonic-response"]?["albumList2"]?["album"]?.AsArray();
                if (list == null || list.Count == 0) break;
                foreach (var a in list)
                    albums.Add(new LibAlbum
                    {
                        Id = a?["id"]?.GetValue<string>() ?? "",
                        Name = a?["name"]?.GetValue<string>() ?? "",
                        Artist = a?["artist"]?.GetValue<string>() ?? "",
                    });
                if (list.Count < 500) break;
            }
            // Albums that already have their Atmos version (« Mes Dolby Atmos »)
            try
            {
                var at = JsonNode.Parse(await Get("/api/atmos/albums"))?["albums"]?.AsArray();
                foreach (var a in at ?? new JsonArray())
                {
                    var lib = a?["libraryId"]?.GetValue<string>();
                    if (lib != null) cache[lib] = new Result { Status = "owned" };
                }
            }
            catch { }
        }
        catch (Exception e) { Say("Bibliothèque : " + e.Message); return; }
        Fill();
        var done = albums.Count(a => cache.TryGetValue(a.Id, out var r) && r.Status != "error");
        Say($"{albums.Count} albums dans ta bibliothèque, {done} déjà vérifiés. « Scanner » vérifie les autres.");
    }

    // ---- scan ----

    async Task Scan()
    {
        var todo = albums.Where(a => !cache.TryGetValue(a.Id, out var r) || r.Status == "error").ToList();
        if (todo.Count == 0) { Say("Tout est déjà vérifié."); return; }
        cts = new CancellationTokenSource();
        var ct = cts.Token;
        scanBtn.Enabled = false; stopBtn.Enabled = true;
        progress.Maximum = todo.Count; progress.Value = 0;
        var found = 0;
        try
        {
            for (var i = 0; i < todo.Count && !ct.IsCancellationRequested; i++)
            {
                var a = todo[i];
                var left = TimeSpan.FromSeconds((todo.Count - i) * 1.8);
                Say($"{i + 1}/{todo.Count} : {a.Artist} — {a.Name}   (reste environ {(int)left.TotalMinutes} min)");
                var r = await Lookup(a, ct);
                if (ct.IsCancellationRequested) break;
                cache[a.Id] = r;
                if (r.Status == "atmos") { found++; AddRow(a, r); }
                progress.Value = i + 1;
                SaveCache(); // after each album: closing the window loses nothing
                try { await Task.Delay(1500, ct); } catch { break; }
            }
        }
        finally
        {
            SaveCache();
            scanBtn.Enabled = true; stopBtn.Enabled = false;
            Fill();
            var total = cache.Values.Count(r => r.Status == "atmos");
            Say((ct.IsCancellationRequested ? "Arrêté (reprend où il en était au prochain scan). " : "Scan terminé. ") +
                $"{found} nouveaux albums en Atmos, {total} au total. Coche ceux que tu veux puis « Télécharger en Atmos ».");
        }
    }

    async Task<Result> Lookup(LibAlbum a, CancellationToken ct)
    {
        var q = $"{a.Artist} {StripEdition(a.Name)}".Trim();
        for (var attempt = 0; attempt < 2; attempt++)
        {
            try
            {
                var root = JsonNode.Parse(await Get("/api/catalog/search?limit=15&q=" + Uri.EscapeDataString(q), ct));
                var list = root?["albums"]?.AsArray() ?? new JsonArray();
                var wantName = Norm(StripEdition(a.Name));
                var wantArtist = Norm(a.Artist);
                var matches = new List<JsonNode>();
                foreach (var x in list)
                {
                    if (x == null) continue;
                    var name = Norm(StripEdition(x["name"]?.GetValue<string>() ?? ""));
                    var artist = Norm(x["artistName"]?.GetValue<string>() ?? "");
                    var sameArtist = artist == wantArtist || artist.Contains(wantArtist) || wantArtist.Contains(artist);
                    if (sameArtist && name.Length > 0 && name == wantName) matches.Add(x);
                }
                if (matches.Count == 0) return new Result { Status = "notfound" };
                // Several editions (standard, deluxe...): the one in Atmos if there is one
                var best = matches.FirstOrDefault(m => m["hasAtmos"]?.GetValue<bool>() == true) ?? matches[0];
                return new Result
                {
                    Status = best["hasAtmos"]?.GetValue<bool>() == true ? "atmos" : "none",
                    AppleId = best["id"]?.GetValue<string>(),
                    AppleName = best["name"]?.GetValue<string>(),
                    AppleArtist = best["artistName"]?.GetValue<string>(),
                    Year = best["year"]?.GetValue<string>(),
                };
            }
            catch (OperationCanceledException) { return new Result { Status = "error", Error = "arrêté" }; }
            catch (HttpRequestException e) when (attempt == 0 && (e.StatusCode == HttpStatusCode.TooManyRequests || (int?)e.StatusCode >= 500))
            {
                Say("Apple Music demande de ralentir : pause de 30 s…");
                try { await Task.Delay(30000, ct); } catch { return new Result { Status = "error", Error = "arrêté" }; }
            }
            catch (Exception e) { return new Result { Status = "error", Error = e.Message }; }
        }
        return new Result { Status = "error", Error = "Apple Music ne répond pas" };
    }

    /// <summary>"Album (Deluxe Version)" / "Album [Remastered]" / "Album - Single" → "Album".</summary>
    static string StripEdition(string s)
    {
        s = s.Trim();
        while (true)
        {
            var t = s;
            foreach (var suf in new[] { " - Single", " - EP" })
                if (t.EndsWith(suf, StringComparison.OrdinalIgnoreCase)) t = t[..^suf.Length].Trim();
            if (t.EndsWith(')') || t.EndsWith(']'))
            {
                var open = t.LastIndexOfAny(new[] { '(', '[' });
                if (open > 0) t = t[..open].Trim();
            }
            if (t == s) return s;
            s = t;
        }
    }

    static string Norm(string s)
    {
        // "Simon & Garfunkel" = "Simon and Garfunkel"; "The Beatles" = "Beatles"
        var words = s.ToLowerInvariant().Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries)
            .Where(w => w is not ("&" or "and" or "et" or "the"));
        var d = string.Join(" ", words).Normalize(NormalizationForm.FormD);
        var b = new StringBuilder();
        foreach (var c in d)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) == UnicodeCategory.NonSpacingMark) continue;
            if (char.IsLetterOrDigit(c)) b.Append(char.ToLowerInvariant(c));
        }
        return b.ToString();
    }

    // ---- list ----

    void Fill()
    {
        grid.Rows.Clear();
        foreach (var a in albums)
        {
            if (!cache.TryGetValue(a.Id, out var r)) { if (!onlyAtmos.Checked) AddRow(a, new Result { Status = "" }); continue; }
            if (onlyAtmos.Checked && r.Status != "atmos") continue;
            AddRow(a, r);
        }
        UpdateDownloadButton();
    }

    void AddRow(LibAlbum a, Result r)
    {
        var state = r.Status switch
        {
            "atmos" => r.Requested ? "Demandé" : "Dispo en Atmos",
            "none" => "Pas en Atmos",
            "notfound" => "Pas trouvé sur Apple Music",
            "owned" => "Déjà en Atmos",
            "error" => "Erreur : " + r.Error,
            _ => "Pas encore vérifié",
        };
        var i = grid.Rows.Add(false, a.Artist, a.Name, r.AppleName ?? "", r.Year ?? "", state);
        var row = grid.Rows[i];
        row.Tag = a.Id;
        if (r.Status != "atmos" || r.Requested) row.Cells["pick"].ReadOnly = true;
        if (r.Status == "atmos" && !r.Requested) row.DefaultCellStyle.ForeColor = Color.FromArgb(40, 80, 190);
    }

    void UpdateDownloadButton()
    {
        var n = grid.Rows.Cast<DataGridViewRow>().Count(r => r.Cells["pick"].Value is true);
        dlBtn.Text = n > 0 ? $"Télécharger en Atmos ({n})" : "Télécharger en Atmos";
        dlBtn.Enabled = n > 0;
    }

    // ---- download ----

    async Task Download()
    {
        var rows = grid.Rows.Cast<DataGridViewRow>().Where(r => r.Cells["pick"].Value is true).ToList();
        if (rows.Count == 0) return;
        if (MessageBox.Show(this, $"Demander la version Dolby Atmos de {rows.Count} album(s) à à la carte ?\n\nIls se téléchargent un par un dans « Mes Dolby Atmos ».",
                "Télécharger en Atmos", MessageBoxButtons.OKCancel, MessageBoxIcon.Question) != DialogResult.OK) return;
        dlBtn.Enabled = false; scanBtn.Enabled = false;
        int ok = 0, failed = 0;
        string? lastError = null;
        foreach (var row in rows)
        {
            var id = row.Tag as string;
            if (id == null || !cache.TryGetValue(id, out var r) || r.AppleId == null) continue;
            Say($"Demande : {row.Cells["artist"].Value} — {row.Cells["album"].Value}");
            try
            {
                await Post("/api/alacarte/download", new { albumId = r.AppleId, quality = "atmos" });
                r.Requested = true;
                row.Cells["pick"].Value = false;
                row.Cells["pick"].ReadOnly = true;
                row.Cells["state"].Value = "Demandé";
                row.DefaultCellStyle.ForeColor = SystemColors.ControlText;
                ok++;
            }
            catch (Exception e)
            {
                failed++;
                lastError = e.Message;
                row.Cells["state"].Value = "Refusé : " + e.Message;
            }
            SaveCache();
            await Task.Delay(2500);
        }
        scanBtn.Enabled = true;
        UpdateDownloadButton();
        Say($"{ok} album(s) demandés" + (failed > 0 ? $", {failed} refusés ({lastError})" : "") +
            ". Suis la file dans Sillon (Téléchargements et compte).");
    }

    // ---- cache ----

    void LoadCache()
    {
        try { cache = JsonSerializer.Deserialize<Dictionary<string, Result>>(File.ReadAllText(CacheFile), JsonOpts) ?? new(); }
        catch { cache = new(); }
    }

    void SaveCache()
    {
        try
        {
            Directory.CreateDirectory(Dir);
            // "Already in Atmos" comes from the server each time, not kept
            var keep = cache.Where(kv => kv.Value.Status != "owned").ToDictionary(kv => kv.Key, kv => kv.Value);
            var tmp = CacheFile + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(keep, JsonOpts));
            File.Move(tmp, CacheFile, true);
        }
        catch { }
    }

    void Say(string s) => status.Text = s;
}
