package scanner

import "testing"

func TestInAtmosFolder(t *testing.T) {
	cases := map[string]bool{
		"Mes Dolby Atmos/Britney Spears - ...Baby One More Time/05. Britney Spears - Born to Make You Happy.m4a": true,
		"Mes FLAC/Artist - Album (Atmos)/01. Song.m4a":                                                           true,
		"Mes FLAC/Britney Spears - ...Baby One More Time (Deluxe Version)/05. Born to Make You Happy.flac":       false,
		"Mes FLAC/Atmosphere - Album/01. Atmos.flac":                                                             false,
	}
	for p, want := range cases {
		if got := InAtmosFolder(p); got != want {
			t.Errorf("%s: %v, want %v", p, got, want)
		}
	}
}

func TestLooseKey(t *testing.T) {
	a := looseKey("Britney Spears", "...Baby One More Time (Deluxe Version)")
	b := looseKey("britney spears", "...Baby One More Time")
	if a != b {
		t.Fatalf("%q != %q", a, b)
	}
	if looseKey("X", "Album - Single") != looseKey("X", "Album") {
		t.Fatal("single")
	}
	if looseKey("X", "Album 2") == looseKey("X", "Album") {
		t.Fatal("different albums")
	}
}
