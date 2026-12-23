package api

import (
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

func TestLook(t *testing.T) {
	d, err := db.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()
	if _, err := d.EnsureAdmin("a", "b"); err != nil {
		t.Fatal(err)
	}
	u, _ := d.UserByName("a")
	a := &API{DB: d}
	get := func() string {
		w := httptest.NewRecorder()
		a.lookGet(w, httptest.NewRequest("GET", "/api/look", nil), u)
		return strings.TrimSpace(w.Body.String())
	}
	if s := get(); s != `{"theme":""}` {
		t.Fatal(s)
	}
	for body, code := range map[string]int{`{"theme":"../x"}`: 400, `{}`: 400, `{"theme":"salon"}`: 200} {
		w := httptest.NewRecorder()
		a.lookSet(w, httptest.NewRequest("PUT", "/api/look", strings.NewReader(body)), u)
		if w.Code != code {
			t.Fatalf("%s: %d", body, w.Code)
		}
	}
	w := httptest.NewRecorder()
	a.lookSet(w, httptest.NewRequest("PUT", "/api/look", strings.NewReader(`{"theme":"jazz"}`)), u)
	if s := get(); s != `{"theme":"jazz"}` {
		t.Fatal(s)
	}
}
