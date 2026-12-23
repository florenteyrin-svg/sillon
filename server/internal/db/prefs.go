package db

import (
	"database/sql"
	"errors"
)

// UserPref returns a small setting shared by the user's apps, "" when it was never set.
func (d *DB) UserPref(user int64, key string) (string, error) {
	var v string
	err := d.QueryRow(`SELECT value FROM user_prefs WHERE user_id = ? AND key = ?`, user, key).Scan(&v)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return v, err
}

func (d *DB) SetUserPref(user int64, key, value string) error {
	_, err := d.Exec(`INSERT INTO user_prefs (user_id, key, value) VALUES (?, ?, ?)
		ON CONFLICT(user_id, key) DO UPDATE SET value = excluded.value`, user, key, value)
	return err
}
