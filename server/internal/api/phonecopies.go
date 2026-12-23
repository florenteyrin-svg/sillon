package api

import (
	"encoding/json"
	"net/http"

	"github.com/florenteyrin-svg/sillon/server/internal/db"
)

// phoneCopies tells which songs kept on a phone are no longer the server's file (album replaced by a better source,
// FLAC turned into an MP3...). Body: {"sizes": {id: bytes on the phone}}. Songs that left the server are not listed:
// the phone keeps them.
func (a *API) phoneCopies(w http.ResponseWriter, r *http.Request, _ *db.User) {
	var body struct {
		Sizes map[string]int64 `json:"sizes"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<20)).Decode(&body); err != nil {
		jsonError(w, http.StatusBadRequest, "liste illisible")
		return
	}
	ids := make([]string, 0, len(body.Sizes))
	for id := range body.Sizes {
		ids = append(ids, id)
	}
	list, _ := json.Marshal(ids)
	tracks, err := a.DB.QueryTracks(`WHERE t.id IN (SELECT value FROM json_each(?)) ORDER BY t.album_id, t.disc_no, t.track_no`, string(list))
	if err != nil {
		jsonError(w, http.StatusInternalServerError, err.Error())
		return
	}
	changed := []map[string]any{}
	for _, t := range tracks {
		if t.Size <= 0 || t.Size == body.Sizes[t.ID] {
			continue
		}
		changed = append(changed, map[string]any{
			"id": t.ID, "title": t.Title, "artist": t.Artist, "album": t.Album, "albumId": t.AlbumID, "artistId": t.ArtistID,
			"duration": int(t.Duration + 0.5), "track": t.TrackNo, "suffix": t.Suffix, "bitRate": t.Bitrate, "bitDepth": t.BitDepth,
			"samplingRate": t.SampleRate, "quality": t.Quality, "size": t.Size,
		})
	}
	writeJSON(w, map[string]any{"changed": changed})
}
