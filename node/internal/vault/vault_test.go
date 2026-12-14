package vault

import (
	"path/filepath"
	"testing"
)

func TestRoundTrip(t *testing.T) {
	v, err := Open(filepath.Join(t.TempDir(), "master.key"))
	if err != nil {
		t.Fatal(err)
	}
	s, err := v.Seal([]byte("readonly-password"))
	if err != nil {
		t.Fatal(err)
	}
	p, err := v.Open(s)
	if err != nil || string(p) != "readonly-password" {
		t.Fatalf("got %q %v", p, err)
	}
}
