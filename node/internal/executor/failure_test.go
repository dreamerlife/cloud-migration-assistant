package executor

import (
	"context"
	"errors"
	"net"
	"os"
	"sync"
	"syscall"
	"testing"
	"time"
)

func TestSixFailureClassesClassification(t *testing.T) {
	cases := []struct {
		name   string
		err    error
		expect FailureReason
	}{
		{"credential_invalid", NewFailure(ReasonCredentialInvalid, errors.New("authentication failed")),
			ReasonCredentialInvalid},
		{"network_unreachable", &net.OpError{Op: "dial", Net: "tcp", Err: syscall.ENETUNREACH},
			ReasonNetworkUnreachable},
		{"connect_timeout", context.DeadlineExceeded, ReasonConnectTimeout},
		{"permission_denied", os.ErrPermission, ReasonPermissionDenied},
		{"winrm_disabled", NewFailure(ReasonWinRMDisabled, errors.New("connection refused")),
			ReasonWinRMDisabled},
		{"os_unsupported", NewFailure(ReasonOSUnsupported, errors.New("target is not linux")),
			ReasonOSUnsupported},
	}
	canonical := map[FailureReason]bool{}
	for _, reason := range CanonicalFailureReasons() {
		canonical[reason] = true
	}
	if len(canonical) != 6 {
		t.Fatalf("expected 6 canonical failure reasons, got %v", CanonicalFailureReasons())
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			collector := &fakeCollector{
				openFn: func(context.Context, Request) (Session, error) { return nil, tc.err },
				collectFn: func(context.Context, Request, Session, CommandRunner) (CollectResult, error) {
					return CollectResult{}, nil
				},
			}
			reporter := &fakeReporter{}
			summary := New(collector, reporter, Options{}).Run(context.Background(), taskWith("10.0.0.1"))
			if !canonical[tc.expect] {
				t.Fatalf("expected reason %s not in canonical six", tc.expect)
			}
			if summary.Status != StatusFailed || len(summary.Failures) != 1 ||
				summary.Failures[0].Reason != string(tc.expect) {
				t.Fatalf("classification mismatch: %+v", summary)
			}
			found := false
			for _, msg := range reporter.messages() {
				if event := msg.GetTaskEvent(); event != nil && event.GetStatus() == StatusFailed {
					for _, failure := range event.GetFailures() {
						if failure.GetReason() == string(tc.expect) && failure.GetTarget() == "10.0.0.1" {
							found = true
						}
					}
				}
			}
			if !found {
				t.Fatalf("TaskEvent failures missing reason %s", tc.expect)
			}
		})
	}
}

func TestRetryOnlyFailedHosts(t *testing.T) {
	var mu sync.Mutex
	calls := map[string]int{}
	collector := &fakeCollector{
		openFn: func(context.Context, Request) (Session, error) {
			return &fakeSession{os: "linux"}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			mu.Lock()
			calls[req.Target]++
			call := calls[req.Target]
			mu.Unlock()
			if req.Target == "bad" && call == 1 {
				return CollectResult{}, NewFailure(ReasonNetworkUnreachable, errors.New("network unreachable"))
			}
			return CollectResult{Hosts: []HostRecord{{IP: req.Target, Hostname: req.Target, Source: "ssh"}}}, nil
		},
	}
	exec := New(collector, &fakeReporter{}, Options{})
	task := taskWith("good1", "bad", "good2")
	first := exec.Run(context.Background(), task)
	if first.Failed != 1 || len(first.Failures) != 1 || first.Failures[0].Target != "bad" {
		t.Fatalf("unexpected first run: %+v", first)
	}
	retry := RetryTask(task, first)
	retry.TaskID = "task-1-retry"
	if len(retry.Targets) != 1 || retry.Targets[0] != "bad" {
		t.Fatalf("retry should contain only failed host, got %v", retry.Targets)
	}
	second := exec.Run(context.Background(), retry)
	if second.Status != StatusCompleted || second.Completed != 1 || second.Failed != 0 {
		t.Fatalf("unexpected retry run: %+v", second)
	}
	mu.Lock()
	defer mu.Unlock()
	if calls["good1"] != 1 || calls["good2"] != 1 || calls["bad"] != 2 {
		t.Fatalf("retry scope mismatch: %v", calls)
	}
	if targets := first.FailedTargets(); len(targets) != 1 || targets[0] != "bad" {
		t.Fatalf("FailedTargets = %v", targets)
	}
}

type memoryCheckpointStore struct {
	mu   sync.Mutex
	data map[string]Checkpoint
}

func (s *memoryCheckpointStore) LoadCheckpoint(taskID string) (Checkpoint, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	cp, ok := s.data[taskID]
	if !ok {
		return Checkpoint{}, false, nil
	}
	cp.Completed = append([]string(nil), cp.Completed...)
	return cp, true, nil
}

func (s *memoryCheckpointStore) SaveCheckpoint(cp Checkpoint) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.data == nil {
		s.data = map[string]Checkpoint{}
	}
	cp.Completed = append([]string(nil), cp.Completed...)
	s.data[cp.TaskID] = cp
	return nil
}

func (s *memoryCheckpointStore) DeleteCheckpoint(taskID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.data, taskID)
	return nil
}

func TestCheckpointResumeSkipsCompletedHosts(t *testing.T) {
	store := &memoryCheckpointStore{data: map[string]Checkpoint{}}
	var mu sync.Mutex
	calls := map[string]int{}
	collector := &fakeCollector{
		openFn: func(context.Context, Request) (Session, error) {
			return &fakeSession{os: "linux"}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			mu.Lock()
			calls[req.Target]++
			call := calls[req.Target]
			mu.Unlock()
			if req.Target == "h1" {
				return CollectResult{Hosts: []HostRecord{{IP: "h1", Hostname: "h1", Source: "ssh"}}}, nil
			}
			if call == 1 {
				<-ctx.Done()
				return CollectResult{}, ctx.Err()
			}
			return CollectResult{Hosts: []HostRecord{{IP: req.Target, Hostname: req.Target, Source: "ssh"}}}, nil
		},
	}
	exec := New(collector, &fakeReporter{}, Options{
		Concurrency: 3, HostTimeout: 5 * time.Second, Checkpoints: store, Logf: t.Logf,
	})
	task := taskWith("h1", "h2", "h3")

	ctx1, cancel := context.WithCancel(context.Background())
	done := make(chan Summary, 1)
	go func() { done <- exec.Run(ctx1, task) }()

	deadline := time.Now().Add(3 * time.Second)
	for {
		cp, found, _ := store.LoadCheckpoint(task.TaskID)
		if found && len(cp.Completed) == 1 && cp.Completed[0] == "h1" {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("checkpoint did not record completed h1")
		}
		time.Sleep(10 * time.Millisecond)
	}
	cancel()
	first := <-done
	if first.Status != StatusCancelled || len(first.Failures) != 0 || first.Completed != 1 {
		t.Fatalf("unexpected interrupted run: %+v", first)
	}
	cp, found, err := store.LoadCheckpoint(task.TaskID)
	if err != nil || !found || len(cp.Completed) != 1 || cp.Completed[0] != "h1" {
		t.Fatalf("checkpoint should keep h1 after cancel: %+v found=%v err=%v", cp, found, err)
	}

	second := exec.Run(context.Background(), task)
	if second.Status != StatusCompleted || second.Completed != 3 || second.Failed != 0 {
		t.Fatalf("unexpected resumed run: %+v", second)
	}
	mu.Lock()
	if calls["h1"] != 1 || calls["h2"] != 2 || calls["h3"] != 2 {
		t.Fatalf("resume should skip h1 and retry unfinished hosts: %v", calls)
	}
	mu.Unlock()
	if _, found, _ := store.LoadCheckpoint(task.TaskID); found {
		t.Fatal("checkpoint should be deleted after task completed")
	}
}
