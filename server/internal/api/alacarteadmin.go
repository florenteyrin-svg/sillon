package api

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// À la carte's own pages, through Sillon, so the app is the only place to manage it: the download queue,
// the settings and the Apple account sign-in (with its 2FA code), and the maintenance jobs.
// Admin account only; only these parts of à la carte are reachable.
var alacarteAllowed = []string{
	"queue", "download/", "settings", "health", "clips/",
}

func (a *API) alacarteAdmin(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !a.requireAlacarte(w) {
		return
	}
	if !u.Admin {
		jsonError(w, http.StatusForbidden, "réservé au compte administrateur")
		return
	}
	path := r.PathValue("path")
	ok := false
	for _, p := range alacarteAllowed {
		if path == strings.TrimSuffix(p, "/") || strings.HasPrefix(path, p) || strings.HasPrefix(path, p+"/") {
			ok = true
		}
	}
	if !ok || strings.Contains(path, "..") {
		jsonError(w, 404, "not available")
		return
	}
	var in any
	if r.Body != nil && (r.Method == "POST" || r.Method == "PUT" || r.Method == "DELETE") {
		b, _ := io.ReadAll(io.LimitReader(r.Body, 64<<10))
		if len(strings.TrimSpace(string(b))) > 0 {
			in = json.RawMessage(b)
		} else if r.Method != "DELETE" {
			in = json.RawMessage("{}")
		}
	}
	target := "/api/" + path
	if q := r.URL.Query(); len(q) > 0 {
		q.Del("key") // Sillon's own key stays here
		if enc := q.Encode(); enc != "" {
			target += "?" + enc
		}
	}
	var out json.RawMessage
	if err := a.Alacarte.Do(r.Method, target, in, &out); err != nil {
		alacarteError(w, err)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	if len(out) == 0 {
		out = json.RawMessage("{}")
	}
	w.Write(out)
}
