package executor

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

type failedUpload struct{ fakeReporter }

func (r *failedUpload) Enqueue(body *nodev1.NodeMessage) (uint64, error) {
	if body.GetHostBatch() != nil {
		return 0, errors.New("queue unavailable")
	}
	return r.fakeReporter.Enqueue(body)
}

func TestHostUploadFailureDoesNotCompleteTarget(t *testing.T) {
	collector := &fakeCollector{
		openFn: func(context.Context, Request) (Session, error) { return &fakeSession{os: "linux"}, nil },
		collectFn: func(context.Context, Request, Session, CommandRunner) (CollectResult, error) {
			return CollectResult{Hosts: []HostRecord{{IP: "host", Source: "ssh"}}}, nil
		},
	}
	summary := New(collector, &failedUpload{}, Options{Checkpoints: &memoryCheckpointStore{}}).Run(context.Background(), taskWith("host"))
	if summary.Status != StatusFailed || summary.Completed != 0 || summary.Failed != 1 {
		t.Fatalf("lost result counted as success: %+v", summary)
	}
}

type fakeReporter struct {
	mu   sync.Mutex
	msgs []*nodev1.NodeMessage
}

func (f *fakeReporter) Enqueue(body *nodev1.NodeMessage) (uint64, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.msgs = append(f.msgs, body)
	return uint64(len(f.msgs)), nil
}

func (f *fakeReporter) messages() []*nodev1.NodeMessage {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]*nodev1.NodeMessage(nil), f.msgs...)
}

type fakeSession struct {
	os         string
	execFn     func(ctx context.Context, command string, sudo bool) (CommandResult, error)
	closeCount *atomic.Int32
}

func (s *fakeSession) OS() string { return s.os }

func (s *fakeSession) Exec(ctx context.Context, command string, sudo bool) (CommandResult, error) {
	if s.execFn != nil {
		return s.execFn(ctx, command, sudo)
	}
	return CommandResult{}, nil
}

func (s *fakeSession) Close() error {
	if s.closeCount != nil {
		s.closeCount.Add(1)
	}
	return nil
}

type trackedSession struct {
	Session
	active *atomic.Int32
}

func (t *trackedSession) Close() error {
	t.active.Add(-1)
	return t.Session.Close()
}

type fakeCollector struct {
	openFn    func(ctx context.Context, req Request) (Session, error)
	collectFn func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error)
	active    atomic.Int32
	maxActive atomic.Int32
}

func (c *fakeCollector) trackMax() {
	n := c.active.Add(1)
	for {
		old := c.maxActive.Load()
		if n <= old || c.maxActive.CompareAndSwap(old, n) {
			return
		}
	}
}

func (c *fakeCollector) Open(ctx context.Context, req Request) (Session, error) {
	c.trackMax()
	session, err := c.openFn(ctx, req)
	if err != nil {
		c.active.Add(-1)
		return nil, err
	}
	return &trackedSession{Session: session, active: &c.active}, nil
}

func (c *fakeCollector) Collect(ctx context.Context, req Request, session Session,
	exec CommandRunner) (CollectResult, error) {
	return c.collectFn(ctx, req, session, exec)
}

func taskWith(targets ...string) Task {
	return Task{
		TaskID:    "task-1",
		ProjectID: "project-1",
		Method:    "ssh",
		Targets:   targets,
		Operator:  "user-1",
	}
}

func TestRunTwoHundredSimulatedHostsWithinTwoMinutes(t *testing.T) {
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			return &fakeSession{
				os: "linux",
				execFn: func(ctx context.Context, command string, sudo bool) (CommandResult, error) {
					return CommandResult{Stdout: []byte(req.Target)}, nil
				},
			}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			if _, err := exec.Run(ctx, "hostname", false); err != nil {
				return CollectResult{}, err
			}
			time.Sleep(20 * time.Millisecond)
			return CollectResult{Hosts: []HostRecord{{
				IP: req.Target, Hostname: "host-" + req.Target, Source: "ssh",
				PayloadJSON: []byte(`{"ok":true}`), CollectedAt: time.Unix(1700000000, 0),
			}}}, nil
		},
	}
	reporter := &fakeReporter{}
	exec := New(collector, reporter, Options{HostTimeout: 5 * time.Second})
	targets := make([]string, 0, 200)
	for i := 1; i <= 200; i++ {
		targets = append(targets, fmt.Sprintf("10.0.0.%d", i))
	}
	task := taskWith(targets...)

	start := time.Now()
	summary := exec.Run(context.Background(), task)
	elapsed := time.Since(start)

	if elapsed > 2*time.Minute {
		t.Fatalf("200 hosts took %s, want <= 2m", elapsed)
	}
	if summary.Status != StatusCompleted || summary.Completed != 200 || summary.Failed != 0 {
		t.Fatalf("unexpected summary: %+v", summary)
	}
	if summary.Hosts != 200 || summary.Audits != 200 {
		t.Fatalf("expected 200 hosts and 200 audits, got %+v", summary)
	}
	if max := collector.maxActive.Load(); max > DefaultConcurrency {
		t.Fatalf("max concurrency = %d, want <= %d", max, DefaultConcurrency)
	} else if max < 2 {
		t.Fatalf("expected concurrent execution, max concurrency = %d", max)
	}

	var auditBatches, hostBatches, finalEvents int
	for _, msg := range reporter.messages() {
		if msg.GetAuditBatch() != nil {
			auditBatches++
			for _, item := range msg.GetAuditBatch().GetItems() {
				if item.GetCommand() != "hostname" || item.GetResult() != AuditResultOK ||
					item.GetOperator() != "user-1" || item.GetTs() == 0 {
					t.Fatalf("unexpected audit entry: %+v", item)
				}
			}
		}
		if msg.GetHostBatch() != nil {
			hostBatches++
		}
		if event := msg.GetTaskEvent(); event != nil && event.GetStatus() == StatusCompleted &&
			event.GetPercent() == 100 {
			finalEvents++
		}
	}
	if auditBatches != 200 || hostBatches != 200 || finalEvents != 1 {
		t.Fatalf("batches audit=%d host=%d final=%d", auditBatches, hostBatches, finalEvents)
	}
}

func TestWhitelistDeniedIsRecordedAndNeverExecuted(t *testing.T) {
	var executed atomic.Int32
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			return &fakeSession{
				os: "linux",
				execFn: func(ctx context.Context, command string, sudo bool) (CommandResult, error) {
					executed.Add(1)
					return CommandResult{}, nil
				},
			}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			_, err := exec.Run(ctx, "rm -rf /", false)
			if err == nil {
				t.Fatal("expected denied command to fail")
			}
			return CollectResult{}, err
		},
	}
	reporter := &fakeReporter{}
	exec := New(collector, reporter, Options{})
	summary := exec.Run(context.Background(), taskWith("10.0.0.1"))

	if summary.Status != StatusFailed || summary.Failed != 1 {
		t.Fatalf("unexpected summary: %+v", summary)
	}
	if len(summary.Failures) != 1 || summary.Failures[0].Reason != string(ReasonPermissionDenied) {
		t.Fatalf("expected permission_denied failure, got %+v", summary.Failures)
	}
	if executed.Load() != 0 {
		t.Fatal("denied command must never reach the transport")
	}
	foundDenied := false
	for _, msg := range reporter.messages() {
		for _, item := range msg.GetAuditBatch().GetItems() {
			if item.GetCommand() == "rm -rf /" && item.GetResult() == AuditResultDenied {
				foundDenied = true
			}
		}
	}
	if !foundDenied {
		t.Fatal("denied command must be recorded in AuditBatch")
	}
}

func TestSudoWhitelistAppliesToExecutor(t *testing.T) {
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			return &fakeSession{os: "linux"}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			if _, err := exec.Run(ctx, "cat /proc/123/cmdline", true); err != nil {
				return CollectResult{}, err
			}
			if _, err := exec.Run(ctx, "cat /proc/123/cmdline", false); err == nil {
				t.Fatal("non-sudo /proc/*/cmdline must be denied")
			}
			return CollectResult{}, nil
		},
	}
	reporter := &fakeReporter{}
	summary := New(collector, reporter, Options{}).Run(context.Background(), taskWith("10.0.0.1"))
	if summary.Status != StatusCompleted {
		t.Fatalf("unexpected summary: %+v", summary)
	}
	var results []string
	for _, msg := range reporter.messages() {
		for _, item := range msg.GetAuditBatch().GetItems() {
			if item.GetCommand() == "cat /proc/123/cmdline" {
				results = append(results, item.GetResult())
			}
		}
	}
	if len(results) != 2 || results[0] != AuditResultOK || results[1] != AuditResultDenied {
		t.Fatalf("unexpected audit results: %v", results)
	}
}

func TestHostTimeoutIsolatesSlowHost(t *testing.T) {
	var closed atomic.Int32
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			if req.Target == "slow" {
				return &fakeSession{
					os:         "linux",
					closeCount: &closed,
					execFn: func(ctx context.Context, command string, sudo bool) (CommandResult, error) {
						<-ctx.Done()
						return CommandResult{}, ctx.Err()
					},
				}, nil
			}
			return &fakeSession{os: "linux", closeCount: &closed}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			if req.Target == "slow" {
				_, err := exec.Run(ctx, "hostname", false)
				return CollectResult{}, err
			}
			return CollectResult{Hosts: []HostRecord{{IP: req.Target, Hostname: req.Target, Source: "ssh"}}}, nil
		},
	}
	reporter := &fakeReporter{}
	exec := New(collector, reporter, Options{HostTimeout: 40 * time.Millisecond, Concurrency: 2})
	summary := exec.Run(context.Background(), taskWith("slow", "fast"))

	if summary.Status != StatusCompleted || summary.Completed != 1 || summary.Failed != 1 {
		t.Fatalf("unexpected summary: %+v", summary)
	}
	if summary.Failures[0].Target != "slow" || summary.Failures[0].Reason != string(ReasonConnectTimeout) {
		t.Fatalf("unexpected failure: %+v", summary.Failures)
	}
	if closed.Load() != 2 {
		t.Fatalf("expected both sessions closed, got %d", closed.Load())
	}
	var timeoutAudit bool
	for _, msg := range reporter.messages() {
		for _, item := range msg.GetAuditBatch().GetItems() {
			if item.GetCommand() == "hostname" && item.GetResult() == AuditResultTimeout {
				timeoutAudit = true
			}
		}
	}
	if !timeoutAudit {
		t.Fatal("expected timeout audit entry for slow host")
	}
}

type reasonedError struct{ reason FailureReason }

func (e reasonedError) Error() string                { return "reasoned error" }
func (e reasonedError) FailureReason() FailureReason { return e.reason }

func TestErrorClassifierUsesReasonedErrorAndCustomClassifier(t *testing.T) {
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			return nil, reasonedError{reason: ReasonCredentialInvalid}
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			return CollectResult{}, nil
		},
	}
	summary := New(collector, &fakeReporter{}, Options{}).Run(context.Background(), taskWith("10.0.0.1"))
	if summary.Failures[0].Reason != string(ReasonCredentialInvalid) {
		t.Fatalf("expected reasoned error classification, got %+v", summary.Failures)
	}

	collector.openFn = func(ctx context.Context, req Request) (Session, error) {
		return nil, errors.New("boom")
	}
	summary = New(collector, &fakeReporter{}, Options{Classifier: customClassifier{}}).
		Run(context.Background(), taskWith("10.0.0.1"))
	if summary.Failures[0].Reason != string(ReasonPermissionDenied) {
		t.Fatalf("expected custom classifier, got %+v", summary.Failures)
	}
}

func TestTaskCancellationReleasesSessions(t *testing.T) {
	started := make(chan string, 4)
	var closed atomic.Int32
	collector := &fakeCollector{
		openFn: func(ctx context.Context, req Request) (Session, error) {
			started <- req.Target
			return &fakeSession{
				os:         "linux",
				closeCount: &closed,
				execFn: func(ctx context.Context, command string, sudo bool) (CommandResult, error) {
					<-ctx.Done()
					return CommandResult{}, ctx.Err()
				},
			}, nil
		},
		collectFn: func(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
			_, err := exec.Run(ctx, "hostname", false)
			return CollectResult{}, err
		},
	}
	reporter := &fakeReporter{}
	exec := New(collector, reporter, Options{HostTimeout: 5 * time.Second, Concurrency: 2})
	manager := NewManager(exec)
	task := taskWith("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4")
	if !manager.Start(task) {
		t.Fatal("start should succeed")
	}
	if manager.Start(task) {
		t.Fatal("duplicate task id should be rejected")
	}
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("task did not start")
	}
	if !manager.Cancel(task.TaskID) {
		t.Fatal("cancel should succeed")
	}
	done := make(chan struct{})
	go func() { manager.Wait(); close(done) }()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("task did not stop after cancel")
	}
	if manager.Count() != 0 || manager.Running(task.TaskID) {
		t.Fatal("task should be removed after cancel")
	}
	if closed.Load() == 0 {
		t.Fatal("expected opened sessions to be closed")
	}
	foundCancelled := false
	for _, msg := range reporter.messages() {
		if event := msg.GetTaskEvent(); event != nil && event.GetStatus() == StatusCancelled {
			foundCancelled = true
		}
	}
	if !foundCancelled {
		t.Fatal("expected cancelled TaskEvent")
	}
}

func TestEffectiveConcurrencyBoundsAndFromProto(t *testing.T) {
	exec := New(nil, nil, Options{})
	if got := exec.effectiveConcurrency(0); got != DefaultConcurrency {
		t.Fatalf("default concurrency = %d", got)
	}
	if got := exec.effectiveConcurrency(10); got != 10 {
		t.Fatalf("requested concurrency = %d", got)
	}
	if got := exec.effectiveConcurrency(999); got != MaxConcurrency {
		t.Fatalf("concurrency should be clamped to %d, got %d", MaxConcurrency, got)
	}
	clamped := New(nil, nil, Options{Concurrency: 999, MaxConcurrency: 100})
	if got := clamped.effectiveConcurrency(0); got != 100 {
		t.Fatalf("concurrency should respect max bound, got %d", got)
	}

	protoTask := &nodev1.CollectTask{
		TaskId: "t1", ProjectId: "p1", Method: "ssh", Targets: []string{"10.0.0.1"},
		CredentialAlias: "alias", Operator: "user-1", Items: []string{"system"}, PerfDays: 14,
		Concurrency: 20, JumpHosts: []*nodev1.JumpHost{{Address: "jump:22", CredentialAlias: "jump-alias"}},
	}
	converted := FromProto(protoTask)
	if converted.TaskID != "t1" || converted.Operator != "user-1" || converted.Concurrency != 20 ||
		len(converted.JumpHosts) != 1 || converted.JumpHosts[0].CredentialAlias != "jump-alias" {
		t.Fatalf("unexpected conversion: %+v", converted)
	}

	router := NewRouter()
	if _, err := router.Open(context.Background(), Request{Method: "ssh"}); !errors.Is(err, ErrUnsupportedMethod) {
		t.Fatalf("expected unsupported method, got %v", err)
	}
	if got := (DefaultClassifier{}).Classify(ErrUnsupportedMethod); got != ReasonOSUnsupported {
		t.Fatalf("unsupported method classification = %s", got)
	}
}

type customClassifier struct{}

func (customClassifier) Classify(err error) FailureReason { return ReasonPermissionDenied }

func TestFailureDetailIsProductText(t *testing.T) {
	var logs []string
	e := New(nil, nil, Options{Logf: func(format string, args ...any) {
		logs = append(logs, fmt.Sprintf(format, args...))
	}})
	f := e.failure("host", errors.New("ssh: authentication failed"))
	if f.Detail != "采集执行失败，请查看节点日志" {
		t.Fatalf("unexpected detail %q", f.Detail)
	}
	if strings.Contains(f.Detail, "authentication failed") {
		t.Fatal("raw error leaked into failure detail")
	}
	if len(logs) == 0 || !strings.Contains(logs[0], "authentication failed") {
		t.Fatal("raw error should be kept in node log")
	}
	for _, cause := range []error{ErrSSHHostUnknown, ErrSSHHostChanged, ErrAgentAddressMissing} {
		if got := e.failure("host", fmt.Errorf("private error: %w", cause)).Detail; got != cause.Error() {
			t.Fatalf("expected safe detail, got %q", got)
		}
	}
	denied := New(nil, nil, Options{Classifier: customClassifier{}, Logf: func(string, ...any) {}})
	if got := denied.failure("host", errors.New("permission denied")).Detail; got != "账号权限不足" {
		t.Fatalf("denied detail = %q", got)
	}
}

type terminalFailureReporter struct {
	fakeReporter
	failures int
}

func (r *terminalFailureReporter) Enqueue(body *nodev1.NodeMessage) (uint64, error) {
	if ev := body.GetTaskEvent(); ev != nil && ev.Status == StatusCompleted && r.failures > 0 {
		r.failures--
		return 0, errors.New("queue unavailable")
	}
	return r.fakeReporter.Enqueue(body)
}
func TestTerminalQueueFailureKeepsCheckpointUntilPersisted(t *testing.T) {
	store := &memoryCheckpointStore{}
	task := taskWith("host")
	if err := store.SaveCheckpoint(Checkpoint{TaskID: task.TaskID, Completed: task.Targets}); err != nil {
		t.Fatal(err)
	}
	r := &terminalFailureReporter{failures: 10}
	e := New(&fakeCollector{}, r, Options{Checkpoints: store})
	e.Run(context.Background(), task)
	if _, found, _ := store.LoadCheckpoint(task.TaskID); !found {
		t.Fatal("checkpoint lost before terminal event persisted")
	}
	r.failures = 1
	e.Run(context.Background(), task)
	if _, found, _ := store.LoadCheckpoint(task.TaskID); found {
		t.Fatal("terminal event not retried")
	}
	if last := r.msgs[len(r.msgs)-1].GetTaskEvent(); last.GetStatus() != StatusCompleted {
		t.Fatal("missing terminal event")
	}
}

func TestInstallationTimeoutDoesNotExtendAgentlessOrExplicitLimits(t *testing.T) {
	for _, tc := range []struct {
		method           string
		configured, want time.Duration
	}{
		{"agent", 0, 3 * time.Minute}, {"winrm", 0, DefaultHostTimeout}, {"agent", 30 * time.Second, 30 * time.Second},
	} {
		collector := &fakeCollector{openFn: func(ctx context.Context, req Request) (Session, error) {
			d, ok := ctx.Deadline()
			if !ok || time.Until(d) > tc.want || time.Until(d) < tc.want-time.Second {
				t.Errorf("%s unexpected deadline: %v", req.Method, time.Until(d))
			}
			return nil, errors.New("stop after deadline check")
		}}
		e := New(collector, &fakeReporter{}, Options{HostTimeout: tc.configured})
		e.runHost(context.Background(), Task{Method: tc.method}, "host")
	}
}
