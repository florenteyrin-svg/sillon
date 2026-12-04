package api

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/florenteyrin-svg/sillon/server/internal/alacarte"
	"github.com/florenteyrin-svg/sillon/server/internal/db"
	"github.com/florenteyrin-svg/sillon/server/internal/events"
	"github.com/florenteyrin-svg/sillon/server/internal/subsonic"
)

// A heart on an Apple Music song: the album (2 songs out of 3) is downloaded, then the song is put in Favoris
// and the album's songs are counted.
func TestCatalogFavoriteDownloadsAlbumThenStars(t *testing.T) {
	favWatcher.Do(func() {}) // the test drives checkFavs itself: no background watcher writing in its folder
	var jobDone atomic.Bool
	var downloads atomic.Int32
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/auth/login":
			http.SetCookie(w, &http.Cookie{Name: "sid", Value: "x"})
			w.Write([]byte(`{"ok":true}`))
		case strings.HasPrefix(r.URL.Path, "/api/album/"):
			w.Write([]byte(`{"album":{"id":"900","name":"Polaire","trackCount":3,"tracks":[
				{"id":"1","name":"Lumière","trackNumber":1,"released":true},{"id":"2","name":"Nord","trackNumber":2,"released":true},{"id":"3","name":"Bientôt","trackNumber":4,"released":false}]}}`))
		case r.URL.Path == "/api/download":
			downloads.Add(1)
			w.WriteHeader(202)
			w.Write([]byte(`{"job":{"id":"j1"}}`))
		case r.URL.Path == "/api/queue":
			st := "running"
			if jobDone.Load() {
				st = "done"
			}
			w.Write([]byte(`{"jobs":[{"id":"j1","kind":"album","albumId":"900","status":"` + st + `"}]}`))
		default:
			w.WriteHeader(404)
		}
	}))
	defer fake.Close()

	dataDir := t.TempDir()
	d, err := db.Open(dataDir)
	if err != nil {
		t.Fatal(err)
	}
	d.EnsureAdmin("flo", "secret-password")
	u, _ := d.UserByName("flo")
	a := &API{DB: d, Hub: events.NewHub(), Alacarte: alacarte.New(fake.URL, "u", "p"), Subsonic: &subsonic.Server{DataDir: dataDir}}

	body := `{"songId":"1","albumId":"900","title":"Lumière","artist":"Aurore Nord"}`
	rec := httptest.NewRecorder()
	a.catalogFavorite(rec, httptest.NewRequest("POST", "/api/catalog/favorite", strings.NewReader(body)), u)
	if rec.Code != 202 {
		t.Fatalf("status %d: %s", rec.Code, rec.Body)
	}
	var p pendingFav
	json.Unmarshal(rec.Body.Bytes(), &p)
	// Numbers 1, 2, 4 on Apple: 3 is a hole, 4 is not out yet
	if p.Total != 4 || p.Released != 2 || strings.Join(p.MissingAtStart, ",") != "3,4" || p.State != "downloading" || downloads.Load() != 1 {
		t.Fatalf("heart: %+v, downloads %d", p, downloads.Load())
	}

	// Download over and the album scanned: 2 songs in the library
	jobDone.Store(true)
	d.UpsertTracks([]*db.Track{
		{ID: "tr-a", TrackNo: 1, Path: "Mes FLAC/Aurore Nord - Polaire/01.flac", Title: "Lumière", Artist: "Aurore Nord", AlbumArtist: "Aurore Nord", Album: "Polaire", AlbumID: "al-p"},
		{ID: "tr-b", TrackNo: 2, Path: "Mes FLAC/Aurore Nord - Polaire/02.flac", Title: "Nord", Artist: "Aurore Nord", AlbumArtist: "Aurore Nord", Album: "Polaire", AlbumID: "al-p"},
	})
	a.checkFavs()

	rec = httptest.NewRecorder()
	a.catalogFavorites(rec, httptest.NewRequest("GET", "/api/catalog/favorites", nil), u)
	var out struct{ Favorites []map[string]any }
	json.Unmarshal(rec.Body.Bytes(), &out)
	if len(out.Favorites) != 1 {
		t.Fatalf("favorites: %s", rec.Body)
	}
	f := out.Favorites[0]
	if f["state"] != "done" || f["favorited"] != true || f["imported"] != float64(2) || f["complete"] != false || fmt.Sprint(f["missing"]) != "[3 4]" {
		t.Fatalf("after download: %v", f)
	}
	var starred int
	d.QueryRow(`SELECT COUNT(*) FROM stars WHERE user_id = ? AND item_id = 'tr-a'`, u.ID).Scan(&starred)
	if starred != 1 {
		t.Fatal("the song was not put in Favoris")
	}
}
