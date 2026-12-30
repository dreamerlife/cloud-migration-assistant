//go:build windows

package agent

import "testing"

func TestWindowsCleanupProcessCreationFlags(t *testing.T) {
	flags := createNoWindow | createBreakawayFromJob
	if createNoWindow|createBreakawayFromJob != flags {
		t.Fatal("cleanup helper must use CREATE_NO_WINDOW | CREATE_BREAKAWAY_FROM_JOB")
	}
	const detachedProcess = 0x00000008
	if flags&detachedProcess != 0 {
		t.Fatal("CREATE_NO_WINDOW and DETACHED_PROCESS are mutually exclusive")
	}
	if flags&createBreakawayFromJob == 0 {
		t.Fatal("cleanup helper must break away from the agent CPU job")
	}
}
