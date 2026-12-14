package whitelist

import "testing"

func TestAllowed(t *testing.T) {
	if !Allowed("linux", "df -PT", false) {
		t.Fatal("df should be allowed")
	}
	if Allowed("linux", "rm -rf /", false) {
		t.Fatal("rm must be rejected")
	}
	if Allowed("linux", "df -PT", true) {
		t.Fatal("sudo is limited to PRD 3.2.3")
	}
}
