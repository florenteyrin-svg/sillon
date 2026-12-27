package mix

import (
	"bytes"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
)

// Songs keeps what was learnt of each song by dj/sillon_song.py (beats, key, who sings when, and the start without its
// singer), so that a phone can mix any two of them by itself. It takes hours to make: it lives with Sillon's data, not
// in the cache, and is never cleaned by age.
type Songs struct{ Dir string }

// The largest files taken in: 60 s of FLAC is about 6 MB.
const (
	maxInfo  = 1 << 20
	maxIntro = 24 << 20
)

// Not the path: a song that is moved or renamed keeps what is known of it.
func (s *Songs) file(song Song, ext string) string {
	h := sha1.Sum([]byte(fmt.Sprintf("%d %d %.2f", song.Size, song.Mtime, song.Duration)))
	n := hex.EncodeToString(h[:10])
	return filepath.Join(s.Dir, n[:2], n+ext)
}

func (s *Songs) Info(song Song) string  { return s.file(song, ".json") }
func (s *Songs) Intro(song Song) string { return s.file(song, ".flac") }

func (s *Songs) Has(song Song) bool {
	_, err := os.Stat(s.Info(song))
	return err == nil
}

var ErrBadSong = errors.New("not the analysis of a song")

// SaveIntro comes first: a song counts as known once its info is there.
func (s *Songs) SaveIntro(song Song, r io.Reader) error {
	b, err := io.ReadAll(io.LimitReader(r, maxIntro+1))
	if err != nil {
		return err
	}
	if len(b) > maxIntro || !bytes.HasPrefix(b, []byte("fLaC")) {
		return ErrBadSong
	}
	return write(s.Intro(song), b)
}

func (s *Songs) SaveInfo(song Song, r io.Reader) error {
	b, err := io.ReadAll(io.LimitReader(r, maxInfo+1))
	if err != nil {
		return err
	}
	var v struct {
		V          int
		Intro      bool
		Start, End *struct{ First, Last *float64 }
	}
	if len(b) > maxInfo || json.Unmarshal(b, &v) != nil || v.V < 1 || v.Start == nil || v.End == nil || v.Start.First == nil || v.End.Last == nil {
		return ErrBadSong
	}
	if v.Intro {
		if _, err := os.Stat(s.Intro(song)); err != nil {
			return ErrBadSong
		}
	} else {
		os.Remove(s.Intro(song))
	}
	return write(s.Info(song), b)
}

func write(p string, b []byte) error {
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(p), "*.tmp")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, err = f.Write(b)
	if e := f.Close(); err == nil {
		err = e
	}
	if err != nil {
		return err
	}
	os.Chmod(f.Name(), 0o644)
	return os.Rename(f.Name(), p)
}
