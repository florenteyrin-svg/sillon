package mix

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"sync/atomic"
	"time"
)

// The model of Demucs (htdemucs, by Meta) which takes a song apart: voice, drums, bass, other instruments.
// 84 MB, fetched once from its authors' server and kept with Sillon's data. No music ever leaves the server.
const modelFile = "955717e8-8726e21a.th"

var (
	modelURL = "https://dl.fbaipublicfiles.com/demucs/hybrid_transformer/" + modelFile
	modelSum = "8726e21a993978c7ba086d3872e7608d7d5bfca646ca4aca459ffda844faa8b4"
)

func (m *Mixer) hasModel() bool {
	if m.ModelDir == "" {
		return false
	}
	_, err := os.Stat(filepath.Join(m.ModelDir, modelFile))
	return err == nil
}

// Whether voices are taken apart is settled once per start of the server: the phones keep the times of the
// transitions they were given, which must not change under them.
const (
	unknown = iota // the model is on its way: no transition yet
	apart
	together
)

func (m *Mixer) waiting() bool { return m.ModelDir != "" && atomic.LoadInt32(&m.voices) == unknown }
func (m *Mixer) apart() bool   { return m.ModelDir != "" && atomic.LoadInt32(&m.voices) == apart }

func (m *Mixer) model() string {
	if m.apart() {
		return m.ModelDir
	}
	return "none"
}

// KeepModel fetches the model when it is missing. Without network the mixes are the simpler ones until the next start.
func (m *Mixer) KeepModel() {
	defer func() {
		if m.hasModel() {
			atomic.CompareAndSwapInt32(&m.voices, unknown, apart)
		}
	}()
	for wait := time.Minute; !m.hasModel(); wait = min(wait*2, 6*time.Hour) {
		err := m.fetchModel()
		if err == nil {
			log.Printf("mix: voice model fetched")
			return
		}
		log.Printf("mix: voice model not fetched, again in %s: %v", wait, err)
		atomic.CompareAndSwapInt32(&m.voices, unknown, together)
		time.Sleep(wait)
	}
}

func (m *Mixer) fetchModel() error {
	if err := os.MkdirAll(m.ModelDir, 0o755); err != nil {
		return err
	}
	client := &http.Client{Timeout: 30 * time.Minute}
	res, err := client.Get(modelURL)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("%s", res.Status)
	}
	p := filepath.Join(m.ModelDir, modelFile)
	f, err := os.Create(p + ".tmp")
	if err != nil {
		return err
	}
	defer os.Remove(p + ".tmp")
	h := sha256.New()
	_, err = io.Copy(io.MultiWriter(f, h), res.Body)
	if e := f.Close(); err == nil {
		err = e
	}
	if err != nil {
		return err
	}
	if hex.EncodeToString(h.Sum(nil)) != modelSum {
		return fmt.Errorf("not the expected file")
	}
	return os.Rename(p+".tmp", p)
}
