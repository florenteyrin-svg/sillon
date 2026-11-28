package api

import (
	"encoding/json"
	"net/http"
	"sort"
	"sync"
	"time"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// "Appareils": every Sillon app that is open (phone, PC) reports what it plays, and waits for commands
// from the others (play, pause, next, seek, or a whole queue to play). Like Spotify Connect, through
// the server: the apps never need to reach each other. Kept in memory: a device not heard from for
// a minute is gone.

type device struct {
	ID     string          `json:"id"`
	Name   string          `json:"name"`
	Kind   string          `json:"kind"` // android, windows
	State  json.RawMessage `json:"state,omitempty"`
	SeenAt int64           `json:"seenAt"`

	user int64
	cmds chan json.RawMessage
}

type deviceHub struct {
	mu      sync.Mutex
	devices map[string]*device // by device id
}

var devices = &deviceHub{devices: map[string]*device{}}

const deviceGone = time.Minute

func (h *deviceHub) get(u *db.User, id, name, kind string) *device {
	h.mu.Lock()
	defer h.mu.Unlock()
	d := h.devices[id]
	if d == nil || d.user != u.ID {
		d = &device{ID: id, user: u.ID, cmds: make(chan json.RawMessage, 16)}
		h.devices[id] = d
	}
	if name != "" {
		d.Name = name
	}
	if kind != "" {
		d.Kind = kind
	}
	d.SeenAt = time.Now().Unix()
	return d
}

func validDeviceID(id string) bool {
	if len(id) < 8 || len(id) > 64 {
		return false
	}
	for _, r := range id {
		if !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-') {
			return false
		}
	}
	return true
}

// deviceState: POST /api/devices/{id}/state {"name","kind","state":{...}}: what this device plays now.
func (a *API) deviceState(w http.ResponseWriter, r *http.Request, u *db.User) {
	id := r.PathValue("id")
	if !validDeviceID(id) {
		jsonError(w, 400, "bad device id")
		return
	}
	var b struct {
		Name  string          `json:"name"`
		Kind  string          `json:"kind"`
		State json.RawMessage `json:"state"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 512<<10)).Decode(&b); err != nil {
		jsonError(w, 400, "bad state")
		return
	}
	d := devices.get(u, id, b.Name, b.Kind)
	devices.mu.Lock()
	d.State = b.State
	devices.mu.Unlock()
	writeJSON(w, map[string]any{"ok": true})
}

// deviceCommands: GET /api/devices/{id}/commands: waits up to 25 s for commands sent to this device.
func (a *API) deviceCommands(w http.ResponseWriter, r *http.Request, u *db.User) {
	id := r.PathValue("id")
	if !validDeviceID(id) {
		jsonError(w, 400, "bad device id")
		return
	}
	d := devices.get(u, id, r.URL.Query().Get("name"), r.URL.Query().Get("kind"))
	var out []json.RawMessage
	select {
	case c := <-d.cmds:
		out = append(out, c)
	case <-time.After(25 * time.Second):
	case <-r.Context().Done():
		return
	}
	for more := true; more; {
		select {
		case c := <-d.cmds:
			out = append(out, c)
		default:
			more = false
		}
	}
	devices.get(u, id, "", "")
	if out == nil {
		out = []json.RawMessage{}
	}
	writeJSON(w, map[string]any{"commands": out})
}

// deviceList: GET /api/devices: the user's devices seen in the last minute, with what they play.
func (a *API) deviceList(w http.ResponseWriter, r *http.Request, u *db.User) {
	devices.mu.Lock()
	now := time.Now().Unix()
	list := []*device{}
	for id, d := range devices.devices {
		if now-d.SeenAt > int64(deviceGone.Seconds()) {
			delete(devices.devices, id)
			continue
		}
		if d.user == u.ID {
			list = append(list, d)
		}
	}
	out, _ := json.Marshal(list)
	devices.mu.Unlock()
	sort.Slice(list, func(i, j int) bool { return list[i].Name < list[j].Name })
	var sorted []map[string]any
	json.Unmarshal(out, &sorted)
	writeJSON(w, map[string]any{"devices": sorted})
}

// deviceSend: POST /api/devices/{id}/command {"action": "play"|"pause"|"next"|"previous"|"seek"|"load", ...}.
func (a *API) deviceSend(w http.ResponseWriter, r *http.Request, u *db.User) {
	var cmd json.RawMessage
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&cmd); err != nil {
		jsonError(w, 400, "bad command")
		return
	}
	devices.mu.Lock()
	d := devices.devices[r.PathValue("id")]
	devices.mu.Unlock()
	if d == nil || d.user != u.ID || time.Now().Unix()-d.SeenAt > int64(deviceGone.Seconds()) {
		jsonError(w, 404, "appareil hors ligne")
		return
	}
	select {
	case d.cmds <- cmd:
		writeJSON(w, map[string]any{"ok": true})
	default:
		jsonError(w, 503, "appareil occupé")
	}
}
