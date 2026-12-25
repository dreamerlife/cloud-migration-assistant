package perfsampler

import (
	"context"
	"encoding/json"
	"errors"
	"sort"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/buffer"
	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
)

type testClock struct {
	mu  sync.Mutex
	now time.Time
}

func newTestClock(t time.Time) *testClock { return &testClock{now: t} }

func (c *testClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *testClock) Advance(d time.Duration) {
	c.mu.Lock()
	c.now = c.now.Add(d)
	c.mu.Unlock()
}

func (c *testClock) Set(t time.Time) {
	c.mu.Lock()
	c.now = t
	c.mu.Unlock()
}

type memStore struct {
	mu      sync.Mutex
	jobs    map[string]StoredJob
	deletes int
}

func newMemStore() *memStore { return &memStore{jobs: map[string]StoredJob{}} }

func (s *memStore) LoadJobs() ([]StoredJob, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]StoredJob, 0, len(s.jobs))
	for _, job := range s.jobs {
		out = append(out, job)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].SamplingID < out[j].SamplingID })
	return out, nil
}

func (s *memStore) SaveJob(job StoredJob) error {
	s.mu.Lock()
	s.jobs[job.SamplingID] = job
	s.mu.Unlock()
	return nil
}

func (s *memStore) DeleteJob(samplingID string) error {
	s.mu.Lock()
	delete(s.jobs, samplingID)
	s.deletes++
	s.mu.Unlock()
	return nil
}

func (s *memStore) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.jobs)
}

type fakeEnqueuer struct {
	mu       sync.Mutex
	msgs     []*nodev1.NodeMessage
	failNext int
	seq      uint64
}

func (e *fakeEnqueuer) Enqueue(msg *nodev1.NodeMessage) (uint64, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.failNext > 0 {
		e.failNext--
		return 0, errors.New("queue unavailable")
	}
	e.seq++
	e.msgs = append(e.msgs, msg)
	return e.seq, nil
}

func (e *fakeEnqueuer) setFailNext(n int) {
	e.mu.Lock()
	e.failNext = n
	e.mu.Unlock()
}

func (e *fakeEnqueuer) reports() []*nodev1.SamplingReport {
	e.mu.Lock()
	defer e.mu.Unlock()
	var out []*nodev1.SamplingReport
	for _, msg := range e.msgs {
		if report := msg.GetSamplingReport(); report != nil {
			out = append(out, report)
		}
	}
	return out
}

func (e *fakeEnqueuer) audits() []*nodev1.AuditEntry {
	e.mu.Lock()
	defer e.mu.Unlock()
	var out []*nodev1.AuditEntry
	for _, msg := range e.msgs {
		if batch := msg.GetAuditBatch(); batch != nil {
			out = append(out, batch.GetItems()...)
		}
	}
	return out
}

type fakeMetrics struct {
	mu      sync.Mutex
	batches [][]aggregator.Sample
}

func (m *fakeMetrics) AddBatch(samples []aggregator.Sample) {
	m.mu.Lock()
	cp := append([]aggregator.Sample(nil), samples...)
	m.batches = append(m.batches, cp)
	m.mu.Unlock()
}

func (m *fakeMetrics) all() []aggregator.Sample {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []aggregator.Sample
	for _, batch := range m.batches {
		out = append(out, batch...)
	}
	return out
}

type fakeSession struct {
	osName string
	exec   func(ctx context.Context, command string, sudo bool) (executor.CommandResult, error)
	closed atomic.Int32
}

func (s *fakeSession) OS() string { return s.osName }

func (s *fakeSession) Exec(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if s.exec != nil {
		return s.exec(ctx, command, sudo)
	}
	return executor.CommandResult{}, nil
}

func (s *fakeSession) Close() error {
	s.closed.Add(1)
	return nil
}

type fakeOpener struct {
	mu     sync.Mutex
	opens  int
	openFn func(ctx context.Context, req executor.Request) (executor.Session, error)
}

func (o *fakeOpener) Open(ctx context.Context, req executor.Request) (executor.Session, error) {
	o.mu.Lock()
	o.opens++
	fn := o.openFn
	o.mu.Unlock()
	if fn != nil {
		return fn(ctx, req)
	}
	osName := "linux"
	if req.Method == "winrm" {
		osName = "windows"
	}
	return &fakeSession{osName: osName}, nil
}

func (o *fakeOpener) count() int {
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.opens
}

type fakeRoundSampler struct {
	fn func(ctx context.Context, runner executor.CommandRunner, now time.Time) (metrics.SamplingRound, error)
}

func (s *fakeRoundSampler) Sample(ctx context.Context, runner executor.CommandRunner, now time.Time) (metrics.SamplingRound, error) {
	return s.fn(ctx, runner, now)
}

type reasonedError struct {
	reason executor.FailureReason
}

func (e reasonedError) Error() string { return string(e.reason) }
func (e reasonedError) FailureReason() executor.FailureReason {
	return e.reason
}

type versionChecker struct {
	mu       sync.Mutex
	versions map[string]string
	err      error
}

func (c *versionChecker) Version(alias string) (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.err != nil {
		return "", c.err
	}
	return c.versions[alias], nil
}

func baseOptions(clock *testClock) Options {
	return Options{
		DisableStagger: true,
		Interval:       60 * time.Second,
		HostTimeout:    30 * time.Second,
		Backoff:        []time.Duration{60 * time.Second, 5 * time.Minute, 15 * time.Minute},
		Now:            clock.Now,
		Logf:           func(string, ...any) {},
	}
}

func startControl(id string, revision uint64, issued, expires int64) *nodev1.SamplingControl {
	auth := issued + int64(maxAuthorization/time.Second)
	if expires < auth {
		auth = expires
	}
	return &nodev1.SamplingControl{
		SamplingId:         id,
		Revision:           revision,
		ProjectId:          "project-1",
		HostId:             "host-1",
		Target:             "10.0.0.10",
		Method:             "ssh",
		CredentialAlias:    "cred-1",
		CredentialVersions: map[string]string{"cred-1": "v1"},
		Operator:           "user-1",
		StartedAt:          issued,
		ExpiresAt:          expires,
		IssuedAt:           issued,
		AuthorizedUntil:    auth,
	}
}

func tickWait(s *Scheduler) {
	s.tick(context.Background())
	s.workerWG.Wait()
}

func successSampler(sampleCount int) SamplerFactory {
	return func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(_ context.Context, _ executor.CommandRunner, now time.Time) (metrics.SamplingRound, error) {
			samples := make([]metrics.MetricSample, 0, sampleCount)
			for i := 0; i < sampleCount; i++ {
				metric := metrics.MetricMem
				if i == 1 {
					metric = metrics.MetricDiskUsed
				}
				samples = append(samples, metrics.MetricSample{Metric: metric, TS: now.Unix(), Value: float64(10 + i)})
			}
			return metrics.SamplingRound{CollectedAt: now, Samples: samples}, nil
		}}
	}
}

func TestHandleStartPersistsReportsAndSamples(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	store := newMemStore()
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	opener := &fakeOpener{}
	opts := baseOptions(clock)
	opts.Store = store
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	opts.SamplerFactory = successSampler(2)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(7 * 24 * time.Hour).Unix()
	control := startControl("sampling-1", 1, t0.Unix(), expires)
	s.HandleStart(control, "task-1")

	job, ok := s.Job("sampling-1")
	if !ok {
		t.Fatal("job not created")
	}
	if job.Status != StatusRunning || job.DesiredStatus != DesiredRunning || job.Revision != 1 ||
		job.TaskID != "task-1" || job.NextRunAt != t0.Unix() || job.AuthorizedUntil != t0.Unix()+5400 {
		t.Fatalf("unexpected job after start: %+v", job)
	}
	if store.count() != 1 {
		t.Fatalf("store count = %d, want 1", store.count())
	}
	reports := enq.reports()
	if len(reports) != 1 || reports[0].GetStatus() != StatusRunning || reports[0].GetRevision() != 1 {
		t.Fatalf("reports after start = %+v", reports)
	}

	// 同版本重放不重复创建、不改变状态，只补发既有状态回执。
	s.HandleStart(control, "task-1")
	if len(enq.reports()) != 2 {
		t.Fatalf("expected idempotent report replay, got %d", len(enq.reports()))
	}
	if len(s.Jobs()) != 1 {
		t.Fatalf("duplicate job created: %+v", s.Jobs())
	}

	tickWait(s)
	if opener.count() != 1 {
		t.Fatalf("open count = %d, want 1", opener.count())
	}
	job, _ = s.Job("sampling-1")
	if job.LastSampledAt != t0.Unix() || job.FailureCount != 0 || job.NextRunAt != t0.Unix()+60 {
		t.Fatalf("unexpected job after success: %+v", job)
	}
	samples := sink.all()
	if len(samples) != 2 {
		t.Fatalf("metric samples = %d, want 2", len(samples))
	}
	for _, sample := range samples {
		if sample.HostIP != "10.0.0.10" || sample.SamplingID != "sampling-1" || sample.Source != "ssh" {
			t.Fatalf("unexpected sample metadata: %+v", sample)
		}
	}
	reports = enq.reports()
	last := reports[len(reports)-1]
	if last.GetStatus() != StatusRunning || last.GetLastSampledAt() != t0.Unix() {
		t.Fatalf("unexpected success report: %+v", last)
	}
}

func TestRenewalAuthorizationAndExpiryLifecycle(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	store := newMemStore()
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	opener := &fakeOpener{}
	opts := baseOptions(clock)
	opts.Store = store
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(7 * 24 * time.Hour).Unix()
	s.HandleStart(startControl("sampling-auth", 1, t0.Unix(), expires), "task-1")
	tickWait(s)
	if opener.count() != 1 {
		t.Fatalf("open count = %d, want 1", opener.count())
	}

	// 授权截止时刻本身禁止采样：进入 degraded(authorization_expired)，不建立连接。
	clock.Set(t0.Add(90 * time.Minute))
	tickWait(s)
	job, _ := s.Job("sampling-auth")
	if job.Status != StatusDegraded || job.FailureReason != "authorization_expired" || job.NextRunAt != 0 {
		t.Fatalf("expected authorization_expired degraded job: %+v", job)
	}
	if opener.count() != 1 {
		t.Fatalf("authorization expired must not open connection, opens=%d", opener.count())
	}
	if len(sink.all()) != 1 {
		t.Fatalf("authorization expired must not emit samples")
	}

	// 未满 30 分钟的续期被忽略。
	early := startControl("sampling-auth", 2, t0.Add(10*time.Minute).Unix(), expires)
	s.HandleStart(early, "task-1")
	job, _ = s.Job("sampling-auth")
	if job.Revision != 1 || job.IssuedAt != t0.Unix() {
		t.Fatalf("early renewal must be ignored: %+v", job)
	}

	// 满 30 分钟后续期：更新版本与授权，不延长固定截止时间，恢复运行。
	renewIssued := t0.Add(90 * time.Minute).Unix()
	renewal := startControl("sampling-auth", 2, renewIssued, expires)
	renewal.ExpiresAt = t0.Add(30 * 24 * time.Hour).Unix() // 试图延长周期，应被忽略
	s.HandleStart(renewal, "task-1")
	job, _ = s.Job("sampling-auth")
	if job.Revision != 2 || job.IssuedAt != renewIssued || job.ExpiresAt != expires ||
		job.AuthorizedUntil != renewIssued+5400 || job.Status != StatusRunning {
		t.Fatalf("unexpected job after renewal: %+v", job)
	}
	tickWait(s)
	if opener.count() != 2 {
		t.Fatalf("open count after renewal = %d, want 2", opener.count())
	}
	if len(sink.all()) != 2 {
		t.Fatalf("samples after renewal = %d, want 2", len(sink.all()))
	}

	// 到达固定截止时间进入 completed，不再采样，也不再接受启动指令。
	clock.Set(t0.Add(7 * 24 * time.Hour))
	tickWait(s)
	job, _ = s.Job("sampling-auth")
	if job.Status != StatusCompleted || job.DesiredStatus != DesiredStopped || job.NextRunAt != 0 {
		t.Fatalf("expected completed job: %+v", job)
	}
	opens := opener.count()
	s.HandleStart(startControl("sampling-auth", 3, t0.Add(7*24*time.Hour).Unix(), expires), "task-1")
	clock.Advance(60 * time.Second)
	tickWait(s)
	if opener.count() != opens {
		t.Fatalf("completed job must not be resurrected")
	}
	// 旧版本续期同样不能覆盖。
	s.HandleStart(startControl("sampling-auth", 1, t0.Unix(), expires), "task-1")
	job, _ = s.Job("sampling-auth")
	if job.Revision != 2 {
		t.Fatalf("stale start overwrote revision: %+v", job)
	}
}

func TestStopCancelsInFlightAndReplays(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	store := newMemStore()
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	opener := &fakeOpener{}
	started := make(chan struct{})
	sampler := func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(ctx context.Context, _ executor.CommandRunner, _ time.Time) (metrics.SamplingRound, error) {
			close(started)
			<-ctx.Done()
			return metrics.SamplingRound{}, ctx.Err()
		}}
	}
	opts := baseOptions(clock)
	opts.Store = store
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	opts.SamplerFactory = sampler
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(time.Hour).Unix()
	s.HandleStart(startControl("sampling-stop", 1, t0.Unix(), expires), "task-1")
	s.tick(context.Background())
	select {
	case <-started:
	case <-time.After(time.Second):
		t.Fatal("sampler did not start")
	}
	s.HandleStop("sampling-stop", 2, "manual")
	s.workerWG.Wait()
	job, _ := s.Job("sampling-stop")
	if job.Status != StatusStopped || job.DesiredStatus != DesiredStopped || job.StopReason != "manual" || job.Revision != 2 {
		t.Fatalf("unexpected stopped job: %+v", job)
	}
	if len(sink.all()) != 0 {
		t.Fatalf("stopped in-flight round must not emit samples: %+v", sink.all())
	}
	reports := enq.reports()
	last := reports[len(reports)-1]
	if last.GetStatus() != StatusStopped || last.GetRevision() != 2 {
		t.Fatalf("expected stopped report rev2, got %+v", last)
	}
	countBefore := len(enq.reports())
	// 同版本停止重放：只补发 stopped 回执。
	s.HandleStop("sampling-stop", 2, "manual")
	if len(enq.reports()) != countBefore+1 || enq.reports()[countBefore].GetStatus() != StatusStopped {
		t.Fatalf("stop replay did not resend stopped report")
	}
	// 低版本停止忽略；停止后新启动不能复活。
	s.HandleStop("sampling-stop", 1, "manual")
	s.HandleStart(startControl("sampling-stop", 3, t0.Unix(), expires), "task-1")
	tickWait(s)
	job, _ = s.Job("sampling-stop")
	if job.Status != StatusStopped || job.Revision != 2 {
		t.Fatalf("stopped job was mutated: %+v", job)
	}
	if opener.count() != 1 {
		t.Fatalf("stopped job dispatched again: opens=%d", opener.count())
	}
}

func TestBackoffRecoveryAndUnrecoverableFailure(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	store := newMemStore()
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	opener := &fakeOpener{}
	var calls atomic.Int32
	sampler := func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(_ context.Context, _ executor.CommandRunner, now time.Time) (metrics.SamplingRound, error) {
			n := calls.Add(1)
			if n <= 3 {
				return metrics.SamplingRound{}, errors.New("transient failure")
			}
			return metrics.SamplingRound{CollectedAt: now,
				Samples: []metrics.MetricSample{{Metric: metrics.MetricMem, TS: now.Unix(), Value: 12}}}, nil
		}}
	}
	opts := baseOptions(clock)
	opts.Store = store
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	opts.SamplerFactory = sampler
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(24 * time.Hour).Unix()
	s.HandleStart(startControl("sampling-backoff", 1, t0.Unix(), expires), "task-1")

	tickWait(s)
	job, _ := s.Job("sampling-backoff")
	if job.Status != StatusDegraded || job.FailureCount != 1 || job.FailureReason != "sample_failed" ||
		job.NextRunAt != t0.Unix()+60 {
		t.Fatalf("after 1st failure: %+v", job)
	}
	clock.Advance(60 * time.Second)
	tickWait(s)
	job, _ = s.Job("sampling-backoff")
	if job.FailureCount != 2 || job.NextRunAt != clock.Now().Unix()+300 {
		t.Fatalf("after 2nd failure: %+v", job)
	}
	clock.Advance(300 * time.Second)
	tickWait(s)
	job, _ = s.Job("sampling-backoff")
	if job.FailureCount != 3 || job.NextRunAt != clock.Now().Unix()+900 {
		t.Fatalf("after 3rd failure: %+v", job)
	}
	clock.Advance(900 * time.Second)
	tickWait(s)
	job, _ = s.Job("sampling-backoff")
	if job.Status != StatusRunning || job.FailureCount != 0 || job.FailureReason != "" ||
		job.NextRunAt != clock.Now().Unix()+60 {
		t.Fatalf("after recovery: %+v", job)
	}
	if len(sink.all()) != 1 {
		t.Fatalf("expected 1 sample after recovery, got %d", len(sink.all()))
	}
	var degradedReports int
	for _, report := range enq.reports() {
		if report.GetStatus() == StatusDegraded {
			degradedReports++
		}
	}
	if degradedReports != 3 {
		t.Fatalf("degraded reports = %d, want 3", degradedReports)
	}

	// 不可恢复失败：credential_invalid 直接 failed 并停止调度。
	clock.Advance(60 * time.Second)
	bad := func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(context.Context, executor.CommandRunner, time.Time) (metrics.SamplingRound, error) {
			return metrics.SamplingRound{}, reasonedError{reason: executor.ReasonCredentialInvalid}
		}}
	}
	opts2 := baseOptions(clock)
	opts2.Store = newMemStore()
	opts2.Enqueuer = enq
	opts2.Metrics = sink
	opts2.Opener = opener
	opts2.SamplerFactory = bad
	s2, err := New(opts2)
	if err != nil {
		t.Fatal(err)
	}
	s2.HandleStart(startControl("sampling-failed", 1, clock.Now().Unix(), expires), "task-1")
	tickWait(s2)
	job, _ = s2.Job("sampling-failed")
	if job.Status != StatusFailed || job.DesiredStatus != DesiredStopped || job.FailureReason != "credential_invalid" {
		t.Fatalf("expected failed job: %+v", job)
	}
	opens := opener.count()
	clock.Advance(time.Hour)
	tickWait(s2)
	if opener.count() != opens {
		t.Fatalf("failed job must not dispatch again")
	}
}

func TestCredentialVersionMismatchFailsBeforeOpen(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	enq := &fakeEnqueuer{}
	opener := &fakeOpener{}
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = enq
	opts.Opener = opener
	opts.Credentials = &versionChecker{versions: map[string]string{"cred-1": "v2"}}
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	s.HandleStart(startControl("sampling-cred", 1, t0.Unix(), t0.Add(time.Hour).Unix()), "task-1")
	tickWait(s)
	job, _ := s.Job("sampling-cred")
	if job.Status != StatusFailed || job.FailureReason != "credential_invalid" {
		t.Fatalf("expected credential failure: %+v", job)
	}
	if opener.count() != 0 {
		t.Fatalf("credential mismatch must not open session, opens=%d", opener.count())
	}
}

func TestRestartRecoveryAndTerminalRetention(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	store := newMemStore()
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	opener := &fakeOpener{}
	opts := baseOptions(clock)
	opts.Store = store
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	opts.SamplerFactory = successSampler(1)
	opts.TerminalRetention = 10 * time.Second
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(time.Hour).Unix()
	s.HandleStart(startControl("sampling-restart", 1, t0.Unix(), expires), "task-1")
	tickWait(s)
	before, _ := s.Job("sampling-restart")

	// 模拟进程重启：新调度器从同一存储恢复，周期/授权/截止时间保持不变。
	opts2 := baseOptions(clock)
	opts2.Store = store
	opts2.Enqueuer = enq
	opts2.Metrics = sink
	opts2.Opener = opener
	opts2.SamplerFactory = successSampler(1)
	opts2.TerminalRetention = 10 * time.Second
	restarted, err := New(opts2)
	if err != nil {
		t.Fatal(err)
	}
	after, ok := restarted.Job("sampling-restart")
	if !ok {
		t.Fatal("job not recovered after restart")
	}
	if after.Revision != before.Revision || after.IssuedAt != before.IssuedAt ||
		after.AuthorizedUntil != before.AuthorizedUntil || after.ExpiresAt != before.ExpiresAt ||
		after.NextRunAt != before.NextRunAt || after.LastSampledAt != before.LastSampledAt ||
		after.Status != before.Status {
		t.Fatalf("job changed across restart:\nbefore=%+v\nafter=%+v", before, after)
	}
	clock.Advance(60 * time.Second)
	tickWait(restarted)
	if opener.count() != 2 {
		t.Fatalf("recovered job did not continue sampling: opens=%d", opener.count())
	}

	// 持久化为 stopping 的作业重启后补发 stopped 回执。
	stopping := cloneJob(&after)
	stopping.SamplingID = "sampling-stopping"
	stopping.Status = StatusStopping
	stopping.DesiredStatus = DesiredStopped
	stopping.StopReason = "manual"
	stopping.ReportPending = false
	payload, _ := jsonMarshalForTest(t, stopping)
	if err := store.SaveJob(StoredJob{SamplingID: stopping.SamplingID, Payload: payload, UpdatedAt: clock.Now()}); err != nil {
		t.Fatal(err)
	}
	restarted2, err := New(opts2)
	if err != nil {
		t.Fatal(err)
	}
	recoveredStopping, ok := restarted2.Job("sampling-stopping")
	if !ok || recoveredStopping.Status != StatusStopped || !recoveredStopping.ReportPending {
		t.Fatalf("stopping job not recovered as stopped pending report: %+v", recoveredStopping)
	}
	reportsBefore := len(enq.reports())
	tickWait(restarted2)
	reports := enq.reports()
	if len(reports) != reportsBefore+1 || reports[len(reports)-1].GetStatus() != StatusStopped {
		t.Fatalf("expected stopped report after recovery: %+v", reports)
	}
	if job, _ := restarted2.Job("sampling-stopping"); job.ReportPending {
		t.Fatalf("report pending flag not cleared")
	}

	// 终态记录保留到保留期后清理。
	restarted.HandleStop("sampling-restart", 2, "manual")
	if store.count() == 0 {
		t.Fatal("terminal job must be retained before retention period")
	}
	clock.Advance(11 * time.Second)
	tickWait(restarted)
	if _, ok := restarted.Job("sampling-restart"); ok {
		t.Fatal("terminal job was not cleaned after retention")
	}
	if store.deletes == 0 {
		t.Fatal("store delete not called for expired terminal job")
	}
}

func TestReportFailureRetriesOnNextTick(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	enq := &fakeEnqueuer{}
	enq.setFailNext(1)
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = enq
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	issued := t0.Add(60 * time.Second).Unix()
	s.HandleStart(startControl("sampling-report", 1, issued, t0.Add(time.Hour).Unix()), "task-1")
	job, _ := s.Job("sampling-report")
	if !job.ReportPending {
		t.Fatalf("expected ReportPending after enqueue failure: %+v", job)
	}
	if len(enq.reports()) != 0 {
		t.Fatalf("report should have failed")
	}
	tickWait(s)
	job, _ = s.Job("sampling-report")
	if job.ReportPending {
		t.Fatalf("ReportPending not cleared after retry")
	}
	if len(enq.reports()) != 1 || enq.reports()[0].GetStatus() != StatusRunning {
		t.Fatalf("report not delivered on retry: %+v", enq.reports())
	}
	if stats := s.Stats(); stats.ReportFailures != 1 || stats.ReportRetries != 1 {
		t.Fatalf("unexpected report stats: %+v", stats)
	}
}

func TestFirstMinuteBucketMustStartInsideGrant(t *testing.T) {
	start := time.Date(2026, 12, 23, 3, 0, 17, 0, time.UTC)
	clock := newTestClock(start)
	opts := baseOptions(clock)
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = successSampler(1)
	sink := &fakeMetrics{}
	opts.Metrics = sink
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	s.HandleStart(startControl("partial", 1, start.Unix(), start.Add(time.Hour).Unix()), "test")
	tickWait(s)
	if len(sink.all()) != 0 {
		t.Fatal("partial bucket starts before sampling authorization")
	}
	clock.Set(start.Truncate(time.Minute).Add(time.Minute))
	tickWait(s)
	if len(sink.all()) != 1 || sink.all()[0].TS != clock.Now().Unix() {
		t.Fatal("first authorized bucket missing")
	}
}

func TestStaggerOffsetsAndCapacity(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	offset := staggerOffset("sampling-a", 60*time.Second)
	if offset < 0 || offset >= 60*time.Second {
		t.Fatalf("offset out of range: %s", offset)
	}
	if offset != staggerOffset("sampling-a", 60*time.Second) {
		t.Fatal("stagger offset must be deterministic")
	}
	if staggerOffset("sampling-a", 0) != 0 {
		t.Fatal("zero interval must have zero offset")
	}

	clock := newTestClock(t0)
	opts := baseOptions(clock)
	opts.DisableStagger = false
	opts.Store = newMemStore()
	opts.Enqueuer = &fakeEnqueuer{}
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	s.HandleStart(startControl("sampling-stagger", 1, t0.Unix(), t0.Add(time.Hour).Unix()), "task-1")
	job, _ := s.Job("sampling-stagger")
	stagger := staggerOffset("sampling-stagger", 60*time.Second)
	want := t0.Unix() + int64(stagger/time.Second)
	if job.NextRunAt != want {
		t.Fatalf("NextRunAt = %d, want %d", job.NextRunAt, want)
	}

	// 容量：100 台主机、并发 20，一轮全部完成且并发不超限。
	clock2 := newTestClock(t0)
	var inFlight atomic.Int32
	var maxInFlight atomic.Int32
	sampler := func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(_ context.Context, _ executor.CommandRunner, now time.Time) (metrics.SamplingRound, error) {
			cur := inFlight.Add(1)
			for {
				prev := maxInFlight.Load()
				if cur <= prev || maxInFlight.CompareAndSwap(prev, cur) {
					break
				}
			}
			time.Sleep(2 * time.Millisecond)
			inFlight.Add(-1)
			return metrics.SamplingRound{CollectedAt: now,
				Samples: []metrics.MetricSample{{Metric: metrics.MetricMem, TS: now.Unix(), Value: 1}}}, nil
		}}
	}
	sink := &fakeMetrics{}
	opts2 := baseOptions(clock2)
	opts2.Store = newMemStore()
	opts2.Enqueuer = &fakeEnqueuer{}
	opts2.Metrics = sink
	opts2.Opener = &fakeOpener{}
	opts2.SamplerFactory = sampler
	opts2.Concurrency = 20
	opts2.Interval = time.Hour
	capacity, err := New(opts2)
	if err != nil {
		t.Fatal(err)
	}
	expires := t0.Add(time.Hour).Unix()
	for i := 0; i < 100; i++ {
		id := "sampling-cap-" + string(rune('a'+i/26)) + string(rune('a'+i%26))
		control := startControl(id, 1, t0.Unix(), expires)
		control.Target = "10.0.0." + itoa(i+1)
		capacity.HandleStart(control, "task-1")
	}
	start := time.Now()
	for i := 0; i < 20 && capacity.Stats().Dispatched < 100; i++ {
		tickWait(capacity)
	}
	elapsed := time.Since(start)
	stats := capacity.Stats()
	if stats.Dispatched != 100 || stats.Succeeded != 100 {
		t.Fatalf("capacity stats = %+v, want 100 dispatched/succeeded", stats)
	}
	if elapsed >= 60*time.Second {
		t.Fatalf("100-host round took %s, want < 60s", elapsed)
	}
	if stats.MaxInFlight > 20 || stats.MaxInFlight < 2 {
		t.Fatalf("MaxInFlight = %d, want 2..20", stats.MaxInFlight)
	}
	if maxInFlight.Load() > 20 {
		t.Fatalf("observed concurrency %d > 20", maxInFlight.Load())
	}
	if len(sink.all()) != 100 {
		t.Fatalf("samples = %d, want 100", len(sink.all()))
	}

	// 超限拒绝：超过 MaxActiveJobs 返回 failed(capacity_exceeded)，不持久化。
	enq := &fakeEnqueuer{}
	opts3 := baseOptions(clock2)
	opts3.Store = newMemStore()
	opts3.Enqueuer = enq
	opts3.Opener = &fakeOpener{}
	opts3.SamplerFactory = successSampler(1)
	opts3.MaxActiveJobs = 2
	limited, err := New(opts3)
	if err != nil {
		t.Fatal(err)
	}
	limited.HandleStart(startControl("sampling-limit-1", 1, t0.Unix(), expires), "task-1")
	limited.HandleStart(startControl("sampling-limit-2", 1, t0.Unix(), expires), "task-1")
	limited.HandleStart(startControl("sampling-limit-3", 1, t0.Unix(), expires), "task-1")
	if len(limited.Jobs()) != 2 {
		t.Fatalf("capacity limit not enforced: %+v", limited.Jobs())
	}
	reports := enq.reports()
	last := reports[len(reports)-1]
	if last.GetSamplingId() != "sampling-limit-3" || last.GetStatus() != StatusFailed ||
		last.GetFailureReason() != "capacity_exceeded" {
		t.Fatalf("expected capacity rejection report, got %+v", last)
	}
	if limited.Stats().CapacityRejected != 1 {
		t.Fatalf("CapacityRejected = %d, want 1", limited.Stats().CapacityRejected)
	}
}

func TestInvalidControlRejected(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	enq := &fakeEnqueuer{}
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = enq
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	invalid := []*nodev1.SamplingControl{
		startControl("sampling-invalid-1", 1, t0.Unix(), t0.Unix()),
		func() *nodev1.SamplingControl {
			c := startControl("sampling-invalid-2", 1, t0.Unix(), t0.Add(time.Hour).Unix())
			c.Method = "winrm"
			c.JumpHosts = []*nodev1.JumpHost{{Address: "1.2.3.4", CredentialAlias: "jump"}}
			return c
		}(),
		func() *nodev1.SamplingControl {
			c := startControl("sampling-invalid-3", 1, t0.Unix(), t0.Add(time.Hour).Unix())
			c.Method = "cloud_api"
			return c
		}(),
		func() *nodev1.SamplingControl {
			c := startControl("sampling-invalid-4", 1, t0.Unix(), t0.Add(time.Hour).Unix())
			c.Target = ""
			return c
		}(),
	}
	for _, control := range invalid {
		s.HandleStart(control, "task-1")
	}
	if len(s.Jobs()) != 0 {
		t.Fatalf("invalid controls created jobs: %+v", s.Jobs())
	}
	reports := enq.reports()
	if len(reports) != len(invalid) {
		t.Fatalf("invalid reports = %d, want %d", len(reports), len(invalid))
	}
	for _, report := range reports {
		if report.GetStatus() != StatusFailed || report.GetFailureReason() != "invalid_control" {
			t.Fatalf("unexpected invalid report: %+v", report)
		}
	}
}

func TestAuditEntriesFromLinuxSampling(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	enq := &fakeEnqueuer{}
	sink := &fakeMetrics{}
	outputs := map[string]string{
		"cat /proc/meminfo":   "MemTotal: 1000 kB\nMemAvailable: 600 kB\n",
		"df -PT":              "Filesystem Type 1024-blocks Used Available Capacity Mounted on\n/dev/sda2 xfs 100 25 75 25% /\n",
		"cat /proc/stat":      "cpu  100 0 0 900 0 0 0 0\n",
		"cat /proc/diskstats": "   8 0 sda 100 0 2000 0 50 0 1000 0 0 0 0\n",
		"cat /proc/net/dev":   "  eth0: 1000 0 0 0 0 0 0 0 500 0 0 0 0 0 0 0\n",
	}
	session := &fakeSession{osName: "linux", exec: func(_ context.Context, command string, sudo bool) (executor.CommandResult, error) {
		if sudo {
			return executor.CommandResult{ExitCode: 1}, nil
		}
		out, ok := outputs[command]
		if !ok {
			return executor.CommandResult{ExitCode: 127}, nil
		}
		return executor.CommandResult{Stdout: []byte(out)}, nil
	}}
	opener := &fakeOpener{openFn: func(context.Context, executor.Request) (executor.Session, error) { return session, nil }}
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = enq
	opts.Metrics = sink
	opts.Opener = opener
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	s.HandleStart(startControl("sampling-audit", 1, t0.Unix(), t0.Add(time.Hour).Unix()), "task-1")
	tickWait(s)
	entries := enq.audits()
	if len(entries) != 5 {
		t.Fatalf("audit entries = %d, want 5: %+v", len(entries), entries)
	}
	seen := map[string]bool{}
	for _, entry := range entries {
		if entry.GetHost() != "10.0.0.10" || entry.GetOperator() != "user-1" ||
			entry.GetTaskId() != "task-1" || entry.GetSamplingId() != "sampling-audit" ||
			entry.GetResult() != executor.AuditResultOK {
			t.Fatalf("unexpected audit entry: %+v", entry)
		}
		seen[entry.GetCommand()] = true
	}
	for command := range outputs {
		if !seen[command] {
			t.Fatalf("command %q not audited: %+v", command, entries)
		}
	}
	if len(sink.all()) != 2 {
		t.Fatalf("first round samples = %d, want 2 (mem, disk_used)", len(sink.all()))
	}
	if session.closed.Load() != 1 {
		t.Fatalf("session close count = %d, want 1", session.closed.Load())
	}
}

func TestGracefulShutdownCancelsInFlight(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	enq := &fakeEnqueuer{}
	started := make(chan struct{})
	sampler := func(string) RoundSampler {
		return &fakeRoundSampler{fn: func(ctx context.Context, _ executor.CommandRunner, _ time.Time) (metrics.SamplingRound, error) {
			close(started)
			<-ctx.Done()
			return metrics.SamplingRound{}, ctx.Err()
		}}
	}
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = enq
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = sampler
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	s.HandleStart(startControl("sampling-close", 1, t0.Unix(), t0.Add(time.Hour).Unix()), "task-1")
	s.tick(context.Background())
	select {
	case <-started:
	case <-time.After(time.Second):
		t.Fatal("sampler did not start")
	}
	reportsBefore := len(enq.reports())
	done := make(chan struct{})
	go func() {
		s.Close()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("Close did not wait for in-flight worker")
	}
	// 关闭后不再派发新作业，也不把取消记成 degraded/failed。
	clock.Advance(time.Minute)
	s.tick(context.Background())
	if len(enq.reports()) != reportsBefore {
		t.Fatalf("shutdown must not report cancelled round: %+v", enq.reports())
	}
	job, _ := s.Job("sampling-close")
	if job.Status == StatusDegraded || job.Status == StatusFailed {
		t.Fatalf("shutdown cancellation changed job status: %+v", job)
	}
}

func itoa(n int) string {
	if n == 0 {
		return "0"
	}
	var buf [20]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	return string(buf[i:])
}

func jsonMarshalForTest(t *testing.T, job Job) ([]byte, error) {
	t.Helper()
	data, err := json.Marshal(job)
	if err != nil {
		t.Fatalf("marshal job: %v", err)
	}
	return data, nil
}

func TestSchedulerAggregatorQueueWithoutAgentServer(t *testing.T) {
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(t0)
	queue, err := buffer.Open(t.TempDir(), buffer.Options{Now: clock.Now})
	if err != nil {
		t.Fatalf("open queue: %v", err)
	}
	defer func() { _ = queue.Close() }()
	agg := aggregator.New(aggregator.Options{
		Enqueuer: queue,
		Now:      clock.Now,
		Logf:     func(string, ...any) {},
	})
	opts := baseOptions(clock)
	opts.Store = newMemStore()
	opts.Enqueuer = queue
	opts.Metrics = agg
	opts.Opener = &fakeOpener{}
	opts.SamplerFactory = successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	// 未启动任何 Agent 8443 服务：无代理采样仍可经共享聚合器入队上报。
	s.HandleStart(startControl("sampling-queue", 1, t0.Unix(), t0.Add(time.Hour).Unix()), "task-1")
	tickWait(s)
	if _, _, err := agg.FlushAll(); err != nil {
		t.Fatalf("flush aggregator: %v", err)
	}
	records, err := queue.Pending(100)
	if err != nil {
		t.Fatalf("read queue: %v", err)
	}
	var sawReport, sawMetric bool
	for _, record := range records {
		if record.Seq == 0 {
			t.Fatalf("queued message must have seq > 0: %+v", record)
		}
		if report := record.Body.GetSamplingReport(); report != nil {
			if report.GetSamplingId() == "sampling-queue" && report.GetStatus() == StatusRunning {
				sawReport = true
			}
		}
		if batch := record.Body.GetMetricBatch(); batch != nil {
			for _, point := range batch.GetPoints() {
				if point.GetSamplingId() == "sampling-queue" && point.GetSource() == "ssh" &&
					point.GetHostIp() == "10.0.0.10" && point.GetMetric() == metrics.MetricMem {
					sawMetric = true
				}
			}
		}
	}
	if !sawReport || !sawMetric {
		t.Fatalf("queue missing sampling report or metric: report=%v metric=%v records=%d", sawReport, sawMetric, len(records))
	}
}
