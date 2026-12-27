package api

import (
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
	"github.com/florenteyrin-svg/sillon/server/internal/mix"
)

func (a *API) mixSong(id string) (mix.Song, bool) {
	t, err := a.DB.TrackByID(id)
	if err != nil || t == nil {
		return mix.Song{}, false
	}
	return mix.Song{Path: t.Path, Size: t.Size, Mtime: t.Mtime, Duration: t.Duration}, true
}

// mixTransition: how to go from a song to the next one. "preparing" until it is ready (the app asks again), and
// "failed" when it cannot be made: the songs then simply follow each other.
func (a *API) mixTransition(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Mix == nil {
		writeJSON(w, map[string]any{"status": "off"})
		return
	}
	from, ok1 := a.mixSong(r.FormValue("from"))
	to, ok2 := a.mixSong(r.FormValue("to"))
	if !ok1 || !ok2 {
		jsonError(w, http.StatusNotFound, "unknown song")
		return
	}
	t, err := a.Mix.Transition(from, to)
	switch {
	case errors.Is(err, mix.ErrPreparing):
		stage, percent := a.Mix.Progress(from, to)
		writeJSON(w, map[string]any{"status": "preparing", "stage": stage, "progress": percent})
	case err != nil:
		writeJSON(w, map[string]any{"status": "failed"})
	default:
		writeJSON(w, struct {
			Status string `json:"status"`
			*mix.Transition
		}{"done", t})
	}
}

// mixSegment sends one song of the mix (id) as a single file, with the transition from prev before it and stopped
// where the transition to next begins. With prepare=1 only its status is given.
// When it cannot be had it is an error, never another sound: the app then plays the plain song.
func (a *API) mixSegment(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Mix == nil {
		jsonError(w, http.StatusServiceUnavailable, "no DJ mix")
		return
	}
	prepare := r.FormValue("prepare") != ""
	song, ok := a.mixSong(r.FormValue("id"))
	if !ok {
		jsonError(w, http.StatusNotFound, "unknown song")
		return
	}
	var ends [2]*mix.Transition
	for i, id := range []string{r.FormValue("prev"), r.FormValue("next")} {
		if id == "" {
			continue
		}
		other, ok := a.mixSong(id)
		if !ok {
			jsonError(w, http.StatusNotFound, "unknown song")
			return
		}
		from, to := other, song
		if i == 1 {
			from, to = song, other
		}
		t, err := a.Mix.Transition(from, to)
		if err != nil {
			if prepare && errors.Is(err, mix.ErrPreparing) {
				writeJSON(w, map[string]any{"status": "preparing"})
				return
			}
			jsonError(w, http.StatusServiceUnavailable, "transition not ready")
			return
		}
		ends[i] = t
	}
	wait := 25 * time.Second
	if prepare {
		wait = 0
	}
	rate, _ := strconv.Atoi(r.FormValue("rate"))
	p, err := a.Mix.Segment(song, ends[0], ends[1], rate, wait)
	if prepare {
		status := "done"
		if errors.Is(err, mix.ErrPreparing) {
			status = "preparing"
		} else if err != nil {
			status = "failed"
		}
		writeJSON(w, map[string]any{"status": status})
		return
	}
	if err != nil {
		jsonError(w, http.StatusServiceUnavailable, "segment not ready")
		return
	}
	w.Header().Set("Content-Type", "audio/flac")
	http.ServeFile(w, r, p)
}
