package api

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// A heart on an Apple Music song not yet on the server: its whole album is downloaded, then the song goes into
// Favoris. Apple says how many songs the album has and which are out already, so the person learns at once if
// the album is still incomplete (a release not fully out), and at the end how many songs really arrived.
// Kept in the data folder, so a restart does not lose them.

type pendingFav struct {
	ID          string `json:"id"`
	UserID      int64  `json:"userId"`
	SongID      string `json:"songId"`
	AlbumID     string `json:"albumId"`
	Title       string `json:"title"`
	Artist      string `json:"artist"`
	Album       string `json:"album"`
	Total       int    `json:"total"`    // songs on the album
	Released    int    `json:"released"` // songs already out when the heart was put
	State       string `json:"state"`    // downloading | done | failed
	Imported    int    `json:"imported"` // songs of the album found in the library at the end
	Favorited   bool   `json:"favorited"`
	Message     string `json:"message,omitempty"`
	CreatedAt   int64  `json:"createdAt"`
	JobDoneAt   int64  `json:"jobDoneAt,omitempty"`
	CompletedAt int64  `json:"completedAt,omitempty"`
}

// Complete: every song of the album is out and in the library.
func (p pendingFav) complete() bool {
	return p.Total > 0 && p.Released >= p.Total && p.Imported >= p.Total
}

var (
	favMu      sync.Mutex
	favWatcher sync.Once
)

func (a *API) favPath() string { return filepath.Join(a.Subsonic.DataDir, "pending-favorites.json") }

func (a *API) loadFavs() []pendingFav {
	var list []pendingFav
	if b, err := os.ReadFile(a.favPath()); err == nil {
		json.Unmarshal(b, &list)
	}
	return list
}

func (a *API) saveFavs(list []pendingFav) {
	cut := time.Now().Add(-7 * 24 * time.Hour).UnixMilli()
	keep := list[:0]
	for _, p := range list {
		if p.CreatedAt > cut || p.State == "downloading" {
			keep = append(keep, p)
		}
	}
	b, _ := json.Marshal(keep)
	tmp := a.favPath() + ".tmp"
	if os.WriteFile(tmp, b, 0o644) == nil {
		os.Rename(tmp, a.favPath())
	}
}

func (a *API) catalogFavorite(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !a.requireAlacarte(w) {
		return
	}
	var b struct{ SongID, AlbumID, Title, Artist string }
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10)).Decode(&b); err != nil || b.SongID == "" || b.AlbumID == "" {
		jsonError(w, 400, "titre et album requis")
		return
	}
	res, err := a.Alacarte.Album(b.AlbumID)
	if err != nil {
		alacarteError(w, err)
		return
	}
	album, _ := res["album"].(map[string]any)
	tracks, _ := album["tracks"].([]any)
	total, released := 0, 0
	if n, ok := album["trackCount"].(float64); ok {
		total = int(n)
	}
	for _, x := range tracks {
		m, _ := x.(map[string]any)
		if out, ok := m["released"].(bool); !ok || out {
			released++
		}
	}
	if total < len(tracks) {
		total = len(tracks)
	}
	name, _ := album["name"].(string)
	if _, err := a.Alacarte.Download("album", b.AlbumID, ""); err != nil {
		alacarteError(w, err)
		return
	}
	id := make([]byte, 8)
	rand.Read(id)
	p := pendingFav{
		ID: hex.EncodeToString(id), UserID: u.ID, SongID: b.SongID, AlbumID: b.AlbumID, Title: b.Title, Artist: b.Artist,
		Album: name, Total: total, Released: released, State: "downloading", CreatedAt: time.Now().UnixMilli(),
	}
	favMu.Lock()
	a.saveFavs(append(a.loadFavs(), p))
	favMu.Unlock()
	log.Printf("favourite: %q by %s, album %q downloading (%d of %d songs out)", b.Title, b.Artist, name, released, total)
	go a.pollJobs()
	a.startFavWatcher()
	w.WriteHeader(http.StatusAccepted)
	writeJSON(w, p)
}

// catalogFavorites: the hearts of the last 7 days and where they are (the apps notify when one is over).
func (a *API) catalogFavorites(w http.ResponseWriter, r *http.Request, u *db.User) {
	a.startFavWatcher()
	favMu.Lock()
	list := a.loadFavs()
	favMu.Unlock()
	mine := []map[string]any{}
	sort.Slice(list, func(i, j int) bool { return list[i].CreatedAt > list[j].CreatedAt })
	for _, p := range list {
		if p.UserID == u.ID {
			mine = append(mine, map[string]any{"id": p.ID, "songId": p.SongID, "albumId": p.AlbumID, "title": p.Title,
				"artist": p.Artist, "album": p.Album, "total": p.Total, "released": p.Released, "state": p.State,
				"imported": p.Imported, "favorited": p.Favorited, "complete": p.complete(), "message": p.Message})
		}
	}
	writeJSON(w, map[string]any{"favorites": mine})
}

func (a *API) startFavWatcher() {
	favWatcher.Do(func() {
		go func() {
			for {
				a.checkFavs()
				time.Sleep(20 * time.Second)
			}
		}()
	})
}

// checkFavs follows the albums being downloaded for a heart: once the album is in the library, the song is
// put in Favoris and the album's songs are counted.
func (a *API) checkFavs() {
	if a.Subsonic == nil || a.Alacarte == nil || a.DB == nil {
		return
	}
	favMu.Lock()
	list := a.loadFavs()
	favMu.Unlock()
	busy := false
	for _, p := range list {
		if p.State == "downloading" {
			busy = true
		}
	}
	if !busy || a.Alacarte == nil {
		return
	}
	jobs, err := a.Alacarte.Jobs()
	if err != nil {
		return
	}
	now := time.Now()
	changed := false
	for i := range list {
		p := &list[i]
		if p.State != "downloading" {
			continue
		}
		state, errMsg := "", ""
		for _, j := range jobs {
			if k, _ := j["kind"].(string); k != "album" {
				continue
			}
			if id, _ := j["albumId"].(string); id != p.AlbumID {
				continue
			}
			st, _ := j["status"].(string)
			switch st {
			case "done":
				state = "done"
			case "failed", "cancelled":
				if state == "" {
					state = "failed"
					errMsg, _ = j["error"].(string)
				}
			default:
				state = "running"
			}
			if state == "running" {
				break
			}
		}
		switch {
		case state == "done":
			if p.JobDoneAt == 0 {
				p.JobDoneAt = now.UnixMilli()
				changed = true
			}
			// The library is scanned a few seconds after the files arrive
			if tid := a.librarySongID(p.Artist, p.Title); tid != "" {
				a.DB.Star(p.UserID, []string{tid})
				p.Favorited = true
				a.DB.QueryRow(`SELECT COUNT(*) FROM tracks WHERE album_id = (SELECT album_id FROM tracks WHERE id = ?)`, tid).Scan(&p.Imported)
				p.State, p.CompletedAt, changed = "done", now.UnixMilli(), true
				log.Printf("favourite: %q in Favoris, album %q: %d of %d songs", p.Title, p.Album, p.Imported, p.Total)
			} else if now.Sub(time.UnixMilli(p.JobDoneAt)) > 10*time.Minute {
				p.State, p.CompletedAt, changed = "done", now.UnixMilli(), true
				p.Message = "album téléchargé, mais ce titre n'a pas été retrouvé dans la bibliothèque"
			}
		case state == "failed":
			p.State, p.CompletedAt, changed = "failed", now.UnixMilli(), true
			p.Message = errMsg
		case now.Sub(time.UnixMilli(p.CreatedAt)) > 3*time.Hour:
			p.State, p.CompletedAt, changed = "failed", now.UnixMilli(), true
			p.Message = "le téléchargement n'a pas abouti"
		}
	}
	if changed {
		favMu.Lock()
		// Hearts added meanwhile are kept
		fresh := a.loadFavs()
		byID := map[string]pendingFav{}
		for _, p := range list {
			byID[p.ID] = p
		}
		for i, p := range fresh {
			if q, ok := byID[p.ID]; ok {
				fresh[i] = q
			}
		}
		a.saveFavs(fresh)
		favMu.Unlock()
	}
}

// librarySongID finds a library song by artist and title (as the catalog marks the songs already owned).
func (a *API) librarySongID(artist, title string) string {
	rows, err := a.DB.Query(`SELECT id, artist, album_artist, title FROM tracks WHERE title LIKE ? COLLATE NOCASE`, "%"+firstWord(title)+"%")
	if err != nil {
		return ""
	}
	defer rows.Close()
	want := norm(title)
	for rows.Next() {
		var id, ar, aa, t string
		rows.Scan(&id, &ar, &aa, &t)
		if norm(t) == want && (norm(ar) == norm(artist) || norm(aa) == norm(artist)) {
			return id
		}
	}
	return ""
}

func firstWord(s string) string {
	for i, r := range s {
		if r == ' ' || r == '(' || r == '[' {
			if i > 0 {
				return s[:i]
			}
		}
	}
	return s
}
