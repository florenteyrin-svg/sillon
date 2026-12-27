// Package mix prepares the DJ mix: the transition between two library songs (rendered by dj/sillon_dj.py), and
// each song of a mix as one continuous file, so the player goes from one to the next without any jump.
package mix

import (
	"bytes"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Version is part of every name: changing how transitions are made renders them again.
const Version = "13"

// segmentRate is shared by all the files of a mix: the player changes file without a gap only when the format stays the same.
const segmentRate = 44100

type Mixer struct {
	Script   string // sillon_dj.py
	MusicDir string
	Dir      string
	MaxBytes int64
	KeepDir  string // where what took long to make stays: transitions, and each song taken apart (empty: transitions in Dir)
	ModelDir string // where the model that takes voices apart is kept (see model.go); empty: simpler mixes

	mu     sync.Mutex
	voices int32 // see model.go
	jobs   map[string]*job
	work   chan struct{} // one transition at a time: the music and the downloads come first
	glue   chan struct{} // the songs of the mix, quick to put together, do not wait behind the transitions
}

type job struct {
	done chan struct{}
	err  error
	at   time.Time // when it ended
	want time.Time // when it was last asked for
	busy bool      // its turn has come
	pct  int       // how far the work is
}

// New gives nil when the DJ script or its tools are missing: the apps then play as usual.
func New(script, musicDir, dir string, maxBytes int64) *Mixer {
	if script == "" {
		return nil
	}
	if _, err := os.Stat(script); err != nil {
		return nil
	}
	for _, tool := range []string{"python3", "rubberband", "ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			log.Printf("DJ mix off: %s is missing", tool)
			return nil
		}
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		log.Printf("DJ mix off: %v", err)
		return nil
	}
	return &Mixer{Script: script, MusicDir: musicDir, Dir: dir, MaxBytes: maxBytes, jobs: map[string]*job{}, work: make(chan struct{}, 1), glue: make(chan struct{}, 1)}
}

// Song is what the mixer needs to know of a library song. Size and Mtime make a replaced file a new song.
type Song struct {
	Path     string
	Size     int64
	Mtime    int64
	Duration float64
}

// Transition replaces the end of a song from AOut and the start of the next one up to BIn (seconds).
type Transition struct {
	Key     string  `json:"-"`
	AOut    float64 `json:"aOut"`
	BIn     float64 `json:"bIn"`
	Length  float64 `json:"length"`
	Style   string  `json:"style"` // glide | echo | fade
	BPMFrom float64 `json:"bpmFrom,omitempty"`
	BPMTo   float64 `json:"bpmTo,omitempty"`
	Voices  string  `json:"voices,omitempty"`  // "apart", or why the voices could not be taken apart
	Seconds float64 `json:"seconds,omitempty"` // of work
}

func name(prefix string, parts ...any) string {
	h := sha1.New()
	fmt.Fprint(h, Version)
	for _, p := range parts {
		fmt.Fprintf(h, "\x00%v", p)
	}
	return prefix + hex.EncodeToString(h.Sum(nil)[:10])
}

func (m *Mixer) file(n string) string { return filepath.Join(m.Dir, n) }

// way is a file of a transition.
func (m *Mixer) way(n string) string {
	if m.KeepDir == "" {
		return m.file(n)
	}
	return filepath.Join(m.KeepDir, "mix", n)
}

// Keep says where to keep things for good.
func (m *Mixer) Keep(dir string) {
	if err := os.MkdirAll(filepath.Join(dir, "mix"), 0o755); err != nil {
		log.Printf("mix: nothing kept: %v", err)
		return
	}
	m.KeepDir = dir
}

// MoveOld brings the transitions made before out of the cache.
func (m *Mixer) MoveOld() {
	if m.KeepDir == "" {
		return
	}
	old, _ := filepath.Glob(m.file("mx-*"))
	for _, p := range old {
		if strings.HasSuffix(p, ".tmp") {
			continue
		}
		to := m.way(filepath.Base(p))
		if os.Rename(p, to) != nil { // another disk
			if b, err := os.ReadFile(p); err == nil && write(to, b) == nil {
				os.Remove(p)
			}
		}
	}
}

// voicesOf is where a song taken apart is kept: its start and its end, once and for all.
func (m *Mixer) voicesOf(s Song, end string) string {
	if m.KeepDir == "" {
		return ""
	}
	return (&Songs{Dir: filepath.Join(m.KeepDir, "voices")}).file(s, "-"+end+".flac")
}

// start runs do once per name, in the background, one at a time. A failure is remembered for ten minutes.
func (m *Mixer) start(n string, turn chan struct{}, do func() error) *job {
	m.mu.Lock()
	defer m.mu.Unlock()
	if j := m.jobs[n]; j != nil {
		select {
		case <-j.done:
			if j.err != nil && time.Since(j.at) < 10*time.Minute {
				return j
			}
		default:
			j.want = time.Now()
			return j
		}
	}
	j := &job{done: make(chan struct{}), want: time.Now()}
	m.jobs[n] = j
	go func() {
		turn <- struct{}{}
		// Waited behind others and nobody asks any more (the queue changed): not worth a minute of work
		m.mu.Lock()
		if time.Since(j.want) > forgotten {
			delete(m.jobs, n)
			m.mu.Unlock()
			<-turn
			j.err = ErrPreparing
			close(j.done)
			return
		}
		j.busy = true
		m.mu.Unlock()
		j.err = do()
		<-turn
		j.at = time.Now()
		if j.err != nil {
			log.Printf("mix: %v", j.err)
		} else {
			m.mu.Lock()
			if m.jobs[n] == j {
				delete(m.jobs, n)
			}
			m.mu.Unlock()
		}
		close(j.done)
	}()
	return j
}

func touch(p string) { now := time.Now(); os.Chtimes(p, now, now) }

func (m *Mixer) saved(key string) *Transition {
	b, err := os.ReadFile(m.way(key + ".json"))
	if err != nil {
		return nil
	}
	t := &Transition{}
	if json.Unmarshal(b, t) != nil || t.Length <= 0 {
		return nil
	}
	if _, err := os.Stat(m.way(key + ".flac")); err != nil {
		return nil
	}
	t.Key = key
	touch(m.way(key + ".flac"))
	touch(m.way(key + ".json"))
	return t
}

// Mixes made with and without the voices apart are not the same.
func (m *Mixer) pairKey(a, b Song) string {
	return name("mx-", a.Path, a.Size, a.Mtime, b.Path, b.Size, b.Mtime, m.apart())
}

var ErrPreparing = errors.New("preparing")

// Transition gives the way from a to b, or ErrPreparing while it is being made (asking starts it).
func (m *Mixer) Transition(a, b Song) (*Transition, error) {
	if m.waiting() {
		return nil, ErrPreparing
	}
	key := m.pairKey(a, b)
	if t := m.saved(key); t != nil {
		return t, nil
	}
	j := m.start(key, m.work, func() error { return m.render(key, a, b) })
	select {
	case <-j.done:
		if j.err != nil {
			return nil, j.err
		}
		if t := m.saved(key); t != nil {
			return t, nil
		}
		return nil, errors.New("transition lost")
	default:
		return nil, ErrPreparing
	}
}

// Progress tells where a transition being made is: "model" (the voice model is still on its way), "queue" (behind
// another one) or "work", with how much of the work is done, in percent.
func (m *Mixer) Progress(a, b Song) (stage string, percent int) {
	if m.waiting() {
		return "model", 0
	}
	key := m.pairKey(a, b)
	m.mu.Lock()
	defer m.mu.Unlock()
	if j := m.jobs[key]; j != nil && j.busy {
		return "work", j.pct
	}
	return "queue", 0
}

func (m *Mixer) advance(key string, percent int) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if j := m.jobs[key]; j != nil && percent > j.pct {
		j.pct = min(percent, 99)
	}
}

// messages keeps what a tool says on stderr, except the lines "@42", which tell how far its work is.
type messages struct {
	said bytes.Buffer // not embedded: its ReadFrom would be used in place of Write
	line []byte
	tell func(percent int)
}

func (w *messages) Write(b []byte) (int, error) {
	w.line = append(w.line, b...)
	for {
		i := bytes.IndexByte(w.line, '\n')
		if i < 0 {
			break
		}
		l := w.line[:i+1]
		if n, err := strconv.Atoi(strings.TrimSpace(strings.TrimPrefix(string(l), "@"))); l[0] == '@' && err == nil {
			if w.tell != nil {
				w.tell(n)
			}
		} else {
			w.said.Write(l)
		}
		w.line = w.line[i+1:]
	}
	return len(b), nil
}

func (m *Mixer) full(s Song) string { return filepath.Join(m.MusicDir, filepath.FromSlash(s.Path)) }

// forgotten: the apps ask every two seconds for what they need.
const forgotten = 40 * time.Second

func run(limit time.Duration, env []string, tell func(int), name string, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	if _, err := exec.LookPath("nice"); err == nil {
		args = append([]string{"-n", "10", name}, args...)
		name = "nice"
	}
	cmd := exec.CommandContext(ctx, name, args...)
	cmd.WaitDelay = 2 * time.Second
	cmd.Env = append(os.Environ(), "OMP_NUM_THREADS=2", "OPENBLAS_NUM_THREADS=2", "PYTHONDONTWRITEBYTECODE=1")
	cmd.Env = append(cmd.Env, env...)
	stderr := messages{tell: tell}
	cmd.Stderr = &stderr
	out, err := cmd.Output()
	if err != nil {
		msg := strings.TrimSpace(stderr.said.String() + string(stderr.line))
		if len(msg) > 400 {
			msg = msg[len(msg)-400:]
		}
		return nil, fmt.Errorf("%w: %s", err, msg)
	}
	return out, nil
}

func (m *Mixer) render(key string, a, b Song) error {
	if m.saved(key) != nil {
		return nil
	}
	tmp := m.way(key + ".tmp")
	defer os.Remove(tmp)
	out, err := run(10*time.Minute, []string{"SILLON_DJ_MODEL=" + m.model(), "SILLON_DJ_END=" + m.voicesOf(a, "end"), "SILLON_DJ_START=" + m.voicesOf(b, "start")}, func(p int) { m.advance(key, p) }, "python3", m.Script, "render", m.full(a), m.full(b), tmp)
	if err != nil {
		return fmt.Errorf("%s > %s: %w", filepath.Base(a.Path), filepath.Base(b.Path), err)
	}
	t := &Transition{}
	if err := json.Unmarshal(out, t); err != nil || t.Length <= 0 {
		return fmt.Errorf("%s > %s: bad answer %q", filepath.Base(a.Path), filepath.Base(b.Path), out)
	}
	if err := os.Rename(tmp, m.way(key+".flac")); err != nil {
		return err
	}
	log.Printf("mix: %s > %s: %s, %.0f > %.0f BPM, voices %s, %.0f s of work", filepath.Base(a.Path), filepath.Base(b.Path), t.Style, t.BPMFrom, t.BPMTo, t.Voices, t.Seconds)
	return os.WriteFile(m.way(key+".json"), bytes.TrimSpace(out), 0o644)
}

// Segment gives a song of the mix as one file: the transition that brings it in (from prev), then the song up to
// where the transition to next starts. Both transitions must be ready; either may be nil. ErrPreparing while it is made.
// rate: samples per second of the file (0: 44100), the ones of the song before, so that the player does not stop between them.
func (m *Mixer) Segment(s Song, prev, next *Transition, rate int, wait time.Duration) (string, error) {
	start, end, prevKey := 0.0, s.Duration, ""
	if prev != nil {
		start, prevKey = prev.BIn, prev.Key
	}
	if next != nil {
		end = next.AOut
	}
	if next != nil && end-start < 5 {
		return "", errors.New("song too short to be mixed at both ends")
	}
	switch rate {
	case 48000, 88200, 96000, 176400, 192000:
	default:
		rate = segmentRate
	}
	parts := []any{s.Path, s.Size, s.Mtime, prevKey, start, next != nil, end}
	if rate != segmentRate {
		parts = append(parts, rate)
	}
	n := name("seg-", parts...)
	p := m.file(n + ".flac")
	if _, err := os.Stat(p); err == nil {
		touch(p)
		return p, nil
	}
	j := m.start(n, m.glue, func() error { return m.join(p, s, prevKey, start, end, next != nil, rate) })
	t := time.NewTimer(wait)
	defer t.Stop()
	select {
	case <-j.done:
		return p, j.err
	case <-t.C:
		return "", ErrPreparing
	}
}

func (m *Mixer) join(p string, s Song, prevKey string, start, end float64, cut bool, rate int) error {
	if _, err := os.Stat(p); err == nil {
		return nil
	}
	args := []string{"-v", "error", "-nostdin", "-y"}
	if prevKey != "" {
		args = append(args, "-i", m.way(prevKey+".flac"))
	}
	args = append(args, "-ss", fmt.Sprintf("%.6f", start))
	if cut {
		args = append(args, "-t", fmt.Sprintf("%.6f", end-start))
	}
	args = append(args, "-i", m.full(s))
	norm := "aresample=" + strconv.Itoa(segmentRate) + ",aformat=sample_fmts=s32:channel_layouts=stereo"
	filter := "[0:a:0]" + norm + "[out]"
	if prevKey != "" {
		filter = "[0:a:0]" + norm + "[t];[1:a:0]" + norm + "[s];[t][s]concat=n=2:v=0:a=1[out]"
	}
	if rate != segmentRate {
		filter = strings.TrimSuffix(filter, "[out]") + ",aresample=" + strconv.Itoa(rate) + "[out]"
	}
	tmp := p + ".tmp"
	defer os.Remove(tmp)
	args = append(args, "-filter_complex", filter, "-map", "[out]", "-map_metadata", "-1", "-c:a", "flac",
		"-compression_level", "3", "-bits_per_raw_sample", "24", "-ar", strconv.Itoa(rate), "-f", "flac", tmp)
	if _, err := run(3*time.Minute, nil, nil, "ffmpeg", args...); err != nil {
		return fmt.Errorf("%s: %w", filepath.Base(s.Path), err)
	}
	return os.Rename(tmp, p)
}

// Trim keeps the folders under their limits, the files used the longest ago leaving first.
func (m *Mixer) Trim() {
	trim(m.Dir, m.MaxBytes, 60*24*time.Hour)
	if m.KeepDir != "" {
		// No limit of age. Past the size, the transitions heard the longest ago leave: with their songs already taken
		// apart (these never leave), they are quickly made again.
		trim(filepath.Join(m.KeepDir, "mix"), keptBytes, 100*365*24*time.Hour)
	}
}

const keptBytes = 20 << 30

func trim(dir string, maxBytes int64, maxAge time.Duration) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	type item struct {
		path string
		size int64
		at   time.Time
	}
	var items []item
	var total int64
	for _, e := range entries {
		info, err := e.Info()
		if err != nil || e.IsDir() {
			continue
		}
		p := filepath.Join(dir, e.Name())
		age := time.Since(info.ModTime())
		if strings.HasSuffix(p, ".tmp") && age > time.Hour || strings.HasPrefix(e.Name(), "seg-") && age > 3*24*time.Hour || age > maxAge {
			os.Remove(p)
			continue
		}
		items = append(items, item{p, info.Size(), info.ModTime()})
		total += info.Size()
	}
	sort.Slice(items, func(i, j int) bool { return items[i].at.Before(items[j].at) })
	for _, it := range items {
		if total <= maxBytes || time.Since(it.at) < time.Hour {
			break
		}
		if os.Remove(it.path) == nil {
			total -= it.size
		}
	}
}
