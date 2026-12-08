// Package alacarte talks to à la carte (Apple Music downloader) on the internal Docker network,
// so the apps search and download through Sillon only: à la carte itself is never exposed.
package alacarte

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

type Client struct {
	base, user, pass string
	http             *http.Client
	mu               sync.Mutex
	cookie           string
}

func New(base, user, pass string) *Client {
	if base == "" {
		return nil
	}
	return &Client{base: strings.TrimRight(base, "/"), user: user, pass: pass, http: &http.Client{}}
}

type Error struct {
	Status  int
	Message string
}

func (e *Error) Error() string { return fmt.Sprintf("à la carte: %d %s", e.Status, e.Message) }

func (c *Client) login() error {
	body, _ := json.Marshal(map[string]string{"username": c.user, "password": c.pass})
	req, _ := http.NewRequest("POST", c.base+"/api/auth/login", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", c.base) // à la carte refuses state-changing requests from another origin
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	resp, err := c.http.Do(req.WithContext(ctx))
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return readError(resp)
	}
	var parts []string
	for _, ck := range resp.Cookies() {
		parts = append(parts, ck.Name+"="+ck.Value)
	}
	c.cookie = strings.Join(parts, "; ")
	return nil
}

func readError(resp *http.Response) error {
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	var e struct {
		Error string `json:"error"`
	}
	if json.Unmarshal(b, &e) == nil && e.Error != "" {
		return &Error{resp.StatusCode, e.Error}
	}
	return &Error{resp.StatusCode, http.StatusText(resp.StatusCode)}
}

// Do sends a request and decodes the JSON answer into out (when not nil). It signs in again once on 401.
func (c *Client) Do(method, path string, in, out any) error {
	return c.DoTimeout(20*time.Second, method, path, in, out)
}

// DoTimeout is Do with its own time limit (a big playlist takes à la carte a while to read from Apple).
// Only signing in is done one at a time: a long call never holds up the others.
func (c *Client) DoTimeout(timeout time.Duration, method, path string, in, out any) error {
	for attempt := 0; attempt < 2; attempt++ {
		c.mu.Lock()
		if c.cookie == "" && c.user != "" {
			if err := c.login(); err != nil {
				c.mu.Unlock()
				return err
			}
		}
		cookie := c.cookie
		c.mu.Unlock()
		var body io.Reader
		if in != nil {
			b, _ := json.Marshal(in)
			body = bytes.NewReader(b)
		}
		ctx, cancel := context.WithTimeout(context.Background(), timeout)
		req, _ := http.NewRequestWithContext(ctx, method, c.base+path, body)
		if in != nil {
			req.Header.Set("Content-Type", "application/json")
		}
		req.Header.Set("Origin", c.base)
		if cookie != "" {
			req.Header.Set("Cookie", cookie)
		}
		resp, err := c.http.Do(req)
		if err != nil {
			cancel()
			return err
		}
		if resp.StatusCode == 401 && attempt == 0 {
			resp.Body.Close()
			cancel()
			c.mu.Lock()
			if c.cookie == cookie {
				c.cookie = ""
			}
			c.mu.Unlock()
			continue
		}
		defer cancel()
		defer resp.Body.Close()
		if resp.StatusCode >= 300 {
			return readError(resp)
		}
		if out == nil {
			return nil
		}
		return json.NewDecoder(resp.Body).Decode(out)
	}
	return &Error{401, "sign-in refused"}
}

// Search queries the Apple Music catalog. The answer is passed through as is (albums, artists, songs, playlists).
func (c *Client) Search(q string, limit int) (map[string]any, error) {
	var out map[string]any
	path := fmt.Sprintf("/api/search?q=%s&limit=%d&types=albums,artists,songs,playlists", url.QueryEscape(q), limit)
	return out, c.Do("GET", path, nil, &out)
}

// SearchArtists looks for artists only, with a long list: a short name ("113", "Nas") is often buried
// among songs and albums in a mixed search.
func (c *Client) SearchArtists(q string) (map[string]any, error) {
	var out map[string]any
	path := fmt.Sprintf("/api/search?q=%s&limit=25&types=artists", url.QueryEscape(q))
	return out, c.Do("GET", path, nil, &out)
}

// TopSongs gives an Apple Music artist's most played songs.
func (c *Client) TopSongs(appleID string, limit int) (map[string]any, error) {
	var out map[string]any
	return out, c.Do("GET", fmt.Sprintf("/api/artist/%s/top-songs?limit=%d", url.PathEscape(appleID), limit), nil, &out)
}

// Discover gives Apple Music's charts and mood playlists (the Apple Music tab's home).
func (c *Client) Discover() (map[string]any, error) {
	var out map[string]any
	return out, c.DoTimeout(2*time.Minute, "GET", "/api/discover", nil, &out)
}

// Playlist gives an Apple Music playlist with its songs.
func (c *Client) Playlist(id string) (map[string]any, error) {
	var out map[string]any
	return out, c.Do("GET", "/api/playlist/"+url.PathEscape(id), nil, &out)
}

func (c *Client) Album(id string) (map[string]any, error) {
	var out map[string]any
	return out, c.Do("GET", "/api/album/"+url.PathEscape(id), nil, &out)
}

func (c *Client) Artist(id string) (map[string]any, error) {
	var out map[string]any
	return out, c.Do("GET", "/api/artist/"+url.PathEscape(id), nil, &out)
}

// Download queues an album, a song or a playlist.
func (c *Client) Download(kind, id, albumID string) (map[string]any, error) {
	var out map[string]any
	switch kind {
	case "album":
		return out, c.DoTimeout(3*time.Minute, "POST", "/api/download", map[string]any{"albumId": id}, &out)
	case "song":
		body := map[string]any{"songId": id}
		if albumID != "" {
			body["albumId"] = albumID
		}
		return out, c.DoTimeout(3*time.Minute, "POST", "/api/download/song", body, &out)
	case "playlist":
		return out, c.DoTimeout(5*time.Minute, "POST", "/api/download/playlist", map[string]any{"playlistId": id}, &out)
	}
	return nil, fmt.Errorf("unknown download type %q", kind)
}

// DownloadAtmos queues the Dolby Atmos version of an album: à la carte puts it in "Mes Dolby Atmos", next to
// the lossless version (it refuses when Apple has no Atmos version).
func (c *Client) DownloadAtmos(albumID string) (map[string]any, error) {
	var out map[string]any
	return out, c.DoTimeout(3*time.Minute, "POST", "/api/download", map[string]any{"albumId": albumID, "quality": "atmos"}, &out)
}

// Jobs returns the current queue and the recent history.
func (c *Client) Jobs() ([]map[string]any, error) {
	var q, h struct {
		Jobs []map[string]any `json:"jobs"`
	}
	if err := c.Do("GET", "/api/queue", nil, &q); err != nil {
		return nil, err
	}
	if err := c.Do("GET", "/api/queue/history?limit=50", nil, &h); err != nil {
		return q.Jobs, nil
	}
	seen := map[any]bool{}
	var out []map[string]any
	for _, j := range append(q.Jobs, h.Jobs...) { // queue entries first: they are the freshest
		if !seen[j["id"]] {
			seen[j["id"]] = true
			out = append(out, j)
		}
	}
	return out, nil
}

// StartStream asks à la carte to fetch a song into the stream cache (see alacarte/backend/routes/stream.mjs).
func (c *Client) StartStream(id, albumID string) (string, error) {
	var out struct {
		Status string `json:"status"`
	}
	body := map[string]any{}
	if albumID != "" {
		body["albumId"] = albumID
	}
	err := c.Do("POST", "/api/stream/song/"+url.PathEscape(id), body, &out)
	return out.Status, err
}
