package scanner

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
	"github.com/florenteyrin-svg/sillon/server/internal/events"
)

type lib struct {
	t    *testing.T
	root string
	d    *db.DB
	s    *Scanner
	u    int64
	pl   string
}

func newLib(t *testing.T) *lib {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg not installed")
	}
	d, err := db.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { d.Close() })
	if _, err := d.EnsureAdmin("a", "b"); err != nil {
		t.Fatal(err)
	}
	us, _ := d.Users()
	root := t.TempDir()
	return &lib{t: t, root: root, d: d, s: New(root, d, events.NewHub()), u: us[0].ID}
}
func (l *lib) ff(args ...string) {
	if out, err := exec.Command("ffmpeg", append([]string{"-v", "error", "-y"}, args...)...).CombinedOutput(); err != nil {
		l.t.Fatalf("%v %s", err, out)
	}
}
func (l *lib) p(rel string) string { return filepath.Join(l.root, rel) }
func (l *lib) flac(rel, title string, no int) {
	os.MkdirAll(filepath.Dir(l.p(rel)), 0o755)
	l.ff("-f", "lavfi", "-i", "sine=d=2", "-metadata", "title="+title, "-metadata", "artist=Zao", "-metadata", "album=Soleil", "-metadata", fmt.Sprintf("track=%d", no), l.p(rel))
}
func (l *lib) mv(a, b string) {
	os.MkdirAll(filepath.Dir(l.p(b)), 0o755)
	if err := os.Rename(l.p(a), l.p(b)); err != nil {
		l.t.Fatal(err)
	}
}
func (l *lib) scan() {
	if err := l.s.Scan(); err != nil {
		l.t.Fatal(err)
	}
}
func (l *lib) id(rel string) string {
	ts, err := l.d.QueryTracks(`WHERE t.path = ?`, rel)
	if err != nil || len(ts) != 1 {
		l.t.Fatalf("%s: %d tracks, %v", rel, len(ts), err)
	}
	return ts[0].ID
}

// like uses a song in every way that keeps its id.
func (l *lib) like(id string) {
	l.d.Star(l.u, []string{id})
	l.d.RecordPlay(l.u, id, time.Now())
	pl, err := l.d.CreatePlaylist(l.u, "P", "")
	if err != nil {
		l.t.Fatal(err)
	}
	l.pl = pl.ID
	l.d.SetPlaylistTracks(pl.ID, []string{id})
	l.d.SavePlayQueue(l.u, db.PlayQueue{TrackIDs: []string{id}, Current: id})
}

// check: the song now at rel is still the one liked.
func (l *lib) check(rel, id string, plays int) {
	l.t.Helper()
	if got := l.id(rel); got != id {
		l.t.Fatalf("%s: id %s, want %s", rel, got, id)
	}
	ts, _ := l.d.PlaylistTracks(l.pl)
	st, _ := l.d.QueryTracks(`JOIN stars s ON s.item_id = t.id`)
	pc, _ := l.d.Plays(l.u)
	q, _ := l.d.PlayQueue(l.u)
	if len(ts) != 1 || ts[0].Path != rel || len(st) != 1 || st[0].Path != rel || pc[id] != plays || q == nil || q.Current != id {
		l.t.Fatalf("%s: playlist %d, stars %d, plays %v, queue %+v", rel, len(ts), len(st), pc, q)
	}
}

func TestSortedFoldersKeepUserData(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/Zao - Soleil/01.flac", "Un", 1)
	l.flac("Mes FLAC/Zao - Soleil/02.flac", "Deux", 2)
	l.scan()
	id := l.id("Mes FLAC/Zao - Soleil/01.flac")
	l.like(id)
	l.d.Exec(`UPDATE tracks SET created_at = 1000`)

	l.mv("Mes FLAC/Zao - Soleil", "Mes FLAC/Albums/Zao - Soleil")
	l.scan()
	l.check("Mes FLAC/Albums/Zao - Soleil/01.flac", id, 1)
	if ts, _ := l.d.QueryTracks(`WHERE t.created_at = 1000`); len(ts) != 2 {
		t.Fatalf("%d songs kept their date, want 2", len(ts))
	}

	// Turned into an MP3 and put aside elsewhere; seen by the watcher, the new file first
	mp3 := "Mes MP3/Albums/Zao - Soleil/01.mp3"
	os.MkdirAll(filepath.Dir(l.p(mp3)), 0o755)
	l.ff("-i", l.p("Mes FLAC/Albums/Zao - Soleil/01.flac"), "-b:a", "320k", l.p(mp3))
	l.s.UpdatePaths([]string{l.p(mp3)})
	l.d.RecordPlay(l.u, l.id(mp3), time.Now()) // played before the FLAC is gone
	os.Remove(l.p("Mes FLAC/Albums/Zao - Soleil/01.flac"))
	l.s.UpdatePaths([]string{l.p("Mes FLAC/Albums/Zao - Soleil/01.flac")})
	l.check(mp3, id, 2)

	// Read again: the id stays
	later := time.Now().Add(time.Hour)
	os.Chtimes(l.p(mp3), later, later)
	l.scan()
	l.check(mp3, id, 2)

	// "Annuler": back at the very first place, copied first
	l.flac("Mes FLAC/Zao - Soleil/01.flac", "Un", 1)
	l.scan()
	l.check(mp3, id, 2)
	os.Remove(l.p(mp3))
	l.scan()
	l.check("Mes FLAC/Zao - Soleil/01.flac", id, 2)
}

func TestMovesWatchedOldPlaceFirst(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/Zao - Soleil/01.flac", "Un", 1)
	l.scan()
	id := l.id("Mes FLAC/Zao - Soleil/01.flac")
	l.like(id)
	l.mv("Mes FLAC/Zao - Soleil", "Mes FLAC/Singles/Zao - Soleil")
	l.s.UpdatePaths([]string{l.p("Mes FLAC/Zao - Soleil")})
	l.s.UpdatePaths([]string{l.p("Mes FLAC/Singles")})
	l.check("Mes FLAC/Singles/Zao - Soleil/01.flac", id, 1)
}

// With other tags in the new file, only the list can tell.
func TestMovesList(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/a/01.flac", "Un", 1)
	l.scan()
	id := l.id("Mes FLAC/a/01.flac")
	l.like(id)
	l.flac("Mes FLAC/Compilations/b/07.flac", "Un (Radio Edit)", 7)
	os.Remove(l.p("Mes FLAC/a/01.flac"))
	os.MkdirAll(l.p(".sillon"), 0o755)
	os.WriteFile(l.p(MovesFile), []byte("\ufeff{\"from\":\"Mes FLAC\\\\a\\\\01.flac\",\"to\":\"tmp/01.flac\"}\r\nnot json\n{\"from\":\"tmp/01.flac\",\"to\":\"Mes FLAC/Compilations/b/07.flac\"}\n"), 0o644)
	l.scan()
	l.check("Mes FLAC/Compilations/b/07.flac", id, 1)
}

// The list goes into the database: nothing stays in the music folder, and the moves still count afterwards.
func TestMovesListIsTaken(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/a/01.flac", "Un", 1)
	l.scan()
	id := l.id("Mes FLAC/a/01.flac")
	l.like(id)
	os.MkdirAll(l.p(".sillon"), 0o755)
	write := func(line string, age time.Duration) {
		f, _ := os.OpenFile(l.p(MovesFile), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o644)
		f.WriteString(line + "\n")
		f.Close()
		at := time.Now().Add(-age)
		os.Chtimes(l.p(MovesFile), at, at)
	}
	write(`{"from":"Mes FLAC/a/01.flac","to":"Mes FLAC/b/07.flac"}`, 0)
	l.s.takeMoves()
	if _, err := os.Stat(l.p(MovesFile)); err != nil {
		t.Fatal("taken while being written")
	}
	write(`{"from":"Mes FLAC/x/01.flac","to":"Mes FLAC/y/01.flac"}`, time.Minute)
	l.s.takeMoves()
	if _, err := os.Stat(l.p(".sillon")); err == nil {
		t.Fatal(".sillon stays")
	}
	// The song moves after the list was taken, with other tags: only the list can tell
	os.Remove(l.p("Mes FLAC/a/01.flac"))
	l.flac("Mes FLAC/b/07.flac", "Un (Radio Edit)", 7)
	l.scan()
	l.check("Mes FLAC/b/07.flac", id, 1)
	// Something else in the folder is left alone
	os.MkdirAll(l.p(".sillon"), 0o755)
	os.WriteFile(l.p(".sillon/autre"), nil, 0o644)
	write(`{"from":"a","to":"b"}`, time.Minute)
	l.scan()
	if _, err := os.Stat(l.p(".sillon/autre")); err != nil {
		t.Fatal("other file removed")
	}
	if _, err := os.Stat(l.p(MovesFile)); err == nil {
		t.Fatal("list not taken by the scan")
	}
}

// A duplicate that was there long before, or another song, must not take the place of a deleted one.
func TestDeletedSongIsNotReplaced(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/a/01.flac", "Un", 1)
	l.flac("Mes FLAC/b/01.flac", "Un", 1)
	l.flac("Mes FLAC/a/02.flac", "Deux", 2)
	l.scan()
	l.d.Exec(`UPDATE tracks SET created_at = 1000`)
	dup, two := l.id("Mes FLAC/b/01.flac"), l.id("Mes FLAC/a/02.flac")
	os.Remove(l.p("Mes FLAC/a/01.flac"))
	l.scan()
	if l.id("Mes FLAC/b/01.flac") != dup || l.id("Mes FLAC/a/02.flac") != two {
		t.Fatal("ids changed")
	}
}

// A folder with accents that moves must not stay at its old place too.
func TestAccentedFolderMoves(t *testing.T) {
	l := newLib(t)
	l.flac("Mes FLAC/Zao - Soleil liés/01.flac", "Un", 1)
	l.flac("Mes FLAC/Zao - Soleil liés 2/01.flac", "Deux", 1)
	l.scan()
	id := l.id("Mes FLAC/Zao - Soleil liés/01.flac")
	l.like(id)
	l.mv("Mes FLAC/Zao - Soleil liés", "Mes FLAC/Albums/Zao - Soleil liés")
	l.s.UpdatePaths([]string{l.p("Mes FLAC/Zao - Soleil liés"), l.p("Mes FLAC/Albums")})
	l.check("Mes FLAC/Albums/Zao - Soleil liés/01.flac", id, 1)
	if ts, _ := l.d.QueryTracks(``); len(ts) != 2 {
		t.Fatalf("%d songs, want 2", len(ts))
	}
}
