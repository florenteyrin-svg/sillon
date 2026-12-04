package scanner

import (
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

// "3/12" (number/total, as à la carte writes them) must give track 3, and "1/2" disc 1.
func TestFLACTrackNumberWithTotal(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("ffmpeg not installed")
	}
	dir := t.TempDir()
	f := filepath.Join(dir, "a.flac")
	if out, err := exec.Command("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=d=1", "-c:a", "flac",
		"-metadata", "title=Un", "-metadata", "track=3/12", "-metadata", "disc=1/2", f).CombinedOutput(); err != nil {
		t.Fatalf("ffmpeg: %v %s", err, out)
	}
	info, _ := os.Stat(f)
	tr, err := probe(dir, "a.flac", info)
	if err != nil {
		t.Fatal(err)
	}
	if tr.TrackNo != 3 || tr.DiscNo != 1 {
		t.Fatalf("track %d disc %d, want 3 and 1", tr.TrackNo, tr.DiscNo)
	}
}
