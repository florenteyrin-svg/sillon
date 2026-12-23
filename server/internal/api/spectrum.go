package api

import (
	"bufio"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"io"
	"log"
	"math"
	"math/cmplx"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// The spectrogram of a song, to check what its file really holds: a lossless file made from an MP3 has nothing
// above 16-20 kHz, a "Hi-Res" one made from a CD nothing above 22 kHz. The whole song is decoded once by ffmpeg
// and analysed here; the picture and the figures are kept in <cache>/spectrum.

const (
	specFFT   = 2048
	specBins  = specFFT / 2
	specWidth = 1000 // columns (time)
	specRows  = 512  // rows (frequency)
	specMinDB = -120.0
	specVer   = 1      // part of the cached files' names: raise it when the analysis changes
	specHeard = -115.0 // dB in a bin: above the noise of a 16 bit file (about -126)
	specKept  = 200    // pictures kept
)

type spectrumInfo struct {
	Codec      string  `json:"codec"`
	Lossless   bool    `json:"lossless"`
	SampleRate int     `json:"sampleRate"`
	BitDepth   int     `json:"bitDepth"`
	Bitrate    int     `json:"bitrate"`
	Duration   float64 `json:"duration"`
	MaxHz      int     `json:"maxHz"`    // top of the picture (half the sample rate)
	CutoffHz   int     `json:"cutoffHz"` // where the music stops
	Level      string  `json:"level"`    // good, doubt, bad, info
	Verdict    string  `json:"verdict"`
	Detail     string  `json:"detail"`
	Version    string  `json:"version"` // changes with the file: for the picture's address
}

var spectrumSlot = make(chan struct{}, 1)

func (a *API) spectrum(w http.ResponseWriter, r *http.Request, u *db.User) {
	base, ok := a.spectrumFiles(w, r)
	if !ok {
		return
	}
	w.Header().Set("Content-Type", "application/json")
	http.ServeFile(w, r, base+".json")
}

func (a *API) spectrumImage(w http.ResponseWriter, r *http.Request, u *db.User) {
	base, ok := a.spectrumFiles(w, r)
	if !ok {
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "private, max-age=86400")
	http.ServeFile(w, r, base+".png")
}

// spectrumFiles makes the song's analysis if needed and returns its files' path without extension.
func (a *API) spectrumFiles(w http.ResponseWriter, r *http.Request) (string, bool) {
	t, err := a.DB.TrackByID(r.PathValue("id"))
	if err != nil || t == nil {
		jsonError(w, http.StatusNotFound, "titre introuvable")
		return "", false
	}
	cacheDir := os.Getenv("SILLON_CACHE_DIR")
	if cacheDir == "" {
		cacheDir = "/cache"
	}
	dir := filepath.Join(cacheDir, "spectrum")
	version := fmt.Sprintf("%d-%d", specVer, t.Mtime)
	base := filepath.Join(dir, t.ID+"-"+version)
	ready := func() bool { _, err := os.Stat(base + ".json"); return err == nil } // written last
	if ready() {
		return base, true
	}
	select {
	case spectrumSlot <- struct{}{}:
		defer func() { <-spectrumSlot }()
	case <-r.Context().Done():
		return "", false
	}
	if ready() { // made while waiting
		return base, true
	}
	// Goes on if the phone gives up: the next try finds it done
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Minute)
	defer cancel()
	s, err := analyseSpectrum(ctx, filepath.Join(a.MusicDir, filepath.FromSlash(t.Path)), t.Duration)
	if err != nil {
		log.Printf("spectrum %s: %v", t.Path, err)
		jsonError(w, http.StatusInternalServerError, "analyse impossible pour ce fichier")
		return "", false
	}
	info := spectrumInfo{
		Codec: strings.ToUpper(t.Codec), Lossless: t.Lossless, SampleRate: s.rate, BitDepth: t.BitDepth, Bitrate: t.Bitrate,
		Duration: s.duration, MaxHz: s.rate / 2, CutoffHz: s.cutoff, Version: version,
	}
	if info.Codec == "" {
		info.Codec = strings.ToUpper(t.Suffix)
	}
	info.Level, info.Verdict, info.Detail = spectrumVerdict(t.Lossless, t.BitDepth, s)
	if err := saveSpectrum(dir, base, s, info); err != nil {
		log.Printf("spectrum %s: %v", t.Path, err)
		jsonError(w, http.StatusInternalServerError, "enregistrement du spectre impossible")
		return "", false
	}
	return base, true
}

func saveSpectrum(dir, base string, s *spectrumResult, info spectrumInfo) error {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	f, err := os.Create(base + ".png")
	if err != nil {
		return err
	}
	err = png.Encode(f, s.picture())
	if e := f.Close(); err == nil {
		err = e
	}
	if err != nil {
		os.Remove(base + ".png")
		return err
	}
	b, _ := json.Marshal(info)
	if err := os.WriteFile(base+".tmp", b, 0o644); err != nil {
		return err
	}
	if err := os.Rename(base+".tmp", base+".json"); err != nil {
		return err
	}
	// Only the last ones are kept
	old, _ := filepath.Glob(filepath.Join(dir, "*.json"))
	if len(old) > specKept {
		at := func(p string) time.Time {
			if st, err := os.Stat(p); err == nil {
				return st.ModTime()
			}
			return time.Time{}
		}
		sort.Slice(old, func(i, j int) bool { return at(old[i]).Before(at(old[j])) })
		for _, p := range old[:len(old)-specKept] {
			os.Remove(p)
			os.Remove(strings.TrimSuffix(p, ".json") + ".png")
		}
	}
	return nil
}

type spectrumResult struct {
	rate     int
	duration float64
	columns  [][]float32 // dB by bin, one per slice of time
	cutoff   int         // Hz
	wall     bool        // the music stops dead there (an encoder's filter) instead of fading out
	low8     bool        // something below the 16th bit
}

// analyseSpectrum decodes the first channel of a file and measures it.
func analyseSpectrum(ctx context.Context, file string, expected float64) (*spectrumResult, error) {
	// WAV rather than raw samples: its header gives the real sample rate. 32 bit keeps every bit of the file.
	cmd := exec.CommandContext(ctx, "ffmpeg", "-v", "error", "-i", file, "-map", "0:a:0", "-af", "pan=mono|c0=c0",
		"-c:a", "pcm_s32le", "-f", "wav", "-")
	var stderr strings.Builder
	cmd.Stderr = &stderr
	out, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, err
	}
	s, err := measureSpectrum(bufio.NewReaderSize(out, 1<<18), expected)
	if err != nil {
		cmd.Process.Kill()
	}
	werr := cmd.Wait()
	if err == nil && werr != nil && ctx.Err() != nil {
		err = ctx.Err()
	}
	if err != nil {
		return nil, fmt.Errorf("%w %s", err, strings.TrimSpace(stderr.String()))
	}
	return s, nil
}

func wavRate(r io.Reader) (int, error) {
	head := make([]byte, 12)
	if _, err := io.ReadFull(r, head); err != nil || string(head[:4]) != "RIFF" {
		return 0, errors.New("décodage impossible")
	}
	rate := 0
	for {
		h := make([]byte, 8)
		if _, err := io.ReadFull(r, h); err != nil {
			return 0, err
		}
		if string(h[:4]) == "data" {
			if rate <= 0 {
				return 0, errors.New("fréquence inconnue")
			}
			return rate, nil
		}
		size := binary.LittleEndian.Uint32(h[4:])
		if size > 1<<20 {
			return 0, errors.New("en-tête inattendu")
		}
		b := make([]byte, size+size%2)
		if _, err := io.ReadFull(r, b); err != nil {
			return 0, err
		}
		if string(h[:4]) == "fmt " && size >= 16 {
			rate = int(binary.LittleEndian.Uint32(b[4:]))
		}
	}
}

func measureSpectrum(r io.Reader, expected float64) (*spectrumResult, error) {
	rate, err := wavRate(r)
	if err != nil {
		return nil, err
	}
	if expected <= 0 {
		expected = 600
	}
	frames := max(int(expected*float64(rate))/specFFT, 1)
	width := min(specWidth, frames)
	window := make([]float64, specFFT)
	sum := 0.0
	for i := range window {
		window[i] = 0.5 - 0.5*math.Cos(2*math.Pi*float64(i)/float64(specFFT-1))
		sum += window[i]
	}
	scale := 4 / (sum * sum) // a full scale tone reads 0 dB

	s := &spectrumResult{rate: rate}
	power := make([]float64, specBins)
	inCol, col, n := 0, 0, 0
	flush := func() {
		if inCol == 0 {
			return
		}
		db := make([]float32, specBins)
		for i, p := range power {
			db[i] = float32(10 * math.Log10(p*scale/float64(inCol)+1e-20))
			power[i] = 0
		}
		s.columns = append(s.columns, db)
		inCol = 0
	}
	buf := make([]byte, specFFT*4)
	x := make([]complex128, specFFT)
	for {
		if _, err := io.ReadFull(r, buf); err != nil {
			break // the last incomplete slice (under 50 ms) is left out
		}
		for i := range x {
			v := int32(binary.LittleEndian.Uint32(buf[i*4:]))
			if v&0xFF00 != 0 {
				s.low8 = true
			}
			x[i] = complex(float64(v)/(1<<31)*window[i], 0)
		}
		fft(x)
		if c := min(n*width/frames, width-1); c != col {
			flush()
			col = c
		}
		for i := range power {
			re, im := real(x[i]), imag(x[i])
			power[i] += re*re + im*im
		}
		inCol++
		n++
	}
	flush()
	if len(s.columns) == 0 {
		return nil, errors.New("aucun son décodé")
	}
	s.duration = float64(n*specFFT) / float64(rate)
	s.findCutoff()
	return s, nil
}

// findCutoff looks at the level reached a quarter of the time in each band: the clicks of a clipped MP3, which
// fill the whole height for an instant, do not count.
func (s *spectrumResult) findCutoff() {
	level := make([]float64, specBins)
	v := make([]float64, len(s.columns))
	for b := range level {
		for i, c := range s.columns {
			v[i] = float64(c[b])
		}
		sort.Float64s(v)
		level[b] = v[len(v)*3/4]
	}
	hz := float64(s.rate) / specFFT
	mean := func(from, to float64) float64 {
		lo, hi := max(int(from/hz), 0), min(int(to/hz), specBins-1)
		if hi < lo {
			return specMinDB
		}
		t := 0.0
		for b := lo; b <= hi; b++ {
			t += level[b]
		}
		return t / float64(hi-lo+1)
	}
	top := float64(s.rate) / 2
	cut := 0.0
	for f := top; f > 200; f -= hz {
		if mean(f-200, f) > specHeard {
			cut = f
			break
		}
	}
	s.cutoff = int(cut)
	if cut > 2000 && cut+1000 < top {
		s.wall = mean(cut-1200, cut-400)-mean(cut+300, cut+1000) >= 18
	}
}

func spectrumVerdict(lossless bool, bitDepth int, s *spectrumResult) (level, verdict, detail string) {
	khz := func(hz int) string {
		return strings.Replace(fmt.Sprintf("%.1f kHz", float64(hz)/1000), ".", ",", 1)
	}
	cut := khz(s.cutoff)
	full := s.cutoff > s.rate/2-1500
	switch {
	case s.cutoff == 0:
		return "info", "Pas assez de son", "Ce titre est trop silencieux pour être jugé."
	case !lossless:
		return "info", "Format compressé", "Le son s'arrête vers " + cut + ". C'est normal pour ce format, qui enlève une partie des aigus pour prendre moins de place."
	case s.rate > 48000 && s.wall && s.cutoff <= 28500: // 22-24 kHz plus the slope of the converter's filter
		return "bad", "Hi-Res douteux", "Le son s'arrête net vers " + cut + " alors que le fichier peut monter à " + khz(s.rate/2) + ". Il vient probablement d'une version CD agrandie."
	case s.rate > 48000 && s.cutoff <= 22500:
		return "doubt", "À vérifier", "Rien au-dessus de " + cut + " alors que le fichier peut monter à " + khz(s.rate/2) + ". L'enregistrement a peut-être simplement peu d'aigus, ou il vient d'une version CD."
	case s.rate > 48000:
		return "good", "Vrai Hi-Res", "Il y a du son jusqu'à " + cut + ", au-delà de ce qu'un CD peut contenir (22 kHz)."
	case s.wall && s.cutoff < 19400:
		return "bad", "Probablement un MP3 converti", "Le son s'arrête net à " + cut + ". Un vrai fichier sans perte monte en général jusqu'à " + khz(s.rate/2) + "."
	case s.wall && s.cutoff < 20800:
		return "doubt", "À vérifier", "Le son s'arrête net à " + cut + ". Ça peut être un MP3 320 converti, ou simplement un choix fait au studio."
	case bitDepth > 16 && !s.low8:
		return "doubt", "Faux 24 bits", "Le spectre monte à " + cut + ", mais les 8 derniers bits sont vides : c'est la qualité d'un CD dans un fichier 24 bits."
	case full:
		return "good", "Spectre complet", "Le son monte jusqu'à " + cut + ", ce qu'on attend d'un fichier sans perte."
	default:
		return "good", "Pas de coupure suspecte", "Les aigus baissent doucement jusqu'à " + cut + ". C'est courant, surtout sur les anciens enregistrements."
	}
}

var spectrumPalette = []struct {
	at      float64
	r, g, b float64
}{{0, 0, 0, 0}, {0.2, 20, 12, 90}, {0.4, 110, 15, 130}, {0.6, 215, 35, 60}, {0.8, 250, 150, 20}, {0.93, 255, 235, 90}, {1, 255, 255, 255}}

func spectrumColor(db float64) color.RGBA {
	v := min(max(1-db/specMinDB, 0), 1)
	for i := 1; i < len(spectrumPalette); i++ {
		a, b := spectrumPalette[i-1], spectrumPalette[i]
		if v <= b.at {
			k := (v - a.at) / (b.at - a.at)
			return color.RGBA{uint8(a.r + (b.r-a.r)*k), uint8(a.g + (b.g-a.g)*k), uint8(a.b + (b.b-a.b)*k), 255}
		}
	}
	return color.RGBA{255, 255, 255, 255}
}

// picture: time from left to right, low sounds at the bottom.
func (s *spectrumResult) picture() image.Image {
	img := image.NewRGBA(image.Rect(0, 0, len(s.columns), specRows))
	per := specBins / specRows
	for x, c := range s.columns {
		for y := 0; y < specRows; y++ {
			v := float32(-200)
			for k := 0; k < per; k++ {
				v = max(v, c[y*per+k])
			}
			img.SetRGBA(x, specRows-1-y, spectrumColor(float64(v)))
		}
	}
	return img
}

var fftTwiddles = func() []complex128 {
	t := make([]complex128, specFFT/2)
	for i := range t {
		t[i] = cmplx.Rect(1, -2*math.Pi*float64(i)/specFFT)
	}
	return t
}()

// fft transforms specFFT values in place (radix 2).
func fft(x []complex128) {
	n := len(x)
	for i, j := 1, 0; i < n; i++ {
		bit := n >> 1
		for ; j&bit != 0; bit >>= 1 {
			j ^= bit
		}
		j ^= bit
		if i < j {
			x[i], x[j] = x[j], x[i]
		}
	}
	for size := 2; size <= n; size <<= 1 {
		half, step := size/2, n/size
		for i := 0; i < n; i += size {
			for k := 0; k < half; k++ {
				a, b := x[i+k], x[i+k+half]*fftTwiddles[k*step]
				x[i+k], x[i+k+half] = a+b, a-b
			}
		}
	}
}
