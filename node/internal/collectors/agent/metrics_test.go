//go:build linux || darwin

package agent

import "testing"

func TestDiskUsagePercent(t *testing.T) {
	pct := DiskUsagePercent("/")
	if pct < 0 || pct > 100 {
		t.Fatalf("DiskUsagePercent(/) = %v, want 0..100", pct)
	}
	if got := DiskUsagePercent(""); got < 0 || got > 100 {
		t.Fatalf("DiskUsagePercent(empty) = %v, want 0..100", got)
	}
}
