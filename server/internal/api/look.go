package api

import (
	"encoding/json"
	"net/http"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// The look (theme) chosen by the user, the same on the phone, the PC and the Apple TV: each app reads it when it
// comes to the front and writes it when the user picks another one.

type look struct {
	Theme string `json:"theme"` // "" until one was picked
}

func (a *API) lookGet(w http.ResponseWriter, r *http.Request, u *db.User) {
	v, err := a.DB.UserPref(u.ID, "theme")
	if err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, look{Theme: v})
}

func (a *API) lookSet(w http.ResponseWriter, r *http.Request, u *db.User) {
	var l look
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&l); err != nil || !validTheme(l.Theme) {
		jsonError(w, http.StatusBadRequest, "thème invalide")
		return
	}
	if err := a.DB.SetUserPref(u.ID, "theme", l.Theme); err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, l)
}

// validTheme: a short lower case id. The list itself lives in the apps, so a new theme needs no server update.
func validTheme(s string) bool {
	if s == "" || len(s) > 32 {
		return false
	}
	for _, c := range s {
		if (c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '-' {
			return false
		}
	}
	return true
}
