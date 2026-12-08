package api

import (
	"bytes"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// MiniDisc (NetMD) sending, used by the Windows app. A NetMD recorder takes:
//   - SP: plain 16-bit big-endian stereo PCM at 44.1 kHz (the recorder encodes it itself);
//   - LP2 / LP4: ATRAC3 frames already encoded (132 kb/s or 66 kb/s), made here with atracdenc.
//
// The answer is the raw bytes the recorder expects, without any container.
// The same route gives audio CD data (mode=cd) for the Windows app's CD burning.

var mdSlots = make(chan struct{}, 2) // at most 2 encodings at once (an album is sent song by song)

func (a *API) minidiscEncode(w http.ResponseWriter, r *http.Request, u *db.User) {
	mode := r.Form.Get("mode")
	if mode != "sp" && mode != "lp2" && mode != "lp4" && mode != "cd" {
		jsonError(w, http.StatusBadRequest, "mode must be sp, lp2, lp4 or cd")
		return
	}
	t, err := a.Subsonic.DB.TrackByID(r.Form.Get("id"))
	if err != nil || t == nil {
		jsonError(w, http.StatusNotFound, "song not found")
		return
	}
	full := filepath.Join(a.Subsonic.MusicDir, filepath.FromSlash(t.Path))

	select {
	case mdSlots <- struct{}{}:
	case <-r.Context().Done():
		return
	}
	defer func() { <-mdSlots }()

	dir, err := os.MkdirTemp("", "sillon-md-")
	if err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer os.RemoveAll(dir)

	out, err := encodeForMiniDisc(r, full, mode, dir)
	if err != nil {
		if r.Context().Err() == nil {
			log.Printf("minidisc %s (%s): %v", full, mode, err)
			jsonError(w, http.StatusInternalServerError, err.Error())
		}
		return
	}
	f, err := os.Open(out)
	if err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer f.Close()
	st, _ := f.Stat()
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Length", strconv.FormatInt(st.Size(), 10))
	w.Header().Set("X-Sillon-MD-Mode", mode)
	io.Copy(w, f)
}

func encodeForMiniDisc(r *http.Request, full, mode, dir string) (string, error) {
	ctx := r.Context()
	run := func(name string, args ...string) error {
		cmd := exec.CommandContext(ctx, name, args...)
		var stderr bytes.Buffer
		cmd.Stderr = &stderr
		cmd.Stdout = io.Discard
		if err := cmd.Run(); err != nil {
			msg := stderr.String()
			if len(msg) > 400 {
				msg = msg[len(msg)-400:]
			}
			return fmt.Errorf("%s: %v %s", name, err, msg)
		}
		return nil
	}
	base := []string{"-v", "error", "-nostdin", "-i", full, "-map", "0:a:0", "-vn", "-ar", "44100", "-ac", "2"}
	if mode == "cd" {
		// Audio CD: 16-bit little-endian stereo PCM at 44.1 kHz, dithered when the file has more bits
		out := filepath.Join(dir, "track.pcm")
		return out, run("ffmpeg", append(base, "-af", "aresample=44100:dither_method=triangular", "-c:a", "pcm_s16le", "-f", "s16le", out)...)
	}
	if mode == "sp" {
		out := filepath.Join(dir, "track.pcm")
		return out, run("ffmpeg", append(base, "-c:a", "pcm_s16be", "-f", "s16be", out)...)
	}
	wav := filepath.Join(dir, "track.wav")
	if err := run("ffmpeg", append(base, "-c:a", "pcm_s16le", "-f", "wav", wav)...); err != nil {
		return "", err
	}
	codec := "atrac3"
	if mode == "lp4" {
		codec = "atrac3_lp4"
	}
	out := filepath.Join(dir, "track.raw")
	return out, run("atracdenc", "-e", codec, "--container", "raw", "-i", wav, "-o", out)
}
