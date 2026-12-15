package api

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
)

func TestClipThumbFromVideo(t *testing.T) {
	if _, err := exec.LookPath("ffmpeg"); err != nil {
		t.Skip("no ffmpeg")
	}
	dir := t.TempDir()
	t.Setenv("SILLON_CACHE_DIR", filepath.Join(dir, "cache"))
	v := filepath.Join(dir, "Clip.mp4")
	if out, err := exec.Command("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=duration=12:size=320x180:rate=10", v).CombinedOutput(); err != nil {
		t.Fatal(err, string(out))
	}
	jpg, err := clipThumbFile(context.Background(), v)
	if err != nil || jpg != filepath.Join(dir, "Clip.jpg") {
		t.Fatal(jpg, err)
	}
	if st, _ := os.Stat(jpg); st == nil || st.Size() == 0 {
		t.Fatal("empty thumb")
	}
}
