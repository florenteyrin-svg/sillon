package db

import (
	"bufio"
	"database/sql"
	"encoding/json"
	"os"
	"path"
	"strings"
	"time"
)

// A song's id comes from its path. When another program (Spiral) sorts the folders or turns a FLAC into an MP3, the
// song must stay the same one for the user: favourites, playlists, plays, queues and the copies kept on the phones
// all hold its id. So the songs that leave the index are remembered for a while ("gone"), and a file that appears
// elsewhere and is the same song takes the old id back ("moved" keeps it for the next readings of that path).

// goneFor: how long a song that left can be recognised.
const goneFor = 90 * 24 * time.Hour

// freshFor: only files indexed this recently before the song left can be its new place (they may be copied first and
// deleted after); an older one is a duplicate that was already there, with an id of its own.
const freshFor = 7 * 24 * time.Hour

const rememberGone = `INSERT OR REPLACE INTO gone_tracks (id, path, size, title, artist, album, disc_no, track_no, duration, created_at, gone_at)
	SELECT id, path, size, title, artist, album, disc_no, track_no, duration, created_at, CAST(strftime('%s','now') AS INTEGER) FROM tracks WHERE `

type goneTrack struct {
	id, path, title, artist, album string
	size, createdAt, goneAt        int64
	disc, no                       int
	duration                       float64
}

func fold(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

func songKey(title, artist string) string { return fold(artist) + "\x00" + fold(title) }

// sameSong: what a move or a conversion keeps. The album's artist is not compared (compilations get theirs fixed).
func (g *goneTrack) sameSong(t *goneTrack) bool {
	d := g.duration - t.duration
	return fold(g.album) == fold(t.album) && max(g.disc, 1) == max(t.disc, 1) && g.no == t.no && d < 3 && d > -3
}

// ReadMoves reads the list a sorting program leaves in the music folder: one {"from": ..., "to": ...} per line, paths
// relative to the music folder. Unreadable lines are skipped.
func ReadMoves(file string) map[string]string {
	f, err := os.Open(file)
	if err != nil {
		return nil
	}
	defer f.Close()
	clean := func(p string) string {
		return strings.TrimPrefix(path.Clean("/"+strings.ReplaceAll(p, `\`, "/")), "/")
	}
	moves := map[string]string{}
	sc := bufio.NewScanner(f)
	sc.Buffer(nil, 1<<20)
	for sc.Scan() {
		var m struct{ From, To string }
		if json.Unmarshal([]byte(strings.TrimPrefix(sc.Text(), "\ufeff")), &m) == nil && m.From != "" && m.To != "" {
			moves[clean(m.From)] = clean(m.To)
		}
	}
	return moves
}

// KeepMoves stores announced moves, so that the file they came from can go. They are kept as long as a song that left
// can be recognised.
func (d *DB) KeepMoves(moves map[string]string) error {
	tx, err := d.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	now := time.Now()
	if _, err := tx.Exec(`DELETE FROM move_list WHERE at < ?`, now.Add(-goneFor).Unix()); err != nil {
		return err
	}
	for from, to := range moves {
		if _, err := tx.Exec(`INSERT OR REPLACE INTO move_list (from_path, to_path, at) VALUES (?, ?, ?)`, from, to, now.Unix()); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// KeptMoves returns the stored moves.
func (d *DB) KeptMoves() map[string]string {
	moves := map[string]string{}
	rows, err := d.Query(`SELECT from_path, to_path FROM move_list`)
	if err != nil {
		return moves
	}
	defer rows.Close()
	for rows.Next() {
		var from, to string
		if rows.Scan(&from, &to) == nil {
			moves[from] = to
		}
	}
	return moves
}

// FollowMoves gives their id back to the songs that changed place, and returns how many. To call after the index was
// updated and before RefreshAggregates. moves may be nil: the songs are then recognised by what they are.
func (d *DB) FollowMoves(moves func() map[string]string) (int, error) {
	var announced map[string]string
	if moves != nil { // read before the transaction: the list may come from the database itself
		announced = moves()
	}
	tx, err := d.Begin()
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	now := time.Now()
	for _, q := range []string{
		`DELETE FROM gone_tracks WHERE gone_at < ?1`,
		// Back at the same place (disk unmounted for a while): only its date has to be put right
		`UPDATE tracks SET created_at = (SELECT g.created_at FROM gone_tracks g WHERE g.id = tracks.id)
			WHERE ?1 > 0 AND id IN (SELECT id FROM gone_tracks)`,
		`DELETE FROM gone_tracks WHERE ?1 > 0 AND id IN (SELECT id FROM tracks)`,
	} {
		if _, err := tx.Exec(q, now.Add(-goneFor).Unix()); err != nil {
			return 0, err
		}
	}
	read := func(q string, args ...any) ([]*goneTrack, error) {
		rows, err := tx.Query(q, args...)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		var out []*goneTrack
		for rows.Next() {
			g := &goneTrack{}
			if err := rows.Scan(&g.id, &g.path, &g.size, &g.title, &g.artist, &g.album, &g.disc, &g.no, &g.duration, &g.createdAt, &g.goneAt); err != nil {
				return nil, err
			}
			out = append(out, g)
		}
		return out, rows.Err()
	}
	gone, err := read(`SELECT id, path, size, title, artist, album, disc_no, track_no, duration, created_at, gone_at FROM gone_tracks ORDER BY gone_at DESC`)
	if err != nil || len(gone) == 0 {
		if err == nil {
			err = tx.Commit()
		}
		return 0, err
	}
	oldest := gone[len(gone)-1].goneAt - int64(freshFor.Seconds())
	fresh, err := read(`SELECT id, path, size, title, artist, album, disc_no, track_no, duration, created_at, 0 FROM tracks WHERE created_at >= ?`, oldest)
	if err != nil {
		return 0, err
	}
	byPath, bySong := map[string]*goneTrack{}, map[string][]*goneTrack{}
	for _, t := range fresh {
		byPath[t.path] = t
		k := songKey(t.title, t.artist)
		bySong[k] = append(bySong[k], t)
	}
	var list map[string]string
	if moves != nil && len(fresh) > 0 {
		list = announced
	}
	taken := map[*goneTrack]bool{}
	find := func(g *goneTrack) *goneTrack {
		// The list first, step by step when a file moved several times
		for p, i := g.path, 0; i < 20; i++ {
			next, ok := list[p]
			if !ok {
				break
			}
			if t := byPath[next]; t != nil && !taken[t] {
				return t
			}
			p = next
		}
		var best *goneTrack
		for _, t := range bySong[songKey(g.title, g.artist)] {
			if taken[t] || t.createdAt < g.goneAt-int64(freshFor.Seconds()) || !g.sameSong(t) {
				continue
			}
			if best == nil || (t.size == g.size && best.size != g.size) {
				best = t
			}
		}
		return best
	}
	used, err := usedIDs(tx)
	if err != nil {
		return 0, err
	}
	n := 0
	for _, g := range gone {
		t := find(g)
		if t == nil {
			continue
		}
		taken[t] = true
		if used[t.id] {
			if err := mergeUserData(tx, t.id, g.id); err != nil {
				return 0, err
			}
		}
		for _, q := range []struct {
			sql  string
			args []any
		}{
			{`UPDATE tracks SET id = ?, created_at = ? WHERE path = ?`, []any{g.id, g.createdAt, t.path}},
			{`DELETE FROM moved_tracks WHERE id = ?`, []any{g.id}},
			{`INSERT OR REPLACE INTO moved_tracks (path, id) VALUES (?, ?)`, []any{t.path, g.id}},
			{`DELETE FROM gone_tracks WHERE id = ?`, []any{g.id}},
		} {
			if _, err := tx.Exec(q.sql, q.args...); err != nil {
				return 0, err
			}
		}
		n++
	}
	return n, tx.Commit()
}

// usedIDs lists the songs the user did something with.
func usedIDs(tx *sql.Tx) (map[string]bool, error) {
	rows, err := tx.Query(`SELECT item_id FROM stars UNION SELECT track_id FROM plays UNION SELECT track_id FROM playlist_tracks UNION SELECT track_ids FROM play_queues`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	used := map[string]bool{}
	for rows.Next() {
		var ids string
		if err := rows.Scan(&ids); err != nil {
			return nil, err
		}
		for _, id := range strings.Split(ids, ",") {
			used[id] = true
		}
	}
	return used, rows.Err()
}

type execer interface {
	Exec(query string, args ...any) (sql.Result, error)
}

// keepID gives a file the id kept for its path. A file put where a moved song used to be gets an id of its own.
func keepID(tx *sql.Tx, t *Track) error {
	var id string
	err := tx.QueryRow(`SELECT id FROM moved_tracks WHERE path = ?`, t.Path).Scan(&id)
	if err == nil {
		t.ID = id
		return nil
	}
	if err != sql.ErrNoRows {
		return err
	}
	var other string
	err = tx.QueryRow(`SELECT path FROM tracks WHERE id = ? AND path != ?`, t.ID, t.Path).Scan(&other)
	if err == sql.ErrNoRows {
		return nil
	}
	if err != nil {
		return err
	}
	t.ID = ExactID("tr-", t.Path, "again")
	_, err = tx.Exec(`INSERT INTO moved_tracks (path, id) VALUES (?, ?)`, t.Path, t.ID)
	return err
}

// mergeUserData adds what the user did with one id (a few plays before it was recognised) to another.
func mergeUserData(tx execer, from, to string) error {
	for _, q := range []string{
		`INSERT INTO stars (user_id, item_id, created_at) SELECT user_id, ?2, created_at FROM stars WHERE item_id = ?1
			ON CONFLICT (user_id, item_id) DO UPDATE SET created_at = MIN(created_at, excluded.created_at)`,
		`DELETE FROM stars WHERE item_id = ?1 AND ?2 != ''`,
		`INSERT INTO plays (user_id, track_id, count, last_played, imported) SELECT user_id, ?2, count, last_played, imported FROM plays WHERE track_id = ?1
			ON CONFLICT (user_id, track_id) DO UPDATE SET count = count + excluded.count,
			last_played = MAX(last_played, excluded.last_played), imported = MAX(imported, excluded.imported)`,
		`DELETE FROM plays WHERE track_id = ?1 AND ?2 != ''`,
		`UPDATE playlist_tracks SET track_id = ?2 WHERE track_id = ?1`,
		`UPDATE play_queues SET track_ids = REPLACE(track_ids, ?1, ?2), current = REPLACE(current, ?1, ?2) WHERE INSTR(track_ids, ?1) > 0`,
	} {
		if _, err := tx.Exec(q, from, to); err != nil {
			return err
		}
	}
	return nil
}

// ReadIDs puts the ids of the index on tracks just written.
func (d *DB) ReadIDs(tracks []*Track) {
	for _, t := range tracks {
		d.QueryRow(`SELECT id FROM tracks WHERE path = ?`, t.Path).Scan(&t.ID)
	}
}
