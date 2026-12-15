package api

import (
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// Music videos downloaded by à la carte: <music>/Mes Clips/<Artiste>/<Titre>.mp4, with <Titre>.jpg next to it.
// Listed and streamed here so the apps can play them; the download itself goes through /api/alacarte/clips/….

type clipItem struct {
	ID       string `json:"id"` // path relative to the clips folder ("Artiste/Titre.mp4")
	Artist   string `json:"artist"`
	Title    string `json:"title"`
	Size     int64  `json:"size"`
	Added    int64  `json:"added"` // unix seconds
	HasThumb bool   `json:"hasThumb"`
}

func (a *API) clipsRoot() string {
	name := os.Getenv("AMDL_CLIPS_FOLDER")
	if name == "" {
		name = "Mes Clips"
	}
	return filepath.Join(a.MusicDir, name)
}

// clipPath resolves an id to a file inside the clips folder, or "" when it points elsewhere.
func (a *API) clipPath(id string) string {
	if id == "" || strings.Contains(id, "..") || strings.HasPrefix(id, "/") {
		return ""
	}
	root := a.clipsRoot()
	full := filepath.Join(root, filepath.FromSlash(id))
	if !strings.HasPrefix(full, root+string(filepath.Separator)) || !strings.EqualFold(filepath.Ext(full), ".mp4") {
		return ""
	}
	return full
}

func (a *API) clipList(w http.ResponseWriter, r *http.Request, u *db.User) {
	root := a.clipsRoot()
	out := []clipItem{}
	artists, _ := os.ReadDir(root)
	for _, ad := range artists {
		if !ad.IsDir() || strings.HasPrefix(ad.Name(), ".") {
			continue
		}
		files, _ := os.ReadDir(filepath.Join(root, ad.Name()))
		for _, f := range files {
			n := f.Name()
			if f.IsDir() || strings.HasPrefix(n, ".") || !strings.EqualFold(filepath.Ext(n), ".mp4") {
				continue
			}
			info, err := f.Info()
			if err != nil || info.Size() == 0 {
				continue
			}
			base := strings.TrimSuffix(n, filepath.Ext(n))
			_, terr := os.Stat(filepath.Join(root, ad.Name(), base+".jpg"))
			out = append(out, clipItem{
				ID: ad.Name() + "/" + n, Artist: ad.Name(), Title: base,
				Size: info.Size(), Added: info.ModTime().Unix(), HasThumb: terr == nil,
			})
		}
	}
	sort.Slice(out, func(i, j int) bool {
		if !strings.EqualFold(out[i].Artist, out[j].Artist) {
			return strings.ToLower(out[i].Artist) < strings.ToLower(out[j].Artist)
		}
		return out[i].Added > out[j].Added
	})
	writeJSON(w, map[string]any{"clips": out})
}

func (a *API) clipVideo(w http.ResponseWriter, r *http.Request, u *db.User) {
	full := a.clipPath(r.URL.Query().Get("id"))
	if full == "" {
		jsonError(w, http.StatusNotFound, "clip introuvable")
		return
	}
	w.Header().Set("Content-Type", "video/mp4")
	http.ServeFile(w, r, full) // Range requests: seeking works
}

func (a *API) clipThumb(w http.ResponseWriter, r *http.Request, u *db.User) {
	full := a.clipPath(r.URL.Query().Get("id"))
	if full == "" {
		jsonError(w, http.StatusNotFound, "clip introuvable")
		return
	}
	jpg := strings.TrimSuffix(full, filepath.Ext(full)) + ".jpg"
	if _, err := os.Stat(jpg); err != nil {
		jsonError(w, http.StatusNotFound, "pas de vignette")
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "public, max-age=86400")
	http.ServeFile(w, r, jpg)
}

func (a *API) clipDelete(w http.ResponseWriter, r *http.Request, u *db.User) {
	if !u.Admin {
		jsonError(w, http.StatusForbidden, "réservé au compte administrateur")
		return
	}
	full := a.clipPath(r.URL.Query().Get("id"))
	if full == "" {
		jsonError(w, http.StatusNotFound, "clip introuvable")
		return
	}
	if err := os.Remove(full); err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	os.Remove(strings.TrimSuffix(full, filepath.Ext(full)) + ".jpg")
	dir := filepath.Dir(full)
	if left, _ := os.ReadDir(dir); len(left) == 0 {
		os.Remove(dir)
	}
	writeJSON(w, map[string]any{"ok": true})
}
