package api

import (
	"context"
	"image/png"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func TestSpectrumVerdicts(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("no ffmpeg")
	}
	dir := t.TempDir()
	make := func(name string, args ...string) string {
		out := filepath.Join(dir, name)
		if b, err := exec.Command("ffmpeg", append(append([]string{"-v", "error", "-y"}, args...), out)...).CombinedOutput(); err != nil {
			t.Fatalf("%s: %v %s", name, err, b)
		}
		return out
	}
	noise := func(rate string) []string {
		return []string{"-f", "lavfi", "-i", "anoisesrc=color=pink:amplitude=0.5:duration=12:sample_rate=" + rate}
	}
	cd := make("cd.flac", append(noise("44100"), "-ac", "2", "-sample_fmt", "s16")...)
	hires := make("hires.flac", append(noise("96000"), "-ac", "2", "-sample_fmt", "s32")...)
	hires48 := make("hires48.flac", append(noise("48000"), "-ac", "2", "-sample_fmt", "s32")...)
	up := make("up.flac", "-i", cd, "-ar", "96000", "-sample_fmt", "s32")
	padded := make("padded.flac", "-i", cd, "-sample_fmt", "s32")
	mp3 := make("a.mp3", "-i", cd, "-b:a", "128k")
	fake := make("fake.flac", "-i", mp3, "-sample_fmt", "s16")
	mp3hi := make("b.mp3", "-i", cd, "-b:a", "320k")
	fakeHi := make("fakehi.flac", "-i", mp3hi, "-sample_fmt", "s16")
	soft := make("soft.flac", "-i", cd, "-af", "lowpass=f=5000,lowpass=f=5000,lowpass=f=5000", "-sample_fmt", "s16")

	for _, c := range []struct {
		file     string
		lossless bool
		depth    int
		want     string
	}{
		{cd, true, 16, "Spectre complet"},
		{hires, true, 24, "Vrai Hi-Res"},
		{hires48, true, 24, "Spectre complet"},
		{up, true, 24, "Hi-Res douteux"},
		{padded, true, 24, "Faux 24 bits"},
		{mp3, false, 0, "Format compressé"},
		{fake, true, 16, "Probablement un MP3 converti"},
		{fakeHi, true, 16, "À vérifier"},
		{soft, true, 16, "Pas de coupure suspecte"},
	} {
		s, err := analyseSpectrum(context.Background(), c.file, 12)
		if err != nil {
			t.Fatal(err)
		}
		level, verdict, detail := spectrumVerdict(c.lossless, c.depth, s)
		t.Logf("%-14s cut=%d wall=%v low8=%v cols=%d %.1fs [%s] %s: %s", filepath.Base(c.file), s.cutoff, s.wall, s.low8, len(s.columns), s.duration, level, verdict, detail)
		if verdict != c.want {
			t.Errorf("%s: %q, want %q", filepath.Base(c.file), verdict, c.want)
		}
	}

	s, _ := analyseSpectrum(context.Background(), fake, 12)
	base := filepath.Join(dir, "out", "x")
	if err := saveSpectrum(filepath.Dir(base), base, s, spectrumInfo{}); err != nil {
		t.Fatal(err)
	}
	f, err := os.Open(base + ".png")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if _, err := png.Decode(f); err != nil {
		t.Fatal(err)
	}
	if out := os.Getenv("SPECTRUM_OUT"); out != "" {
		b, _ := os.ReadFile(base + ".png")
		os.WriteFile(out, b, 0o644)
	}
	if _, err := analyseSpectrum(context.Background(), filepath.Join(dir, "missing.flac"), 12); err == nil {
		t.Error("a missing file must fail")
	}
}
