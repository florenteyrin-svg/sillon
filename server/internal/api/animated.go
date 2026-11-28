package api

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"time"
)

// Apple's animated covers can be very large videos (up to 3840×3840, sometimes HEVC) that phones and many PCs
// cannot decode: the cover then stays still. Such a video is turned once into a 1080×1080 H.264 copy, kept in
// the data folder; videos that every device plays are served as they are.
const animatedMaxSide = 1920

var (
	animatedMu    sync.Mutex
	animatedLocks = map[string]*sync.Mutex{}
	animatedOK    = map[string]bool{} // key -> the original plays everywhere
)

func (a *API) playableAnimated(full string) (string, error) {
	st, err := os.Stat(full)
	if err != nil {
		return "", err
	}
	sum := sha1.Sum([]byte(fmt.Sprintf("%s|%d|%d", full, st.Size(), st.ModTime().UnixNano())))
	key := hex.EncodeToString(sum[:10])
	out := filepath.Join(a.Subsonic.DataDir, "animated", key+".mp4")

	animatedMu.Lock()
	if animatedOK[key] {
		animatedMu.Unlock()
		return full, nil
	}
	m := animatedLocks[key]
	if m == nil {
		m = &sync.Mutex{}
		animatedLocks[key] = m
	}
	animatedMu.Unlock()
	m.Lock()
	defer m.Unlock()

	if _, err := os.Stat(out); err == nil {
		return out, nil
	}
	codec, w, h, pix, profile := probeVideo(full)
	album := filepath.Base(filepath.Dir(filepath.Dir(full)))
	// Plain 8-bit 4:2:0 H.264 of a sensible size: the only kind every phone decodes
	if codec == "h264" && pix == "yuv420p" && w > 0 && w <= animatedMaxSide && h <= animatedMaxSide {
		log.Printf("animated cover: %s served as is (%s %s %s %dx%d)", album, codec, profile, pix, w, h)
		animatedMu.Lock()
		animatedOK[key] = true
		animatedMu.Unlock()
		return full, nil
	}
	if err := os.MkdirAll(filepath.Dir(out), 0o755); err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Minute)
	defer cancel()
	tmp := out + ".tmp.mp4"
	cmd := exec.CommandContext(ctx, "ffmpeg", "-y", "-v", "error", "-i", full, "-an",
		"-vf", "scale='min(1080,iw)':-2", "-c:v", "libx264", "-preset", "veryfast", "-crf", "22",
		"-pix_fmt", "yuv420p", "-movflags", "+faststart", tmp)
	if msg, err := cmd.CombinedOutput(); err != nil {
		os.Remove(tmp)
		return "", fmt.Errorf("ffmpeg: %v %s", err, msg)
	}
	log.Printf("animated cover: %s (%s %s %s %dx%d) made playable everywhere", album, codec, profile, pix, w, h)
	return out, os.Rename(tmp, out)
}

func probeVideo(full string) (codec string, w, h int, pix, profile string) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	b, err := exec.CommandContext(ctx, "ffprobe", "-v", "quiet", "-print_format", "json", "-select_streams", "v:0",
		"-show_entries", "stream=codec_name,width,height,pix_fmt,profile", full).Output()
	if err != nil {
		return "", 0, 0, "", ""
	}
	var p struct {
		Streams []struct {
			Codec  string `json:"codec_name"`
			Width  int    `json:"width"`
			Height int    `json:"height"`
			Pix    string `json:"pix_fmt"`
			Prof   string `json:"profile"`
		} `json:"streams"`
	}
	if json.Unmarshal(b, &p) != nil || len(p.Streams) == 0 {
		return "", 0, 0, "", ""
	}
	v := p.Streams[0]
	return v.Codec, v.Width, v.Height, v.Pix, v.Prof
}

var noAnimLogged sync.Map

// loggedNoAnim is true the first time an id without animated cover is asked (logged once).
func (a *API) loggedNoAnim(id string) bool {
	_, seen := noAnimLogged.LoadOrStore(id, true)
	return !seen
}
