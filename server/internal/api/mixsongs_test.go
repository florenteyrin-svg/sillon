package api

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
	"github.com/florenteyrin-svg/sillon/server/internal/mix"
	"github.com/florenteyrin-svg/sillon/server/internal/subsonic"
)

func TestMixSongs(t *testing.T) {
	d, err := db.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()
	if _, err := d.EnsureAdmin("moi", "motdepasse"); err != nil {
		t.Fatal(err)
	}
	u, err := d.UserByName("moi")
	if err != nil || u == nil {
		t.Fatal(err)
	}
	var ids []string
	for i, n := range []string{"a", "b"} {
		s := &db.Track{ID: "tr-" + n, Path: n + ".flac", Title: n, Artist: "X", Album: "Y", Suffix: "flac", Codec: "flac", Size: int64(100 + i), Mtime: 5, Duration: 200}
		if err := d.UpsertTracks([]*db.Track{s}); err != nil {
			t.Fatal(err)
		}
		ids = append(ids, s.ID)
	}
	p, _ := d.CreatePlaylist(u.ID, "Tout", "")
	d.SetPlaylistTracks(p.ID, []string{ids[0], ids[1], ids[0]})
	a := &API{DB: d, Subsonic: &subsonic.Server{DB: d}, Songs: &mix.Songs{Dir: t.TempDir()}}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/mix/playlists", a.auth(a.mixPlaylists))
	mux.HandleFunc("GET /api/mix/songs", a.auth(a.mixSongs))
	mux.HandleFunc("GET /api/mix/song/{id}/{part}", a.auth(a.mixSongGet))
	mux.HandleFunc("PUT /api/mix/song/{id}/{part}", a.auth(a.mixSongPut))
	ask := func(method, url, body string) (int, string) {
		r := httptest.NewRequest(method, url, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+u.APIKey)
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		return w.Code, w.Body.String()
	}
	if _, s := ask("GET", "/api/mix/songs?playlist="+p.ID, ""); strings.Count(s, `"title"`) != 2 || !strings.Contains(s, `"known":0`) {
		t.Error("songs to do:", s)
	}
	one := "/api/mix/song/" + ids[0]
	good := `{"v":1,"intro":true,"start":{"first":0,"last":70},"end":{"first":120,"last":200}}`
	for _, c := range []struct {
		method, url, body string
		code              int
	}{
		{"GET", one + "/info", "", 404},
		{"PUT", one + "/info", `{"v":1}`, 400},
		{"PUT", one + "/info", good, 400}, // its intro is missing
		{"PUT", one + "/intro", "MZ not a flac", 400},
		{"PUT", one + "/intro", "fLaC....", 200},
		{"PUT", one + "/info", good, 200},
		{"GET", one + "/info", "", 200},
		{"GET", one + "/intro", "", 200},
		{"PUT", "/api/mix/song/nope/info", good, 404},
	} {
		if code, s := ask(c.method, c.url, c.body); code != c.code {
			t.Errorf("%s %s: %d %s, expected %d", c.method, c.url, code, s, c.code)
		}
	}
	if _, s := ask("GET", "/api/mix/songs?playlist="+p.ID, ""); strings.Count(s, `"title"`) != 1 || !strings.Contains(s, `"known":1`) {
		t.Error("songs left:", s)
	}
	if _, s := ask("GET", "/api/mix/playlists", ""); !strings.Contains(s, `"Tout"`) || !strings.Contains(s, `"songs":3`) {
		t.Error("playlists:", s)
	}
	// An account with hearts and no playlist: "Favoris" is listed, as in the apps
	d.DeletePlaylist(p.ID)
	for i, id := range ids {
		d.Exec(`INSERT INTO stars (user_id, item_id, created_at) VALUES (?, ?, ?)`, u.ID, id, i)
	}
	if _, s := ask("GET", "/api/mix/playlists", ""); !strings.Contains(s, `"id":"pl-favoris","known":1,"name":"Favoris","smart":false,"songs":2`) {
		t.Error("favourites:", s)
	}
	if _, s := ask("GET", "/api/mix/songs?playlist=pl-favoris", ""); strings.Count(s, `"title"`) != 1 {
		t.Error("favourites left:", s)
	}
	if code, _ := ask("GET", "/api/mix/songs?playlist=nope", ""); code != 404 {
		t.Error("unknown playlist:", code)
	}
	d.Exec(`UPDATE users SET admin = 0`)
	if code, _ := ask("PUT", one+"/info", good); code != 403 {
		t.Error("only the admin may write:", code)
	}
}
