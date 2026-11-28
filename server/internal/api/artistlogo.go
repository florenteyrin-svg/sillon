package api

import (
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/alacarte"
	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// Artist logos: the stylised name Apple Music shows on some artist pages (a picture with a transparent
// background). Kept in the data folder; an artist with none is asked again after a week.
var errNoLogo = errors.New("no logo for this artist on Apple Music")

var artistLogoLocks sync.Map

func (a *API) artistLogo(w http.ResponseWriter, r *http.Request, u *db.User) {
	id := r.PathValue("id")
	if !strings.HasPrefix(id, "ar-") || strings.ContainsAny(id, `/\.`) {
		jsonError(w, 404, "unknown artist")
		return
	}
	dir := filepath.Join(a.Subsonic.DataDir, "artists")
	img, none := filepath.Join(dir, id+".logo.png"), filepath.Join(dir, id+".nologo")
	m, _ := artistLogoLocks.LoadOrStore(id, &sync.Mutex{})
	m.(*sync.Mutex).Lock()
	defer m.(*sync.Mutex).Unlock()

	if _, err := os.Stat(img); err != nil {
		if st, err := os.Stat(none); err == nil && time.Since(st.ModTime()) < artistNoPhotoRetry {
			jsonError(w, 404, "no logo for this artist")
			return
		}
		if err := a.fetchArtistLogo(id, dir, img); err != nil {
			if errors.Is(err, errNoLogo) {
				os.MkdirAll(dir, 0o755)
				os.WriteFile(none, nil, 0o644)
			} else {
				log.Printf("artist logo: %s: %v", id, err)
			}
			jsonError(w, 404, err.Error())
			return
		}
		os.Remove(none)
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "public, max-age=604800")
	http.ServeFile(w, r, img)
}

// appleArtistID finds the Apple Music id of a library artist, by exact name.
func (a *API) appleArtistID(name string) (string, error) {
	res, err := a.Alacarte.Search(name, 5)
	if err != nil {
		return "", err
	}
	list, _ := res["artists"].([]any)
	for _, x := range list {
		m, _ := x.(map[string]any)
		if n, _ := m["name"].(string); fold(n) == fold(name) {
			if id, _ := m["id"].(string); id != "" {
				return id, nil
			}
		}
	}
	return "", nil
}

func (a *API) fetchArtistLogo(id, dir, dest string) error {
	if a.Alacarte == nil {
		return fmt.Errorf("à la carte is not configured")
	}
	ar, err := a.DB.ArtistByID(id)
	if err != nil || ar == nil {
		return fmt.Errorf("unknown artist")
	}
	appleID, err := a.appleArtistID(ar.Name)
	if err != nil {
		return err
	}
	if appleID == "" {
		return fmt.Errorf("%s: %w", ar.Name, errNoLogo)
	}
	var art struct {
		Logos []struct {
			Key    string  `json:"key"`
			URL    string  `json:"url"`
			Width  float64 `json:"width"`
			Height float64 `json:"height"`
		} `json:"logos"`
		Keys []string `json:"keys"`
	}
	if err := a.Alacarte.Do("GET", "/api/artist/"+url.PathEscape(appleID)+"/artwork", nil, &art); err != nil {
		var ae *alacarte.Error
		if errors.As(err, &ae) && ae.Status == 404 {
			return fmt.Errorf("%s: à la carte gives no artist logos, update the image", ar.Name)
		}
		return err
	}
	if len(art.Logos) == 0 {
		log.Printf("artist logo: %s: none (Apple artwork: %s)", ar.Name, strings.Join(art.Keys, ", "))
		return fmt.Errorf("%s: %w", ar.Name, errNoLogo)
	}
	l := art.Logos[0]
	w, h := 1200.0, 0.0
	if l.Width > 0 && l.Height > 0 {
		h = w * l.Height / l.Width
	} else {
		h = 400
	}
	src := strings.NewReplacer("{w}", fmt.Sprint(int(w)), "{h}", fmt.Sprint(int(h)), "{f}", "png", "{c}", "").Replace(l.URL)
	hc := &http.Client{Timeout: 30 * time.Second}
	resp, err := hc.Get(src)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("logo: %s", resp.Status)
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	tmp := dest + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		return err
	}
	if _, err := io.Copy(f, resp.Body); err != nil {
		f.Close()
		os.Remove(tmp)
		return err
	}
	f.Close()
	log.Printf("artist logo: %s (%s)", ar.Name, l.Key)
	return os.Rename(tmp, dest)
}
