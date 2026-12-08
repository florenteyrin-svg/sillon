package scanner

import (
	"encoding/json"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// The Dolby Atmos files stay out of the library (they would double the FLAC albums), but the Apple TV app
// plays them: AtmosIndex keeps them apart, as "Atmos versions" of the library's albums.

type AtmosTrack struct {
	ID       string  `json:"id"`
	Title    string  `json:"title"`
	Artist   string  `json:"artist"`
	TrackNo  int     `json:"track"`
	DiscNo   int     `json:"disc"`
	Duration float64 `json:"duration"`
	Codec    string  `json:"codec"`
	Channels int     `json:"channels"`

	path  string
	album *AtmosAlbum
}

type AtmosAlbum struct {
	ID        string        `json:"id"`
	LibraryID string        `json:"libraryId,omitempty"` // the same album in the library (FLAC...), if there
	Name      string        `json:"name"`
	Artist    string        `json:"artist"`
	Year      int           `json:"year"`
	SongCount int           `json:"songCount"`
	Duration  float64       `json:"duration"`
	Added     int64         `json:"added"` // newest file's time
	Songs     []*AtmosTrack `json:"songs,omitempty"`

	dir string
}

// atmosFile is what is remembered of one file between restarts.
type atmosFile struct {
	Rel         string
	Mtime, Size int64
	Title       string
	Artist      string
	Album       string
	AlbumArtist string
	TrackNo     int
	DiscNo      int
	Year        int
	Duration    float64
	Codec       string
	Channels    int
}

type AtmosIndex struct {
	root, cacheFile string
	db              *db.DB

	mu      sync.RWMutex
	files   map[string]*atmosFile
	albums  []*AtmosAlbum
	byID    map[string]*AtmosAlbum // atmos id and library id
	tracks  map[string]*AtmosTrack
	last    time.Time
	running atomic.Bool
}

func NewAtmosIndex(root, dataDir string, d *db.DB) *AtmosIndex {
	x := &AtmosIndex{root: root, cacheFile: filepath.Join(dataDir, "atmos.json"), db: d, files: map[string]*atmosFile{},
		byID: map[string]*AtmosAlbum{}, tracks: map[string]*AtmosTrack{}}
	if b, err := os.ReadFile(x.cacheFile); err == nil {
		var list []*atmosFile
		if json.Unmarshal(b, &list) == nil {
			for _, f := range list {
				x.files[f.Rel] = f
			}
		}
	}
	x.build()
	return x
}

// Run refreshes the index now and then every few minutes.
func (x *AtmosIndex) Run(stop <-chan struct{}) {
	x.Refresh()
	t := time.NewTicker(10 * time.Minute)
	defer t.Stop()
	for {
		select {
		case <-stop:
			return
		case <-t.C:
			x.Refresh()
		}
	}
}

// Kick refreshes in the background when the index is a few minutes old (an app opened the Atmos page).
func (x *AtmosIndex) Kick() {
	x.mu.RLock()
	old := time.Since(x.last) > 2*time.Minute
	x.mu.RUnlock()
	if old {
		go x.Refresh()
	}
}

func (x *AtmosIndex) Refresh() {
	if !x.running.CompareAndSwap(false, true) {
		return
	}
	defer x.running.Store(false)
	x.mu.RLock()
	known := x.files
	x.mu.RUnlock()
	files := map[string]*atmosFile{}
	read := 0
	filepath.WalkDir(x.root, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			if p != x.root && (strings.HasPrefix(d.Name(), ".") || hasIgnoreFile(p)) {
				return filepath.SkipDir
			}
			return nil
		}
		if !isAudio(p) {
			return nil
		}
		rel, err := filepath.Rel(x.root, p)
		if err != nil {
			return nil
		}
		rel = filepath.ToSlash(rel)
		if !InAtmosFolder(rel) {
			return nil
		}
		info, err := d.Info()
		if err != nil {
			return nil
		}
		if f, ok := known[rel]; ok && f.Mtime == info.ModTime().Unix() && f.Size == info.Size() {
			files[rel] = f
			return nil
		}
		t, err := readTrack(x.root, rel, info)
		if err != nil {
			log.Printf("atmos: %s: %v", rel, err)
			return nil
		}
		read++
		files[rel] = &atmosFile{Rel: rel, Mtime: t.Mtime, Size: t.Size, Title: t.Title, Artist: t.Artist, Album: t.Album,
			AlbumArtist: t.AlbumArtist, TrackNo: t.TrackNo, DiscNo: t.DiscNo, Year: t.Year, Duration: t.Duration,
			Codec: t.Codec, Channels: t.Channels}
		return nil
	})
	// A missing music folder (unmounted disk) must not empty the index
	if len(files) == 0 && len(known) > 0 {
		if _, err := os.Stat(x.root); err != nil {
			return
		}
	}
	x.mu.Lock()
	x.files = files
	x.mu.Unlock()
	x.build()
	if read > 0 || len(files) != len(known) {
		list := make([]*atmosFile, 0, len(files))
		for _, f := range files {
			list = append(list, f)
		}
		if b, err := json.Marshal(list); err == nil {
			os.WriteFile(x.cacheFile, b, 0o644)
		}
		x.mu.RLock()
		log.Printf("atmos: %d files, %d albums (%d read)", len(files), len(x.albums), read)
		x.mu.RUnlock()
	}
}

// Relink finds again each Atmos album's library version (the library changed).
func (x *AtmosIndex) Relink() { x.build() }

// build groups the files into albums and finds each one's library version.
func (x *AtmosIndex) build() {
	x.mu.RLock()
	files := x.files
	x.mu.RUnlock()

	libExact, libLoose := x.libraryAlbums()
	albums := map[string]*AtmosAlbum{}
	tracks := map[string]*AtmosTrack{}
	for _, f := range files {
		artist := f.AlbumArtist
		if artist == "" {
			artist = f.Artist
		}
		libID := db.ID("al-", artist, f.Album)
		al := albums[libID]
		if al == nil {
			al = &AtmosAlbum{ID: db.ID("at-", artist, f.Album), Name: f.Album, Artist: artist, dir: filepath.Dir(f.Rel)}
			if libExact[libID] {
				al.LibraryID = libID
			} else if id, ok := libLoose[looseKey(artist, f.Album)]; ok {
				al.LibraryID = id
			}
			albums[libID] = al
		}
		t := &AtmosTrack{ID: db.ExactID("at-", f.Rel), Title: f.Title, Artist: f.Artist, TrackNo: f.TrackNo, DiscNo: f.DiscNo,
			Duration: f.Duration, Codec: f.Codec, Channels: f.Channels, path: f.Rel, album: al}
		al.Songs = append(al.Songs, t)
		al.SongCount++
		al.Duration += f.Duration
		if f.Year > al.Year {
			al.Year = f.Year
		}
		if f.Mtime > al.Added {
			al.Added = f.Mtime
		}
		tracks[t.ID] = t
	}
	list := make([]*AtmosAlbum, 0, len(albums))
	byID := map[string]*AtmosAlbum{}
	for _, al := range albums {
		sort.Slice(al.Songs, func(i, j int) bool {
			a, b := al.Songs[i], al.Songs[j]
			if a.DiscNo != b.DiscNo {
				return a.DiscNo < b.DiscNo
			}
			if a.TrackNo != b.TrackNo {
				return a.TrackNo < b.TrackNo
			}
			return a.Title < b.Title
		})
		list = append(list, al)
		byID[al.ID] = al
		if al.LibraryID != "" {
			byID[al.LibraryID] = al
		}
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Added > list[j].Added })
	x.mu.Lock()
	x.albums, x.byID, x.tracks, x.last = list, byID, tracks, time.Now()
	x.mu.Unlock()
}

// libraryAlbums: every album id of the library, and a looser key (name without "(Deluxe Version)"...).
func (x *AtmosIndex) libraryAlbums() (map[string]bool, map[string]string) {
	exact, loose := map[string]bool{}, map[string]string{}
	if x.db == nil {
		return exact, loose
	}
	rows, err := x.db.Query(`SELECT id, name, artist FROM albums`)
	if err != nil {
		return exact, loose
	}
	defer rows.Close()
	for rows.Next() {
		var id, name, artist string
		if rows.Scan(&id, &name, &artist) == nil {
			exact[id] = true
			if _, ok := loose[looseKey(artist, name)]; !ok {
				loose[looseKey(artist, name)] = id
			}
		}
	}
	return exact, loose
}

// looseKey: "...Baby One More Time (Deluxe Version)" and "...Baby One More Time" are the same album.
func looseKey(artist, album string) string {
	a := strings.ToLower(strings.TrimSpace(album))
	for {
		a = strings.TrimSpace(a)
		trimmed := a
		for _, suf := range []string{" - single", " - ep"} {
			trimmed = strings.TrimSuffix(trimmed, suf)
		}
		if n := len(trimmed); n > 0 && (trimmed[n-1] == ')' || trimmed[n-1] == ']') {
			open := strings.LastIndexAny(trimmed, "([")
			if open > 0 {
				trimmed = trimmed[:open]
			}
		}
		if trimmed == a {
			break
		}
		a = trimmed
	}
	keep := func(s string) string {
		var b strings.Builder
		for _, r := range strings.ToLower(s) {
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				b.WriteRune(r)
			}
		}
		return b.String()
	}
	return keep(artist) + "\x00" + keep(a)
}

// Indexing: the folder is being read (the first time, every Atmos file is opened).
func (x *AtmosIndex) Indexing() bool { return x.running.Load() }

func (x *AtmosIndex) Albums() []*AtmosAlbum {
	x.mu.RLock()
	defer x.mu.RUnlock()
	out := make([]*AtmosAlbum, len(x.albums))
	for i, al := range x.albums {
		c := *al
		c.Songs = nil
		out[i] = &c
	}
	return out
}

// Album finds an album by its Atmos id or by the id of its library version.
func (x *AtmosIndex) Album(id string) *AtmosAlbum {
	x.mu.RLock()
	defer x.mu.RUnlock()
	return x.byID[id]
}

// Track returns a song and its file (relative to the music folder).
func (x *AtmosIndex) Track(id string) (*AtmosTrack, string) {
	x.mu.RLock()
	defer x.mu.RUnlock()
	t := x.tracks[id]
	if t == nil {
		return nil, ""
	}
	return t, t.path
}

// Dir is the folder of an album's files (for its cover).
func (al *AtmosAlbum) Dir() string { return al.dir }

// FirstFile is one of the album's files (its picture is the cover when the folder has none).
func (al *AtmosAlbum) FirstFile() string {
	if len(al.Songs) == 0 {
		return ""
	}
	return al.Songs[0].path
}
