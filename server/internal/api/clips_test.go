package api

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

func TestClips(t *testing.T) {
	dir := t.TempDir()
	os.MkdirAll(filepath.Join(dir, "Mes Clips", "Nova Ray"), 0o755)
	os.WriteFile(filepath.Join(dir, "Mes Clips", "Nova Ray", "Verre.mp4"), []byte("0123456789"), 0o644)
	os.WriteFile(filepath.Join(dir, "Mes Clips", "Nova Ray", "Verre.jpg"), []byte("j"), 0o644)
	os.WriteFile(filepath.Join(dir, "secret.mp4"), []byte("x"), 0o644)
	a := &API{MusicDir: dir}
	w := httptest.NewRecorder()
	a.clipList(w, httptest.NewRequest("GET", "/api/clips", nil), &db.User{})
	var out struct{ Clips []clipItem }
	json.Unmarshal(w.Body.Bytes(), &out)
	if len(out.Clips) != 1 || out.Clips[0].ID != "Nova Ray/Verre.mp4" || !out.Clips[0].HasThumb {
		t.Fatalf("list: %s", w.Body.String())
	}
	for _, bad := range []string{"../secret.mp4", "/etc/passwd", "Nova Ray/Verre.jpg", ""} {
		if a.clipPath(bad) != "" {
			t.Fatalf("accepted %q", bad)
		}
	}
	r := httptest.NewRequest("GET", "/api/clips/video?id=Nova+Ray/Verre.mp4", nil)
	r.Header.Set("Range", "bytes=2-4")
	w = httptest.NewRecorder()
	a.clipVideo(w, r, &db.User{})
	if w.Code != 206 || w.Body.String() != "234" {
		t.Fatalf("range: %d %q", w.Code, w.Body.String())
	}
	w = httptest.NewRecorder()
	a.clipDelete(w, httptest.NewRequest("DELETE", "/api/clips?id=Nova+Ray/Verre.mp4", nil), &db.User{})
	if w.Code != 403 {
		t.Fatal("non-admin delete allowed")
	}
}
