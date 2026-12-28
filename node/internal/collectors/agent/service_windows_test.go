//go:build windows

package agent

import (
	"testing"
	"time"

	"golang.org/x/sys/windows/svc"
)

func TestServiceShutdownOwnership(t *testing.T) {
	for _, remote := range []bool{false, true} {
		done := make(chan struct{})
		requests := make(chan svc.ChangeRequest, 1)
		statuses := make(chan svc.Status, 5)
		stopped := false
		h := windowsServiceHandler{finished: done, onStop: func() { stopped = true; close(done) }}
		if remote {
			close(done)
		} else {
			requests <- svc.ChangeRequest{Cmd: svc.Shutdown}
		}
		exit := make(chan uint32, 1)
		go func() { _, code := h.Execute(nil, requests, statuses); exit <- code }()
		select {
		case code := <-exit:
			if code != 0 || stopped == remote {
				t.Fatalf("exit code=%d stopped=%v", code, stopped)
			}
		case <-time.After(2 * time.Second):
			t.Fatal("service did not exit")
		}
		close(statuses)
		var states []svc.State
		for st := range statuses {
			states = append(states, st.State)
		}
		if len(states) != 3 || states[0] != svc.StartPending || states[1] != svc.Running || states[2] != svc.StopPending {
			t.Fatalf("unexpected SCM transitions: %v", states)
		}
	}
}
