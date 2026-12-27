package mix

import (
	"errors"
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
	}{{prev, next, 8 + 50.25 - 10.5}, {nil, next, 50.25}, {prev, nil, 8 + 49.5}} {
		p, err := m.Segment(s, c.prev, c.next, time.Minute)
		if err != nil {
			t.Fatal(err)
		}
		out, _ := exec.Command("ffprobe", "-v", "error", "-show_entries", "format=duration:stream=sample_rate", "-of", "csv=p=0", p).Output()
		f := strings.Fields(string(out))
		got, _ := strconv.ParseFloat(f[len(f)-1], 64)
		if f[0] != segmentRate || got < c.want-0.002 || got > c.want+0.002 {
			t.Errorf("got %v, want %s Hz and %.3f s", f, segmentRate, c.want)
		}
	}
	if _, err := m.Segment(s, &Transition{BIn: 48}, next, time.Minute); err == nil {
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
