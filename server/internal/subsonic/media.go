package subsonic

import (
	"bytes"
	"fmt"
	"image"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/dhowden/tag"
	"golang.org/x/image/draw"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

func (s *Server) trackFile(id string) (*db.Track, string, *apiError) {
	t, err := s.DB.TrackByID(id)
	if err != nil {
		return nil, "", errGeneric(err)
	}
	if t == nil {
		return nil, "", errNotFound("Song")
	}
	return t, filepath.Join(s.MusicDir, filepath.FromSlash(t.Path)), nil
}

// stream sends the original file (with seeking support). A conversion happens only when the client asks
// for another format or a lower bit rate than the file's.
func (s *Server) stream(w http.ResponseWriter, r *http.Request, u *db.User) *apiError {
	t, full, e := s.trackFile(r.Form.Get("id"))
	if e != nil {
		return e
	}
	format := strings.ToLower(r.Form.Get("format"))
	maxBR := intParam(r, "maxBitRate", 0)
	offset := intParam(r, "timeOffset", 0)
	if format == "raw" || format == t.Suffix {
		format = ""
	}
	if format == "" && (maxBR == 0 || maxBR >= t.Bitrate) && offset == 0 {
		w.Header().Set("Content-Type", contentTypes[t.Suffix])
		http.ServeFile(w, r, full)
		return nil
	}
	if format == "" {
		format = "opus"
	}
	if maxBR == 0 || maxBR > 320 {
		maxBR = 320
	}
	if format == "wav" { // uncompressed, same bits as the file (for players that refuse a file's own format)
		switch {
		case t.BitDepth > 24:
			format = "wav32"
		case t.BitDepth > 16:
			format = "wav24"
		}
	}
	transcode(w, r, full, format, maxBR, offset)
	return nil
}

// ServeTrack sends a library file as it is.
func (s *Server) ServeTrack(w http.ResponseWriter, r *http.Request, t *db.Track) {
	w.Header().Set("Content-Type", contentTypes[t.Suffix])
	http.ServeFile(w, r, filepath.Join(s.MusicDir, filepath.FromSlash(t.Path)))
}

func transcode(w http.ResponseWriter, r *http.Request, full, format string, kbps, offset int) {
	args := []string{"-v", "error"}
	if offset > 0 {
		args = append(args, "-ss", strconv.Itoa(offset))
	}
	args = append(args, "-i", full, "-map", "0:a:0", "-vn")
	switch format {
	case "mp3":
		w.Header().Set("Content-Type", "audio/mpeg")
		args = append(args, "-c:a", "libmp3lame", "-b:a", fmt.Sprintf("%dk", kbps), "-f", "mp3", "pipe:1")
	case "aac", "m4a":
		w.Header().Set("Content-Type", "audio/aac")
		args = append(args, "-c:a", "aac", "-b:a", fmt.Sprintf("%dk", kbps), "-f", "adts", "pipe:1")
	case "wav", "wav24", "wav32":
		w.Header().Set("Content-Type", "audio/wav")
		codec := map[string]string{"wav": "pcm_s16le", "wav24": "pcm_s24le", "wav32": "pcm_s32le"}[format]
		args = append(args, "-c:a", codec, "-f", "wav", "pipe:1")
	case "flac":
		w.Header().Set("Content-Type", "audio/flac")
		args = append(args, "-c:a", "flac", "-f", "flac", "pipe:1")
	default:
		w.Header().Set("Content-Type", "audio/ogg")
		if kbps > 256 {
			kbps = 256
		}
		args = append(args, "-c:a", "libopus", "-b:a", fmt.Sprintf("%dk", kbps), "-f", "ogg", "pipe:1")
	}
	cmd := exec.CommandContext(r.Context(), "ffmpeg", args...)
	cmd.Stdout = w
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil && r.Context().Err() == nil {
		log.Printf("transcode %s: %v %s", full, err, stderr.String())
	}
}

func (s *Server) download(w http.ResponseWriter, r *http.Request, u *db.User) *apiError {
	t, full, e := s.trackFile(r.Form.Get("id"))
	if e != nil {
		return e
	}
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename=%q`, filepath.Base(t.Path)))
	http.ServeFile(w, r, full)
	return nil
}

// ---- covers ----

// Covers finds album art (folder image, else the picture inside the file) and keeps resized copies.
type Covers struct {
	DB       *db.DB
	MusicDir string
	CacheDir string
	mu       sync.Mutex

	animMu sync.Mutex
	anim   map[string]animEntry // album folder -> animated cover found, checked at

	dirsMu   sync.Mutex
	dirs     map[string][]string // album id -> every folder holding its songs
	dirsAt   time.Time
	sibling  map[string]siblingEntry // album id -> animated cover found in a neighbouring folder
	byName   map[string][]string     // album name -> folders holding an animated cover
	byNameAt time.Time
}

// albumDirs lists every folder holding an album's songs (an album can be spread over several folders, e.g.
// songs downloaded one by one). Rebuilt every 2 minutes from the tracks, in a few ms.
func (c *Covers) albumDirs(id string) []string {
	c.dirsMu.Lock()
	defer c.dirsMu.Unlock()
	if c.dirs == nil || time.Since(c.dirsAt) > 2*time.Minute {
		m := map[string][]string{}
		if rows, err := c.DB.Query(`SELECT album_id, path FROM tracks`); err == nil {
			seen := map[string]bool{}
			for rows.Next() {
				var aid, p string
				rows.Scan(&aid, &p)
				d := path.Dir(p)
				if k := aid + "|" + d; !seen[k] {
					seen[k] = true
					m[aid] = append(m[aid], d)
				}
			}
			rows.Close()
		}
		c.dirs, c.dirsAt = m, time.Now()
	}
	return c.dirs[id]
}

// AnimatedAlbumDir gives the folder (relative) holding an album's animated cover, looking in every folder
// of its songs.
func (c *Covers) AnimatedAlbumDir(id string) (string, bool) {
	dirs := c.albumDirs(id)
	for _, d := range dirs {
		if c.Animated(d) {
			return d, true
		}
	}
	// Songs downloaded one by one land in "<their artist> - <album>" folders while the album's animated cover
	// is in "<album artist> - <album>" next to them: same album name, in the same parent folder
	c.dirsMu.Lock()
	e, ok := c.sibling[id]
	c.dirsMu.Unlock()
	if ok && time.Since(e.at) < 10*time.Minute {
		return e.dir, e.dir != ""
	}
	found := ""
search:
	for _, d := range dirs {
		parent, base := path.Dir(d), path.Base(d)
		i := strings.Index(base, " - ")
		if i < 0 {
			continue
		}
		suffix := base[i:]
		entries, err := os.ReadDir(filepath.Join(c.MusicDir, filepath.FromSlash(parent)))
		if err != nil {
			continue
		}
		for _, en := range entries {
			if en.IsDir() && en.Name() != base && strings.HasSuffix(en.Name(), suffix) {
				if cand := path.Join(parent, en.Name()); c.Animated(cand) {
					found = cand
					break search
				}
			}
		}
	}
	// Songs from a playlist download sit in the playlist's folder: the album's animated cover is found by the
	// album's name among the "<artist> - <album>" folders of the whole library (only when one folder matches)
	if found == "" {
		var name string
		c.DB.QueryRow(`SELECT name FROM albums WHERE id = ?`, id).Scan(&name)
		if byName := c.animatedByName(); name != "" {
			if list := byName[albumKey(name)]; len(list) == 1 {
				found = list[0]
			}
		}
	}
	c.dirsMu.Lock()
	if c.sibling == nil {
		c.sibling = map[string]siblingEntry{}
	}
	c.sibling[id] = siblingEntry{found, time.Now()}
	c.dirsMu.Unlock()
	return found, found != ""
}

// albumKey reduces an album name to compare it with a folder name (where ":" and the like became "_").
func albumKey(name string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(name) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// animatedByName indexes the folders holding an animated cover by their album name (the part after
// "<artist> - "), two levels down the music folder. Rebuilt every 10 minutes.
func (c *Covers) animatedByName() map[string][]string {
	c.dirsMu.Lock()
	defer c.dirsMu.Unlock()
	if c.byName != nil && time.Since(c.byNameAt) < 10*time.Minute {
		return c.byName
	}
	m := map[string][]string{}
	var walk func(rel string, depth int)
	walk = func(rel string, depth int) {
		entries, err := os.ReadDir(filepath.Join(c.MusicDir, filepath.FromSlash(rel)))
		if err != nil {
			return
		}
		for _, e := range entries {
			if !e.IsDir() || strings.HasPrefix(e.Name(), ".") {
				continue
			}
			sub := path.Join(rel, e.Name())
			if _, err := os.Stat(filepath.Join(c.MusicDir, filepath.FromSlash(sub), filepath.FromSlash(AnimatedFile))); err == nil {
				album := e.Name()
				if i := strings.Index(album, " - "); i >= 0 {
					album = album[i+3:]
				}
				k := albumKey(album)
				m[k] = append(m[k], sub)
			} else if depth > 1 {
				walk(sub, depth-1)
			}
		}
	}
	walk("", 2)
	c.byName, c.byNameAt = m, time.Now()
	return m
}

type siblingEntry struct {
	dir string
	at  time.Time
}

// AlbumDirs lists the folders of an album's songs (for the logs).
func (c *Covers) AlbumDirs(id string) []string { return c.albumDirs(id) }

type animEntry struct {
	ok bool
	at time.Time
}

// AnimatedFile is where à la carte saves an album's animated cover (silent looping H.264 video).
const AnimatedFile = "cover/animated.mp4"

// Animated tells whether the album folder (relative to the music folder) has an animated cover.
// Answers are kept 2 minutes, so long lists do not hit the disk for every song.
func (c *Covers) Animated(dirRel string) bool {
	c.animMu.Lock()
	defer c.animMu.Unlock()
	if c.anim == nil {
		c.anim = map[string]animEntry{}
	}
	if e, ok := c.anim[dirRel]; ok && time.Since(e.at) < 2*time.Minute {
		return e.ok
	}
	_, err := os.Stat(filepath.Join(c.MusicDir, filepath.FromSlash(dirRel), filepath.FromSlash(AnimatedFile)))
	c.anim[dirRel] = animEntry{err == nil, time.Now()}
	return err == nil
}

// AnimatedPath returns the animated cover file of an album or song id, if there is one.
func (c *Covers) AnimatedPath(id string) (string, bool) {
	var dir string
	switch {
	case strings.HasPrefix(id, "al-"):
		dir, _ = c.AnimatedAlbumDir(id)
	case strings.HasPrefix(id, "tr-"):
		var p, albumID string
		if c.DB.QueryRow(`SELECT path, album_id FROM tracks WHERE id = ?`, id).Scan(&p, &albumID) == nil {
			dir = path.Dir(p)
			if !c.Animated(dir) {
				if d, ok := c.AnimatedAlbumDir(albumID); ok {
					dir = d
				}
			}
		}
	}
	if dir == "" {
		return "", false
	}
	full := filepath.Join(c.MusicDir, filepath.FromSlash(dir), filepath.FromSlash(AnimatedFile))
	if _, err := os.Stat(full); err != nil {
		return "", false
	}
	return full, true
}

var folderImages = []string{"cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.jpeg", "folder.png",
	"front.jpg", "front.jpeg", "front.png", "album.jpg", "album.png", "artwork.jpg"}

// albumFor finds the album whose cover stands for any id (song, album, artist, playlist).
func (c *Covers) albumFor(id string) string {
	switch {
	case strings.HasPrefix(id, "al-"):
		return id
	case strings.HasPrefix(id, "tr-"):
		var a string
		c.DB.QueryRow(`SELECT album_id FROM tracks WHERE id = ?`, id).Scan(&a)
		return a
	case strings.HasPrefix(id, "ar-"):
		var a string
		c.DB.QueryRow(`SELECT id FROM albums WHERE artist_id = ? ORDER BY year DESC LIMIT 1`, id).Scan(&a)
		return a
	case id == MostPlayedID: // the song played most
		var a string
		c.DB.QueryRow(`SELECT t.album_id FROM plays pl JOIN tracks t ON t.id = pl.track_id
			ORDER BY pl.count + pl.imported DESC LIMIT 1`).Scan(&a)
		return a
	case id == FavoritesID: // the song marked last
		var a string
		c.DB.QueryRow(`SELECT t.album_id FROM stars st JOIN tracks t ON t.id = st.item_id ORDER BY st.created_at DESC LIMIT 1`).Scan(&a)
		return a
	case strings.HasPrefix(id, "pl-"):
		var a string
		c.DB.QueryRow(`SELECT t.album_id FROM playlist_tracks pt JOIN tracks t ON t.id = pt.track_id
			WHERE pt.playlist_id = ? ORDER BY pt.pos LIMIT 1`, id).Scan(&a)
		return a
	}
	return ""
}

// original returns the cover image bytes of an album.
func (c *Covers) original(albumID string) ([]byte, error) {
	var dir, trackID string
	if err := c.DB.QueryRow(`SELECT dir, cover_track_id FROM albums WHERE id = ?`, albumID).Scan(&dir, &trackID); err != nil {
		return nil, err
	}
	folder := filepath.Join(c.MusicDir, filepath.FromSlash(dir))
	if entries, err := os.ReadDir(folder); err == nil {
		names := map[string]string{}
		for _, e := range entries {
			names[strings.ToLower(e.Name())] = e.Name()
		}
		for _, want := range folderImages {
			if real, ok := names[want]; ok {
				return os.ReadFile(filepath.Join(folder, real))
			}
		}
	}
	var p string
	if err := c.DB.QueryRow(`SELECT path FROM tracks WHERE id = ?`, trackID).Scan(&p); err != nil {
		return nil, err
	}
	f, err := os.Open(filepath.Join(c.MusicDir, filepath.FromSlash(p)))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	m, err := tag.ReadFrom(f)
	if err != nil {
		return nil, err
	}
	if pic := m.Picture(); pic != nil && len(pic.Data) > 0 {
		return pic.Data, nil
	}
	return nil, os.ErrNotExist
}

// Get returns a JPEG (or the original image when size is 0) for the id.
func (c *Covers) Get(id string, size int) ([]byte, string, error) {
	albumID := c.albumFor(id)
	if albumID == "" {
		return nil, "", os.ErrNotExist
	}
	if size > 0 {
		size = clamp(size, 32, 1500)
		cached := filepath.Join(c.CacheDir, fmt.Sprintf("%s-%d.jpg", albumID, size))
		if b, err := os.ReadFile(cached); err == nil {
			return b, "image/jpeg", nil
		}
	}
	orig, err := c.original(albumID)
	if err != nil {
		return nil, "", err
	}
	if size == 0 {
		return orig, http.DetectContentType(orig), nil
	}
	img, _, err := image.Decode(bytes.NewReader(orig))
	if err != nil {
		return orig, http.DetectContentType(orig), nil
	}
	b := img.Bounds()
	if b.Dx() > size || b.Dy() > size {
		w, h := size, size
		if b.Dx() > b.Dy() {
			h = size * b.Dy() / b.Dx()
		} else {
			w = size * b.Dx() / b.Dy()
		}
		dst := image.NewRGBA(image.Rect(0, 0, w, h))
		draw.CatmullRom.Scale(dst, dst.Bounds(), img, b, draw.Over, nil)
		img = dst
	}
	var out bytes.Buffer
	if err := jpeg.Encode(&out, img, &jpeg.Options{Quality: 88}); err != nil {
		return nil, "", err
	}
	c.mu.Lock()
	os.MkdirAll(c.CacheDir, 0o755)
	os.WriteFile(filepath.Join(c.CacheDir, fmt.Sprintf("%s-%d.jpg", albumID, size)), out.Bytes(), 0o644)
	c.mu.Unlock()
	return out.Bytes(), "image/jpeg", nil
}

// ClearAlbum drops the resized copies of an album (its cover may have changed).
func (c *Covers) ClearAlbum(albumID string) {
	matches, _ := filepath.Glob(filepath.Join(c.CacheDir, albumID+"-*.jpg"))
	for _, m := range matches {
		os.Remove(m)
	}
}

func (s *Server) getCoverArt(w http.ResponseWriter, r *http.Request, u *db.User) *apiError {
	b, ct, err := s.Covers.Get(r.Form.Get("id"), intParam(r, "size", 0))
	if err != nil {
		return errNotFound("Cover art")
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "public, max-age=86400")
	w.Write(b)
	return nil
}
