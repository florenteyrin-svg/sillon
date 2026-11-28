package subsonic

import (
	"log"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

// Wrong sign-ins: after guardMax failures within guardWindow, an address is refused for guardBlock, before its
// password is even looked at. The apps already signed in (with their key) are never counted as failures.
const (
	guardMax    = 10
	guardWindow = 15 * time.Minute
	guardBlock  = 15 * time.Minute
)

type guardEntry struct {
	fails        int
	first, until time.Time
}

type guard struct {
	mu sync.Mutex
	m  map[string]*guardEntry
}

var authGuard = &guard{m: map[string]*guardEntry{}}

func (g *guard) blocked(ip string) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	e := g.m[ip]
	return e != nil && time.Now().Before(e.until)
}

func (g *guard) failed(ip string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	e := g.m[ip]
	if e == nil || now.Sub(e.first) > guardWindow {
		e = &guardEntry{first: now}
		g.m[ip] = e
	}
	e.fails++
	if e.fails >= guardMax && now.After(e.until) {
		e.until = now.Add(guardBlock)
		log.Printf("security: %d wrong sign-ins from %s, blocked for %v", e.fails, ip, guardBlock)
	}
	// Forget old addresses now and then
	if len(g.m) > 10000 {
		for k, v := range g.m {
			if now.Sub(v.first) > guardWindow && now.After(v.until) {
				delete(g.m, k)
			}
		}
	}
}

func (g *guard) succeeded(ip string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if e := g.m[ip]; e != nil && now().After(e.until) {
		delete(g.m, ip)
	}
}

var now = time.Now

// ClientIP is the address of the person: behind a reverse proxy on the local network (nginx), the one it
// passes in X-Real-IP or X-Forwarded-For; a request from outside cannot pretend with these headers.
func ClientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	ip := net.ParseIP(host)
	if ip != nil && (ip.IsLoopback() || ip.IsPrivate()) {
		if v := strings.TrimSpace(r.Header.Get("X-Real-IP")); v != "" {
			return v
		}
		if v := r.Header.Get("X-Forwarded-For"); v != "" {
			parts := strings.Split(v, ",")
			return strings.TrimSpace(parts[len(parts)-1])
		}
	}
	return host
}

// PasswordCheckAllowed tells whether this address may still try a password (pages that ask for it again).
func PasswordCheckAllowed(r *http.Request) bool { return !authGuard.blocked(ClientIP(r)) }

// PasswordCheckFailed counts a wrong password typed on such a page.
func PasswordCheckFailed(r *http.Request) { authGuard.failed(ClientIP(r)) }
