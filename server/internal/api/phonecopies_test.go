package api

import (
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

func TestPhoneCopies(t *testing.T) {
	d, err := db.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()
	for _, x := range []struct {
		id   string
		size int64
	}{{"same", 10}, {"new", 30}, {"other", 5}} {
		if err := d.UpsertTracks([]*db.Track{{ID: x.id, Path: x.id + ".flac", Size: x.size, Title: x.id, Suffix: "flac", Quality: "cd"}}); err != nil {
			t.Fatal(err)
		}
	}
	a := &API{DB: d}
	post := func(body string) (int, string) {
		w := httptest.NewRecorder()
		a.phoneCopies(w, httptest.NewRequest("POST", "/api/phone-copies", strings.NewReader(body)), nil)
		return w.Code, w.Body.String()
	}
	code, s := post(`{"sizes":{"same":10,"new":20,"deleted":7}}`)
	if code != 200 || strings.Count(s, `"id"`) != 1 || !strings.Contains(s, `"id":"new"`) || !strings.Contains(s, `"size":30`) {
		t.Fatal(code, s)
	}
	if _, s := post(`{"sizes":{}}`); strings.TrimSpace(s) != `{"changed":[]}` {
		t.Fatal(s)
	}
	if code, _ := post(`x`); code != 400 {
		t.Fatal(code)
	}
}
