package api

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// Music videos downloaded by à la carte: <music>/Mes Clips/<Artiste - Album>/NN. Titre.mp4, with the .jpg next to it
// (Mes FLAC's layout; older clips were <Artiste>/<Titre>.mp4). à la carte's .sillon-clips.json gives each one's
// artist, title and album.
// Listed and streamed here so the apps can play them; the download itself goes through /api/alacarte/clips/….

type clipItem struct {
	ID       string `json:"id"` // path relative to the clips folder ("Artiste/Titre.mp4")
	Artist   string `json:"artist"`
	Title    string `json:"title"`
	Size     int64  `json:"size"`
	Added    int64  `json:"added"` // unix seconds
	HasThumb bool   `json:"hasThumb"`
	Album    string `json:"album,omitempty"`
	Track    int    `json:"track,omitempty"`
}

type clipIndexEntry struct {
	Artist string `json:"artist"`
	Title  string `json:"title"`
	Album  string `json:"album"`
	Track  int    `json:"track"`
}

var trackPrefix = regexp.MustCompile(`^\d{1,3}\.\s+`)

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
	index := map[string]clipIndexEntry{}
	if b, err := os.ReadFile(filepath.Join(root, ".sillon-clips.json")); err == nil {
		json.Unmarshal(b, &index)
	}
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
			id := ad.Name() + "/" + n
			c := clipItem{
				ID: id, Artist: strings.TrimSuffix(ad.Name(), " - Clips"), Title: trackPrefix.ReplaceAllString(strings.TrimSuffix(n, filepath.Ext(n)), ""),
				Size: info.Size(), Added: info.ModTime().Unix(), HasThumb: true, // made from the video when à la carte left none
			}
			if e, ok := index[id]; ok {
				if e.Artist != "" {
					c.Artist = e.Artist
				}
				if e.Title != "" {
					c.Title = e.Title
				}
				c.Album, c.Track = e.Album, e.Track
			}
			out = append(out, c)
		}
	}
	sort.Slice(out, func(i, j int) bool {
		if !strings.EqualFold(out[i].Artist, out[j].Artist) {
			return strings.ToLower(out[i].Artist) < strings.ToLower(out[j].Artist)
		}
		if out[i].Album != out[j].Album {
			return out[i].Album < out[j].Album
		}
		if out[i].Track != out[j].Track {
			return out[i].Track < out[j].Track
		}
		return out[i].Added > out[j].Added
	})
	var total int64
	for _, c := range out {
		total += c.Size
	}
	free := int64(-1)
	var st syscall.Statfs_t
	if syscall.Statfs(a.MusicDir, &st) == nil {
		free = int64(st.Bavail) * int64(st.Bsize)
	}
	writeJSON(w, map[string]any{
		"clips": out, "totalSize": total, "freeSpace": free,
		"bytesPerSecond": clipRate(root, out), // to estimate the size of clips not downloaded yet
	})
}

var (
	clipDurMu sync.Mutex
	clipDurs  = map[string]float64{} // path|size -> seconds
)

// clipRate is the average size of one second of the clips already there (bytes), or 0 when unknown.
// Durations come from ffprobe once per file; at most 20 files are measured.
func clipRate(root string, clips []clipItem) float64 {
	var bytes, secs float64
	n := 0
	for _, c := range clips {
		if n >= 20 {
			break
		}
		full := filepath.Join(root, filepath.FromSlash(c.ID))
		key := fmt.Sprintf("%s|%d", full, c.Size)
		clipDurMu.Lock()
		d, ok := clipDurs[key]
		clipDurMu.Unlock()
		if !ok {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			out, err := exec.CommandContext(ctx, "ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", full).Output()
			cancel()
			if err == nil {
				d, _ = strconv.ParseFloat(strings.TrimSpace(string(out)), 64)
			}
			clipDurMu.Lock()
			clipDurs[key] = d
			clipDurMu.Unlock()
		}
		if d > 0 {
			bytes += float64(c.Size)
			secs += d
			n++
		}
	}
	if secs == 0 {
		return 0
	}
	return bytes / secs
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
	jpg, err := clipThumbFile(r.Context(), full)
	if err != nil {
		log.Printf("clip thumb %s: %v", full, err)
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

// Two ffmpeg at most: the Clips tab asks for every thumbnail at once.
var thumbSlots = make(chan struct{}, 2)

// clipThumbFile returns the clip's thumbnail: à la carte's <Titre>.jpg, or else a frame of the video, saved next to
// it (Jellyfin shows it too) or, when the folder is read-only, in the cache.
func clipThumbFile(ctx context.Context, video string) (string, error) {
	jpg := strings.TrimSuffix(video, filepath.Ext(video)) + ".jpg"
	if _, err := os.Stat(jpg); err == nil {
		return jpg, nil
	}
	cacheDir := os.Getenv("SILLON_CACHE_DIR")
	if cacheDir == "" {
		cacheDir = "/cache"
	}
	h := sha1.Sum([]byte(video))
	cached := filepath.Join(cacheDir, "clip-thumbs", hex.EncodeToString(h[:8])+".jpg")
	if _, err := os.Stat(cached); err == nil {
		return cached, nil
	}
	select {
	case thumbSlots <- struct{}{}:
		defer func() { <-thumbSlots }()
	case <-ctx.Done():
		return "", ctx.Err()
	}
	if _, err := os.Stat(jpg); err == nil { // made while waiting
		return jpg, nil
	}
	tmp := filepath.Join(cacheDir, "clip-thumbs", fmt.Sprintf("tmp-%d.jpg", time.Now().UnixNano()))
	os.MkdirAll(filepath.Dir(tmp), 0o755)
	defer os.Remove(tmp)
	// A frame well into the clip (the first seconds are often black), or near the start for a short one
	var lastErr error
	for _, at := range []string{"40", "8", "0"} {
		c, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		out, err := exec.CommandContext(c, "ffmpeg", "-y", "-v", "error", "-ss", at, "-i", video, "-frames:v", "1",
			"-vf", "scale=640:-2,format=yuvj420p", "-q:v", "3", tmp).CombinedOutput()
		cancel()
		if st, e := os.Stat(tmp); err == nil && e == nil && st.Size() > 0 {
			lastErr = nil
			break
		}
		lastErr = fmt.Errorf("ffmpeg -ss %s: %v %s", at, err, strings.TrimSpace(string(out)))
	}
	if lastErr != nil {
		return "", lastErr
	}
	b, err := os.ReadFile(tmp)
	if err != nil {
		return "", err
	}
	if os.WriteFile(jpg, b, 0o644) == nil {
		return jpg, nil
	}
	if err := os.WriteFile(cached, b, 0o644); err != nil {
		return "", err
	}
	return cached, nil
}
