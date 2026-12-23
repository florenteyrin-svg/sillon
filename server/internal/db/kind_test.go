package db

import "testing"

func TestAlbumKind(t *testing.T) {
	for _, c := range []struct{ dir, name, want string }{
		{"Mes FLAC/Albums/Rohff - La Fierté Des Nôtres/CD1", "La Fierté Des Nôtres", "album"},
		{"Mes FLAC/Singles/Rohff - Du Sale", "Du Sale", "single"},
		{"Mes MP3/Compilations/Various Artists - Taxi", "Taxi", "compilation"},
		{"Mes FLAC/Albums/X", "X - Single", "album"}, // sorted by hand: the folder decides
		{"Mes FLAC/Rohff - Du Sale", "Du Sale - Single", "single"},
		{"Mes FLAC/Rohff/Singles", "Singles", "album"}, // the album's own folder
		{"", "", "album"},
	} {
		if got := (&Album{Dir: c.dir, Name: c.name}).Kind(); got != c.want {
			t.Errorf("%s: %s, want %s", c.dir, got, c.want)
		}
	}
}
