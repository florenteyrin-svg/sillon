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
	"regexp"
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
	a.serveLogo(w, r, id, func(dir, dest string) error { return a.fetchArtistLogo(id, dir, dest) })
}

// catalogArtistLogo: the logo of an Apple Music artist, by Apple id (the Apple Music artist page).
func (a *API) catalogArtistLogo(w http.ResponseWriter, r *http.Request, u *db.User) {
	id := r.PathValue("id")
	if id == "" || strings.Trim(id, "0123456789") != "" {
		jsonError(w, 404, "unknown artist")
		return
	}
	if !a.requireAlacarte(w) {
		return
	}
	a.serveLogo(w, r, "apple-"+id, func(dir, dest string) error { return a.fetchAppleLogo(id, "Apple "+id, dir, dest) })
}

// serveLogo serves a logo kept in the data folder, fetching it the first time.
func (a *API) serveLogo(w http.ResponseWriter, r *http.Request, key string, fetch func(dir, dest string) error) {
	dir := filepath.Join(a.Subsonic.DataDir, "artists")
	img, none := filepath.Join(dir, key+".logo.png"), filepath.Join(dir, key+".nologo2")
	m, _ := artistLogoLocks.LoadOrStore(key, &sync.Mutex{})
	m.(*sync.Mutex).Lock()
	defer m.(*sync.Mutex).Unlock()

	if _, err := os.Stat(img); err != nil {
		if st, err := os.Stat(none); err == nil && time.Since(st.ModTime()) < artistNoPhotoRetry {
			jsonError(w, 404, "no logo for this artist")
			return
		}
		if err := fetch(dir, img); err != nil {
			if errors.Is(err, errNoLogo) {
				os.MkdirAll(dir, 0o755)
				os.WriteFile(none, nil, 0o644)
			} else {
				log.Printf("artist logo: %s: %v", key, err)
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
	res, err := a.Alacarte.SearchArtists(name)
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
	return a.fetchAppleLogo(appleID, ar.Name, dir, dest)
}

// fetchAppleLogo saves the logo of an Apple Music artist (by Apple id), if Apple has one.
func (a *API) fetchAppleLogo(appleID, name, dir, dest string) error {
	ar := struct{ Name string }{name}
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
		w = min(w, l.Width) // never larger than Apple's original
		h = w * l.Height / l.Width
	} else {
		h = 400
	}
	resp, used, err := appleImage(l.URL, [][2]int{{int(w), int(h)}}, []string{"png", "webp", "jpg"})
	if err != nil {
		return fmt.Errorf("logo %s: %w", l.Key, err)
	}
	log.Printf("artist logo: %s from %s", ar.Name, used)
	defer resp.Body.Close()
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
	return os.Rename(tmp, dest)
}

// appleImage downloads a picture from Apple's image servers. Their addresses are templates
// ({w}x{h}{c}.{f}, or a fixed ".jpg"), and some servers refuse some forms (403) depending on where the
// request comes from: sizes, formats, crop codes and Apple's other image servers are tried in turn.
func appleImage(template string, sizes [][2]int, formats []string) (*http.Response, string, error) {
	tmpl := template
	if !strings.Contains(tmpl, "{f}") {
		if i := strings.LastIndex(tmpl, "."); i > strings.LastIndex(tmpl, "/") {
			tmpl = tmpl[:i] + ".{f}"
		}
	}
	crops := []string{""}
	if strings.Contains(tmpl, "{c}") {
		crops = []string{"bb", "", "sr"}
	}
	hc := &http.Client{Timeout: 30 * time.Second}
	var tried []string
	for _, host := range []string{"", "is2-ssl", "is4-ssl", "is5-ssl"} {
		for _, sz := range sizes {
			for _, c := range crops {
				for _, f := range formats {
					src := strings.NewReplacer("{w}", fmt.Sprint(sz[0]), "{h}", fmt.Sprint(sz[1]), "{f}", f, "{c}", c).Replace(tmpl)
					if host != "" {
						src = regexp.MustCompile(`://is\d-ssl\.`).ReplaceAllString(src, "://"+host+".")
					}
					req, _ := http.NewRequest("GET", src, nil)
					req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36")
					req.Header.Set("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8")
					r, err := hc.Do(req)
					if err != nil {
						return nil, "", err
					}
					if r.StatusCode == 200 {
						return r, src, nil
					}
					body, _ := io.ReadAll(io.LimitReader(r.Body, 160))
					r.Body.Close()
					tried = append(tried, fmt.Sprintf("%s → %d %s", src, r.StatusCode, strings.TrimSpace(string(body))))
					if len(tried) >= 40 {
						return nil, "", fmt.Errorf("Apple refused every form tried: %s", strings.Join(tried, "; "))
					}
				}
			}
		}
	}
	return nil, "", fmt.Errorf("Apple refused every form tried: %s", strings.Join(tried, "; "))
}
