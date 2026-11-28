package subsonic

import (
	"net/http/httptest"
	"testing"
)

func TestGuardBlocksAfterTenFailures(t *testing.T) {
	g := &guard{m: map[string]*guardEntry{}}
	for i := 0; i < guardMax-1; i++ {
		g.failed("1.2.3.4")
	}
	if g.blocked("1.2.3.4") {
		t.Fatal("blocked too early")
	}
	g.failed("1.2.3.4")
	if !g.blocked("1.2.3.4") || g.blocked("5.6.7.8") {
		t.Fatal("wrong blocking")
	}
}

func TestClientIPTrustsOnlyLocalProxy(t *testing.T) {
	r := httptest.NewRequest("GET", "/", nil)
	r.RemoteAddr = "172.18.0.5:4000"
	r.Header.Set("X-Real-IP", "81.2.3.4")
	if ClientIP(r) != "81.2.3.4" {
		t.Fatal("proxy header ignored")
	}
	r.RemoteAddr = "81.9.9.9:4000"
	if ClientIP(r) != "81.9.9.9" {
		t.Fatal("outside request could pretend")
	}
}
