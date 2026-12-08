package api

import (
	"bytes"
	"image"
	"image/jpeg"
	"net/http"
	"os"
	"path/filepath"
	"strconv"

	"github.com/dhowden/tag"
	"golang.org/x/image/draw"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// Dolby Atmos versions of albums, for the Apple TV app (the other apps leave them out).

func (a *API) atmosAlbums(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Atmos == nil {
		writeJSON(w, map[string]any{"albums": []any{}})
		return
	}
	a.Atmos.Kick()
	writeJSON(w, map[string]any{"albums": a.Atmos.Albums(), "indexing": a.Atmos.Indexing()})
}

func (a *API) atmosAlbum(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Atmos == nil {
		jsonError(w, http.StatusNotFound, "Pas de version Dolby Atmos")
		return
	}
	al := a.Atmos.Album(r.PathValue("id"))
	if al == nil {
		jsonError(w, http.StatusNotFound, "Pas de version Dolby Atmos")
		return
	}
	writeJSON(w, map[string]any{"album": al})
}

// atmosStream sends the file as it is (seeking included): the Apple TV plays Dolby Digital Plus Atmos itself.
func (a *API) atmosStream(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Atmos == nil {
		http.NotFound(w, r)
		return
	}
	t, rel := a.Atmos.Track(r.PathValue("id"))
	if t == nil {
		http.NotFound(w, r)
		return
	}
	switch filepath.Ext(rel) {
	case ".m4a", ".mp4", ".m4b":
		w.Header().Set("Content-Type", "audio/mp4")
	case ".ec3", ".eac3":
		w.Header().Set("Content-Type", "audio/eac3")
	}
	http.ServeFile(w, r, filepath.Join(a.Subsonic.MusicDir, filepath.FromSlash(rel)))
}

// atmosCover: the library version's cover, else the picture in the Atmos folder or file.
func (a *API) atmosCover(w http.ResponseWriter, r *http.Request, u *db.User) {
	if a.Atmos == nil {
		http.NotFound(w, r)
		return
	}
	al := a.Atmos.Album(r.PathValue("id"))
	if al == nil {
		http.NotFound(w, r)
		return
	}
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	if size <= 0 || size > 1500 {
		size = 600
	}
	w.Header().Set("Cache-Control", "max-age=86400")
	if al.LibraryID != "" {
		if b, ct, err := a.Subsonic.Covers.Get(al.LibraryID, size); err == nil {
			w.Header().Set("Content-Type", ct)
			w.Write(b)
			return
		}
	}
	dir := filepath.Join(a.Subsonic.MusicDir, filepath.FromSlash(al.Dir()))
	var orig []byte
	for _, name := range []string{"cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png", "Cover.jpg", "Folder.jpg"} {
		if b, err := os.ReadFile(filepath.Join(dir, name)); err == nil {
			orig = b
			break
		}
	}
	if orig == nil && al.FirstFile() != "" {
		if f, err := os.Open(filepath.Join(a.Subsonic.MusicDir, filepath.FromSlash(al.FirstFile()))); err == nil {
			if m, err := tag.ReadFrom(f); err == nil && m.Picture() != nil {
				orig = m.Picture().Data
			}
			f.Close()
		}
	}
	if orig == nil {
		http.NotFound(w, r)
		return
	}
	if img, _, err := image.Decode(bytes.NewReader(orig)); err == nil {
		b := img.Bounds()
		if b.Dx() > size || b.Dy() > size {
			wd, ht := size, size
			if b.Dx() > b.Dy() {
				ht = size * b.Dy() / b.Dx()
			} else {
				wd = size * b.Dx() / b.Dy()
			}
			dst := image.NewRGBA(image.Rect(0, 0, wd, ht))
			draw.CatmullRom.Scale(dst, dst.Bounds(), img, b, draw.Over, nil)
			var out bytes.Buffer
			if jpeg.Encode(&out, dst, &jpeg.Options{Quality: 88}) == nil {
				w.Header().Set("Content-Type", "image/jpeg")
				w.Write(out.Bytes())
				return
			}
		}
	}
	w.Header().Set("Content-Type", http.DetectContentType(orig))
	w.Write(orig)
}
