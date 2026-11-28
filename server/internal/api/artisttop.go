package api

import (
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// The artist's "Classement des morceaux": Apple Music's most played songs of a library artist, the ones
// already in the library marked (they play from the server). Kept 12 hours per artist.
type topEntry struct {
	songs []any
	at    time.Time
}

var (
	topMu    sync.Mutex
	topCache = map[string]topEntry{}
)

func (a *API) artistTop(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !a.requireAlacarte(w) {
		return
	}
	id := r.PathValue("id")
	if !strings.HasPrefix(id, "ar-") {
		jsonError(w, 404, "unknown artist")
		return
	}
	topMu.Lock()
	e, ok := topCache[id]
	topMu.Unlock()
	if !ok || time.Since(e.at) > 12*time.Hour {
		ar, err := a.DB.ArtistByID(id)
		if err != nil || ar == nil {
			jsonError(w, 404, "unknown artist")
			return
		}
		appleID, err := a.appleArtistID(ar.Name)
		if err != nil {
			alacarteError(w, err)
			return
		}
		songs := []any{}
		if appleID != "" {
			res, err := a.Alacarte.TopSongs(appleID, 20)
			if err != nil {
				alacarteError(w, err)
				return
			}
			if list, ok := res["songs"].([]any); ok {
				songs = list
			}
		}
		e = topEntry{songs, time.Now()}
		topMu.Lock()
		topCache[id] = e
		topMu.Unlock()
	}
	// Marked on every call: a song downloaded since shows as in the library at once
	res := map[string]any{"songs": e.songs}
	a.markOwned(res)
	writeJSON(w, res)
}

// catalogArtistTop: the top songs of an Apple Music artist (by Apple id), for the Apple Music artist page.
func (a *API) catalogArtistTop(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !a.requireAlacarte(w) {
		return
	}
	appleID := r.PathValue("id")
	key := "apple-" + appleID
	topMu.Lock()
	e, ok := topCache[key]
	topMu.Unlock()
	if !ok || time.Since(e.at) > 12*time.Hour {
		res, err := a.Alacarte.TopSongs(appleID, 20)
		if err != nil {
			alacarteError(w, err)
			return
		}
		songs, _ := res["songs"].([]any)
		if songs == nil {
			songs = []any{}
		}
		e = topEntry{songs, time.Now()}
		topMu.Lock()
		topCache[key] = e
		topMu.Unlock()
	}
	res := map[string]any{"songs": e.songs}
	a.markOwned(res)
	writeJSON(w, res)
}
