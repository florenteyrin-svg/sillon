package mix

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func tone(t *testing.T, path, freq, seconds string) {
	t.Helper()
	if out, err := exec.Command("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=f="+freq+":d="+seconds+":r=48000",
		"-ac", "2", "-c:a", "flac", "-f", "flac", path).CombinedOutput(); err != nil {
		t.Fatalf("ffmpeg: %v %s", err, out)
	}
}

// A song of the mix is its transition, then the song from bIn to aOut, to the millisecond.
func TestSegment(t *testing.T) {
	if _, err := exec.LookPath("ffprobe"); err != nil {
		t.Skip("no ffmpeg")
	}
	dir := t.TempDir()
	m := &Mixer{MusicDir: dir, Dir: dir, MaxBytes: 1 << 30, jobs: map[string]*job{}, work: make(chan struct{}, 1), glue: make(chan struct{}, 1)}
	tone(t, filepath.Join(dir, "song.flac"), "440", "60")
	tone(t, filepath.Join(dir, "mx-a.flac"), "220", "8")
	s := Song{Path: "song.flac", Size: 1, Duration: 60}
	prev, next := &Transition{Key: "mx-a", BIn: 10.5, Length: 8}, &Transition{Key: "mx-b", AOut: 50.25}
	for _, c := range []struct {
		prev, next *Transition
		want       float64
		rate       int
	}{{prev, next, 8 + 50.25 - 10.5, 0}, {nil, next, 50.25, 44100}, {prev, nil, 8 + 49.5, 12345}, {prev, nil, 8 + 49.5, 96000}} {
		p, err := m.Segment(s, c.prev, c.next, c.rate, time.Minute)
		if err != nil {
			t.Fatal(err)
		}
		out, _ := exec.Command("ffprobe", "-v", "error", "-show_entries", "format=duration:stream=sample_rate", "-of", "csv=p=0", p).Output()
		f := strings.Fields(string(out))
		got, _ := strconv.ParseFloat(f[len(f)-1], 64)
		rate := "44100"
		if c.rate == 96000 {
			rate = "96000"
		}
		if f[0] != rate || got < c.want-0.002 || got > c.want+0.002 {
			t.Errorf("got %v, want %s Hz and %.3f s", f, rate, c.want)
		}
	}
	if _, err := m.Segment(s, &Transition{BIn: 48}, next, 0, time.Minute); err == nil {
		t.Error("a song left before it is entered must be refused")
	}
}

// A transition that fails is not tried again at once, and never blocks.
func TestTransitionFails(t *testing.T) {
	dir := t.TempDir()
	runs := filepath.Join(dir, "runs")
	bin := filepath.Join(dir, "bin")
	os.Mkdir(bin, 0o755)
	os.WriteFile(filepath.Join(bin, "python3"), []byte("#!/bin/sh\necho x >> "+runs+"\nexit 1\n"), 0o755)
	t.Setenv("PATH", bin+":"+os.Getenv("PATH"))
	m := &Mixer{Script: "x", MusicDir: dir, Dir: dir, jobs: map[string]*job{}, work: make(chan struct{}, 1), glue: make(chan struct{}, 1)}
	a, b := Song{Path: "a"}, Song{Path: "b"}
	deadline := time.Now().Add(10 * time.Second)
	_, err := m.Transition(a, b)
	for errors.Is(err, ErrPreparing) && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
		_, err = m.Transition(a, b)
	}
	m.Transition(a, b)
	n, _ := os.ReadFile(runs)
	if err == nil || errors.Is(err, ErrPreparing) || len(n) != 2 {
		t.Errorf("err %v, %d runs", err, len(n)/2)
	}
}

// What took long to make is kept away from the cache, found again, and never leaves because it is old.
func TestKeep(t *testing.T) {
	dir := t.TempDir()
	bin := filepath.Join(dir, "bin")
	os.Mkdir(bin, 0o755)
	os.WriteFile(filepath.Join(bin, "python3"), []byte("#!/bin/sh\necho \"$SILLON_DJ_END $SILLON_DJ_START\" >> "+dir+"/runs\necho sound > \"$5\"\necho '{\"aOut\":10,\"bIn\":5,\"length\":8}'\n"), 0o755)
	t.Setenv("PATH", bin+":"+os.Getenv("PATH"))
	cache, data := filepath.Join(dir, "cache"), filepath.Join(dir, "data")
	os.Mkdir(cache, 0o755)
	mixer := func() *Mixer {
		return &Mixer{Script: "x", MusicDir: dir, Dir: cache, MaxBytes: 1, jobs: map[string]*job{}, work: make(chan struct{}, 1), glue: make(chan struct{}, 1)}
	}
	a, b, c := Song{Path: "a", Size: 1}, Song{Path: "b", Size: 2}, Song{Path: "c", Size: 3}
	made := func(m *Mixer, x, y Song) {
		t.Helper()
		_, err := m.Transition(x, y)
		for end := time.Now().Add(10 * time.Second); errors.Is(err, ErrPreparing) && time.Now().Before(end); time.Sleep(5 * time.Millisecond) {
			_, err = m.Transition(x, y)
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	made(mixer(), a, b) // before: in the cache
	m := mixer()
	m.Keep(data)
	m.MoveOld()
	made(m, a, b)
	made(m, b, c)
	long := time.Now().AddDate(-3, 0, 0)
	files, _ := filepath.Glob(filepath.Join(data, "mix", "*"))
	for _, f := range files {
		os.Chtimes(f, long, long)
	}
	m.Trim()
	made(m, a, b)
	made(m, b, c)
	runs, _ := os.ReadFile(filepath.Join(dir, "runs"))
	lines := strings.Split(strings.TrimRight(string(runs), "\n"), "\n")
	if len(files) != 4 || len(lines) != 2 {
		t.Fatalf("%d files, runs: %q", len(files), lines)
	}
	b.Path = "moved/b"
	if want := m.voicesOf(b, "end") + " " + m.voicesOf(c, "start"); lines[1] != want || !strings.HasPrefix(want, data) {
		t.Errorf("voices kept in %q, want %q", lines[1], want)
	}
}

// A transition nobody wants any more when its turn comes is not made, and can be asked for again.
func TestForgotten(t *testing.T) {
	m := &Mixer{jobs: map[string]*job{}}
	turn := make(chan struct{}, 1)
	turn <- struct{}{}
	ran := make(chan bool, 2)
	j := m.start("a", turn, func() error { ran <- true; return nil })
	m.mu.Lock()
	j.want = time.Now().Add(-2 * forgotten)
	m.mu.Unlock()
	<-turn
	<-j.done
	if len(ran) != 0 || !errors.Is(j.err, ErrPreparing) {
		t.Fatalf("made for nobody (%v)", j.err)
	}
	if j = m.start("a", turn, func() error { ran <- true; return nil }); j == nil {
		t.Fatal("no job")
	}
	<-j.done
	if len(ran) != 1 || j.err != nil {
		t.Error("asked again, not made")
	}
}

func TestModel(t *testing.T) {
	body := []byte("model")
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.Write(body) }))
	defer s.Close()
	url, sum := modelURL, modelSum
	defer func() { modelURL, modelSum = url, sum }()
	modelURL = s.URL
	m := &Mixer{ModelDir: filepath.Join(t.TempDir(), "dj")}
	if _, err := m.Transition(Song{Path: "a"}, Song{Path: "b"}); !errors.Is(err, ErrPreparing) || len(m.jobs) != 0 {
		t.Error("a mix was started before the model was there")
	}
	if m.fetchModel() == nil || m.hasModel() {
		t.Error("a wrong file was accepted")
	}
	h := sha256.Sum256(body)
	modelSum = hex.EncodeToString(h[:])
	m.KeepModel()
	if !m.hasModel() || !m.apart() || m.waiting() || m.model() != m.ModelDir {
		t.Error("model not kept")
	}
}

// The percents the script tells reach the apps, and stay out of its error message.
func TestProgress(t *testing.T) {
	dir := t.TempDir()
	bin := filepath.Join(dir, "bin")
	os.Mkdir(bin, 0o755)
	os.WriteFile(filepath.Join(bin, "python3"), []byte("#!/bin/sh\nprintf '@4' >&2\nprintf '2\\nwarning\\n@20\\n' >&2\nwhile [ ! -e "+dir+"/go ]; do sleep 0.02; done\necho broken >&2\nexit 1\n"), 0o755)
	t.Setenv("PATH", bin+":"+os.Getenv("PATH"))
	m := &Mixer{Script: "x", MusicDir: dir, Dir: dir, jobs: map[string]*job{}, work: make(chan struct{}, 1), glue: make(chan struct{}, 1)}
	a, b, c := Song{Path: "a"}, Song{Path: "b"}, Song{Path: "c"}
	m.Transition(a, b)
	stage, pct := "", 0
	for end := time.Now().Add(10 * time.Second); pct != 42 && time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		stage, pct = m.Progress(a, b)
	}
	if stage != "work" || pct != 42 {
		t.Errorf("got %s %d", stage, pct)
	}
	m.Transition(b, c)
	if stage, pct = m.Progress(b, c); stage != "queue" || pct != 0 {
		t.Errorf("behind another: got %s %d", stage, pct)
	}
	m.mu.Lock()
	j := m.jobs[m.pairKey(a, b)]
	m.mu.Unlock()
	os.WriteFile(filepath.Join(dir, "go"), nil, 0o644)
	<-j.done
	if s := j.err.Error(); !strings.Contains(s, "warning") || !strings.Contains(s, "broken") || strings.Contains(s, "@") {
		t.Errorf("message: %s", s)
	}
}
