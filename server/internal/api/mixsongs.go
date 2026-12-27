package api

import (
	"errors"
	"net/http"
	"os"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
	"github.com/florenteyrin-svg/sillon/server/internal/mix"
	"github.com/florenteyrin-svg/sillon/server/internal/subsonic"
)

func mixOf(t *db.Track) mix.Song {
	return mix.Song{Path: t.Path, Size: t.Size, Mtime: t.Mtime, Duration: t.Duration}
}

// mixPlaylists: the playlists of this account, and how many of their songs are known already (Windows tool).
func (a *API) mixPlaylists(w http.ResponseWriter, r *http.Request, u *db.User) {
	lists, err := a.Subsonic.OwnPlaylists(u)
	if err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	out := []map[string]any{}
	for _, p := range lists {
		tracks, _, err := a.Subsonic.TracksOf(p.ID, u)
		if err != nil || len(tracks) == 0 {
			continue
		}
		known := 0
		for _, t := range tracks {
			if a.Songs.Has(mixOf(t)) {
				known++
			}
		}
		out = append(out, map[string]any{"id": p.ID, "name": p.Name, "songs": len(tracks), "known": known, "smart": p.Smart() && p.ID != subsonic.FavoritesID && p.ID != subsonic.MostPlayedID})
	}
	writeJSON(w, map[string]any{"playlists": out})
}

// mixSongs: the songs of these playlists that nothing is known of yet, each one once, in their order.
func (a *API) mixSongs(w http.ResponseWriter, r *http.Request, u *db.User) {
	seen, known := map[string]bool{}, 0
	out := []map[string]any{}
	for _, id := range r.Form["playlist"] {
		tracks, found, err := a.Subsonic.TracksOf(id, u)
		if err != nil {
			jsonError(w, http.StatusInternalServerError, err.Error())
			return
		}
		if !found {
			jsonError(w, http.StatusNotFound, "unknown playlist")
			return
		}
		for _, t := range tracks {
			if seen[t.ID] {
				continue
			}
			seen[t.ID] = true
			if a.Songs.Has(mixOf(t)) {
				known++
				continue
			}
			out = append(out, map[string]any{"id": t.ID, "title": t.Title, "artist": t.Artist, "duration": t.Duration})
		}
	}
	writeJSON(w, map[string]any{"songs": out, "known": known})
}

func (a *API) mixSongGet(w http.ResponseWriter, r *http.Request, u *db.User) {
	song, ok := a.mixSong(r.PathValue("id"))
	if !ok || !a.Songs.Has(song) {
		jsonError(w, http.StatusNotFound, "nothing known of this song")
		return
	}
	p, kind := a.Songs.Info(song), "application/json"
	if r.PathValue("part") == "intro" {
		p, kind = a.Songs.Intro(song), "audio/flac"
		if _, err := os.Stat(p); err != nil {
			jsonError(w, http.StatusNotFound, "no intro")
			return
		}
	}
	w.Header().Set("Content-Type", kind)
	http.ServeFile(w, r, p)
}

func (a *API) mixSongPut(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !u.Admin {
		jsonError(w, http.StatusForbidden, "admin only")
		return
	}
	song, ok := a.mixSong(r.PathValue("id"))
	if !ok {
		jsonError(w, http.StatusNotFound, "unknown song")
		return
	}
	save := a.Songs.SaveInfo
	if r.PathValue("part") == "intro" {
		save = a.Songs.SaveIntro
	}
	if err := save(song, r.Body); errors.Is(err, mix.ErrBadSong) {
		jsonError(w, http.StatusBadRequest, err.Error())
	} else if err != nil {
		jsonError(w, http.StatusInsufficientStorage, err.Error())
	} else {
		writeJSON(w, map[string]any{"ok": true})
	}
}
