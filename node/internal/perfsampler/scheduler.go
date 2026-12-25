package perfsampler

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"sort"
	"strings"
	"sync"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
)

// Scheduler 无代理持续采样调度器：串行化作业状态变更与持久化，按有界工作池执行采样轮次。
type Scheduler struct {
	opts Options

	mu              sync.Mutex
	jobs            map[string]*Job
	samplers        map[string]RoundSampler
	inFlight        map[string]bool
	inFlightTargets map[string]bool
	cancels         map[string]context.CancelFunc
	inFlightCount   int
	closing         bool
	stats           Stats

	workerWG sync.WaitGroup
}

// New 创建调度器并从持久化存储恢复作业；损坏记录跳过并记录日志。
func New(opts Options) (*Scheduler, error) {
	opts = opts.normalized()
	s := &Scheduler{
		opts:            opts,
		jobs:            map[string]*Job{},
		samplers:        map[string]RoundSampler{},
		inFlight:        map[string]bool{},
		inFlightTargets: map[string]bool{},
		cancels:         map[string]context.CancelFunc{},
	}
	if opts.Store == nil {
		return s, nil
	}
	records, err := opts.Store.LoadJobs()
	if err != nil {
		return nil, fmt.Errorf("perfsampler: load jobs: %w", err)
	}
	for _, record := range records {
		var job Job
		if err := json.Unmarshal(record.Payload, &job); err != nil {
			opts.Logf("perfsampler: skip corrupt job %s: %v", record.SamplingID, err)
			continue
		}
		if job.SamplingID == "" {
			job.SamplingID = record.SamplingID
		}
		if job.SamplingID == "" {
			continue
		}
		if job.Status == StatusStopping {
			// 重启后不存在在途连接：停止指令已生效，补发 stopped 回执，保留期从恢复时刻重新计算。
			job.Status = StatusStopped
			job.ReportPending = true
			job.UpdatedAt = opts.Now().UTC().Unix()
		}
		if job.Status == StatusPending && job.DesiredStatus == DesiredRunning {
			job.Status = StatusRunning
		}
		if job.UpdatedAt == 0 && !record.UpdatedAt.IsZero() {
			job.UpdatedAt = record.UpdatedAt.Unix()
		}
		s.jobs[job.SamplingID] = &job
	}
	return s, nil
}

// HandleStart 处理 TaskControl{action: "start_sampling"}：首次授权创建作业，或在线复核续期。
func (s *Scheduler) HandleStart(control *nodev1.SamplingControl, taskID string) {
	if control == nil {
		return
	}
	id := strings.TrimSpace(control.GetSamplingId())
	rev := control.GetRevision()
	if id == "" || rev == 0 {
		s.opts.Logf("perfsampler: ignore start_sampling without sampling_id or revision")
		return
	}
	now := s.opts.Now().UTC()
	nowUnix := now.Unix()

	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closing {
		return
	}

	if existing, ok := s.jobs[id]; ok {
		if rev < existing.Revision {
			return // 旧版本指令不能覆盖新状态
		}
		if rev == existing.Revision {
			// 幂等重放：返回既有状态，不改变周期、授权或截止时间。
			s.reportLocked(existing, now)
			return
		}
		if terminal(existing.Status) || existing.DesiredStatus == DesiredStopped {
			return // 已停止、已到期或已失败，不允许被新启动指令复活
		}
		issued := control.GetIssuedAt()
		if issued <= existing.IssuedAt {
			s.opts.Logf("perfsampler: ignore renewal %s rev %d with non-increasing issued_at", id, rev)
			return
		}
		minInterval := int64(s.opts.MinRenewInterval / time.Second)
		if minInterval > 0 && issued-existing.IssuedAt < minInterval {
			s.opts.Logf("perfsampler: ignore renewal %s rev %d before %s minimum interval", id, rev, s.opts.MinRenewInterval)
			return
		}
		auth := authorizationDeadline(issued, existing.ExpiresAt, control.GetAuthorizedUntil())
		if auth <= issued {
			s.opts.Logf("perfsampler: ignore renewal %s rev %d with invalid authorization deadline", id, rev)
			return
		}
		existing.Revision = rev
		existing.IssuedAt = issued
		existing.AuthorizedUntil = auth
		// 固定周期不可延长：StartedAt / ExpiresAt 保持首次签发值。
		if len(control.GetCredentialVersions()) > 0 {
			existing.CredentialVersions = copyStringMap(control.GetCredentialVersions())
		}
		if existing.Status == StatusDegraded && existing.FailureReason == "authorization_expired" {
			existing.Status = StatusRunning
			existing.FailureReason = ""
			if existing.NextRunAt == 0 || existing.NextRunAt < nowUnix {
				existing.NextRunAt = nowUnix
			}
		}
		existing.UpdatedAt = nowUnix
		s.persistLocked(existing)
		s.reportLocked(existing, now)
		return
	}

	if err := validateControl(control, taskID); err != nil {
		s.opts.Logf("perfsampler: reject start_sampling %s rev %d: %v", id, rev, err)
		s.reportRejectedLocked(id, rev, "invalid_control", now)
		return
	}
	if s.activeCountLocked() >= s.opts.MaxActiveJobs {
		s.stats.CapacityRejected++
		s.opts.Logf("perfsampler: reject start_sampling %s: active jobs limit %d reached", id, s.opts.MaxActiveJobs)
		s.reportRejectedLocked(id, rev, "capacity_exceeded", now)
		return
	}

	issued := control.GetIssuedAt()
	started := control.GetStartedAt()
	if started == 0 {
		started = issued
	}
	expires := control.GetExpiresAt()
	auth := authorizationDeadline(issued, expires, control.GetAuthorizedUntil())
	if auth <= issued {
		s.reportRejectedLocked(id, rev, "invalid_control", now)
		return
	}
	job := &Job{
		SamplingID:         id,
		Revision:           rev,
		ProjectID:          strings.TrimSpace(control.GetProjectId()),
		TaskID:             strings.TrimSpace(taskID),
		HostID:             strings.TrimSpace(control.GetHostId()),
		Target:             strings.TrimSpace(control.GetTarget()),
		Method:             strings.TrimSpace(control.GetMethod()),
		CredentialAlias:    strings.TrimSpace(control.GetCredentialAlias()),
		JumpHosts:          convertJumpHosts(control.GetJumpHosts()),
		CredentialVersions: copyStringMap(control.GetCredentialVersions()),
		Operator:           control.GetOperator(),
		StartedAt:          started,
		ExpiresAt:          expires,
		IssuedAt:           issued,
		AuthorizedUntil:    auth,
		DesiredStatus:      DesiredRunning,
		Status:             StatusRunning,
		UpdatedAt:          nowUnix,
	}
	// 控制台按 UTC 分钟桶起点校验授权。从首个完整分钟开始错峰，避免首帧落到授权之前。
	firstMinute := aggregator.AlignMinuteUTC(started)
	if firstMinute < started {
		firstMinute += int64(aggregator.WindowDuration / time.Second)
	}
	due := max(issued, firstMinute)
	if !s.opts.DisableStagger {
		due += int64(staggerOffset(id, s.opts.Interval) / time.Second)
	}
	if due < nowUnix {
		due = nowUnix
	}
	job.NextRunAt = due
	switch {
	case nowUnix >= expires:
		job.Status = StatusCompleted
		job.DesiredStatus = DesiredStopped
		job.NextRunAt = 0
	case nowUnix >= auth:
		job.Status = StatusDegraded
		job.FailureReason = "authorization_expired"
		job.NextRunAt = 0
	}
	s.jobs[id] = job
	s.persistLocked(job)
	s.reportLocked(job, now)
}

// HandleStop 处理 TaskControl{action: "stop_sampling"}：取消在途执行、停止调度并回执 stopped。
func (s *Scheduler) HandleStop(samplingID string, revision uint64, reason string) {
	samplingID = strings.TrimSpace(samplingID)
	if samplingID == "" || revision == 0 {
		return
	}
	reason = strings.TrimSpace(reason)
	if reason == "" {
		reason = "manual"
	}
	switch reason {
	case "manual", "project_archived", "agent_takeover":
	default:
		s.opts.Logf("perfsampler: ignore stop_sampling %s with invalid reason %q", samplingID, reason)
		return
	}
	now := s.opts.Now().UTC()
	nowUnix := now.Unix()

	s.mu.Lock()
	defer s.mu.Unlock()
	job, ok := s.jobs[samplingID]
	if !ok {
		return
	}
	if revision < job.Revision {
		return
	}
	if revision == job.Revision {
		if job.DesiredStatus == DesiredStopped {
			// 幂等重放停止指令：补发停止回执。
			s.reportLocked(job, now)
		}
		return
	}
	if terminal(job.Status) {
		return
	}
	job.Revision = revision
	job.DesiredStatus = DesiredStopped
	job.StopReason = reason
	job.Status = StatusStopped
	job.NextRunAt = 0
	job.UpdatedAt = nowUnix
	if cancel := s.cancels[samplingID]; cancel != nil {
		cancel()
	}
	delete(s.samplers, samplingID)
	s.stats.Stopped++
	s.persistLocked(job)
	s.reportLocked(job, now)
}

// Run 启动调度循环；ctx 取消时停止调度、取消在途作业并等待退出。
func (s *Scheduler) Run(ctx context.Context) {
	ticker := time.NewTicker(s.opts.TickInterval)
	defer ticker.Stop()
	s.tick(ctx)
	for {
		select {
		case <-ctx.Done():
			s.Close()
			return
		case <-ticker.C:
			s.tick(ctx)
		}
	}
}

// Close 停止新调度、取消在途采样并等待全部工作协程退出（幂等）。
func (s *Scheduler) Close() {
	s.mu.Lock()
	s.closing = true
	for _, cancel := range s.cancels {
		cancel()
	}
	s.mu.Unlock()
	s.workerWG.Wait()
}

// tick 推进一轮调度：清理终态记录、重试失败回执、处理到期/授权耗尽并派发到期作业。
func (s *Scheduler) tick(ctx context.Context) {
	now := s.opts.Now().UTC()
	nowUnix := now.Unix()

	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closing {
		return
	}
	s.cleanupLocked(nowUnix)
	for _, job := range s.jobs {
		if job.ReportPending {
			s.stats.ReportRetries++
			s.reportLocked(job, now)
		}
	}

	due := make([]*Job, 0)
	for _, job := range s.jobs {
		if terminal(job.Status) {
			continue
		}
		if job.DesiredStatus != DesiredRunning {
			if job.Status == StatusStopping {
				job.Status = StatusStopped
				job.UpdatedAt = nowUnix
				s.persistLocked(job)
				s.reportLocked(job, now)
			}
			continue
		}
		if nowUnix >= job.ExpiresAt {
			s.completeLocked(job, now)
			continue
		}
		if nowUnix >= job.AuthorizedUntil {
			if job.Status != StatusDegraded || job.FailureReason != "authorization_expired" {
				job.Status = StatusDegraded
				job.FailureReason = "authorization_expired"
				job.NextRunAt = 0
				job.UpdatedAt = nowUnix
				s.stats.Degraded++
				s.persistLocked(job)
				s.reportLocked(job, now)
			}
			continue
		}
		if job.NextRunAt == 0 {
			job.NextRunAt = nowUnix
		}
		if nowUnix >= job.NextRunAt {
			due = append(due, job)
		}
	}
	sort.Slice(due, func(i, j int) bool {
		if due[i].NextRunAt != due[j].NextRunAt {
			return due[i].NextRunAt < due[j].NextRunAt
		}
		return due[i].SamplingID < due[j].SamplingID
	})
	for _, job := range due {
		if s.inFlightCount >= s.opts.Concurrency {
			break
		}
		if s.inFlight[job.SamplingID] || s.inFlightTargets[job.Target] {
			continue
		}
		s.dispatchLocked(ctx, job, now)
	}
}

func (s *Scheduler) completeLocked(job *Job, now time.Time) {
	job.Status = StatusCompleted
	job.DesiredStatus = DesiredStopped
	job.NextRunAt = 0
	job.UpdatedAt = now.Unix()
	if cancel := s.cancels[job.SamplingID]; cancel != nil {
		cancel()
	}
	delete(s.samplers, job.SamplingID)
	s.stats.Completed++
	s.persistLocked(job)
	s.reportLocked(job, now)
}

func (s *Scheduler) dispatchLocked(ctx context.Context, job *Job, now time.Time) {
	jobCtx, cancel := context.WithTimeout(ctx, s.opts.HostTimeout)
	s.cancels[job.SamplingID] = cancel
	s.inFlight[job.SamplingID] = true
	s.inFlightTargets[job.Target] = true
	s.inFlightCount++
	if s.inFlightCount > s.stats.MaxInFlight {
		s.stats.MaxInFlight = s.inFlightCount
	}
	s.stats.Dispatched++
	snapshot := cloneJob(job)
	_ = now
	s.workerWG.Add(1)
	go func() {
		defer s.workerWG.Done()
		start := s.opts.Now()
		result := s.runRound(jobCtx, snapshot)
		duration := s.opts.Now().Sub(start)
		cancel()
		s.finishRound(snapshot, result, duration)
	}()
}

func (s *Scheduler) finishRound(snapshot Job, result roundResult, duration time.Duration) {
	now := s.opts.Now().UTC()
	nowUnix := now.Unix()

	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.inFlight, snapshot.SamplingID)
	delete(s.inFlightTargets, snapshot.Target)
	delete(s.cancels, snapshot.SamplingID)
	if s.inFlightCount > 0 {
		s.inFlightCount--
	}
	if s.closing {
		return
	}
	job, ok := s.jobs[snapshot.SamplingID]
	if !ok || job.DesiredStatus != DesiredRunning || terminal(job.Status) {
		return
	}
	s.stats.LastRoundDuration = duration

	if result.err != nil {
		if errors.Is(result.err, context.Canceled) {
			return
		}
		s.failLocked(job, result, now)
		return
	}
	if len(result.samples) == 0 {
		s.failLocked(job, roundResult{reason: "no_metrics"}, now)
		return
	}
	samples := make([]aggregator.Sample, 0, len(result.samples))
	for _, sample := range result.samples {
		samples = append(samples, aggregator.Sample{
			HostIP:     job.Target,
			Metric:     sample.Metric,
			TS:         sample.TS,
			Value:      sample.Value,
			SamplingID: job.SamplingID,
			Source:     job.Method,
		})
	}
	if s.opts.Metrics != nil {
		s.opts.Metrics.AddBatch(samples)
	}
	job.FailureCount = 0
	job.FailureReason = ""
	job.Status = StatusRunning
	job.LastSampledAt = result.sampledAt.Unix()
	job.NextRunAt = nextRunUnix(nowUnix, s.opts.Interval)
	job.UpdatedAt = nowUnix
	s.stats.Succeeded++
	s.persistLocked(job)
	s.reportLocked(job, now)
}

func (s *Scheduler) failLocked(job *Job, result roundResult, now time.Time) {
	nowUnix := now.Unix()
	if result.unrecoverable {
		job.FailureCount++
		job.Status = StatusFailed
		job.DesiredStatus = DesiredStopped
		job.FailureReason = sanitizeReason(result.reason)
		job.NextRunAt = 0
		job.UpdatedAt = nowUnix
		delete(s.samplers, job.SamplingID)
		s.stats.Failed++
		s.persistLocked(job)
		s.reportLocked(job, now)
		return
	}
	job.FailureCount++
	job.Status = StatusDegraded
	job.FailureReason = sanitizeReason(result.reason)
	job.NextRunAt = nextRunUnix(nowUnix, s.backoffFor(job.FailureCount))
	job.UpdatedAt = nowUnix
	s.stats.Degraded++
	s.persistLocked(job)
	s.reportLocked(job, now)
}

func (s *Scheduler) cleanupLocked(nowUnix int64) {
	retention := int64(s.opts.TerminalRetention / time.Second)
	if retention <= 0 {
		return
	}
	for id, job := range s.jobs {
		if !terminal(job.Status) || job.ReportPending {
			continue
		}
		updated := job.UpdatedAt
		if updated == 0 {
			updated = nowUnix
		}
		if nowUnix-updated >= retention {
			if s.opts.Store != nil {
				if err := s.opts.Store.DeleteJob(id); err != nil {
					s.opts.Logf("perfsampler: delete terminal job %s: %v", id, err)
					continue
				}
			}
			delete(s.jobs, id)
			delete(s.samplers, id)
		}
	}
}

func (s *Scheduler) persistLocked(job *Job) {
	if s.opts.Store == nil {
		return
	}
	payload, err := json.Marshal(job)
	if err != nil {
		s.opts.Logf("perfsampler: encode job %s: %v", job.SamplingID, err)
		return
	}
	updated := time.Unix(job.UpdatedAt, 0).UTC()
	if err := s.opts.Store.SaveJob(StoredJob{
		SamplingID: job.SamplingID, Payload: payload, UpdatedAt: updated,
	}); err != nil {
		s.opts.Logf("perfsampler: persist job %s: %v", job.SamplingID, err)
	}
}

func (s *Scheduler) reportLocked(job *Job, now time.Time) {
	status := job.Status
	switch status {
	case StatusPending:
		status = StatusRunning
	case StatusStopping:
		status = StatusStopped
	}
	report := &nodev1.SamplingReport{
		SamplingId:    job.SamplingID,
		Revision:      job.Revision,
		Status:        status,
		LastSampledAt: job.LastSampledAt,
		FailureCount:  uint32(job.FailureCount),
		FailureReason: job.FailureReason,
	}
	if s.opts.Enqueuer == nil {
		if job.ReportPending {
			job.ReportPending = false
			s.persistLocked(job)
		}
		return
	}
	if _, err := s.opts.Enqueuer.Enqueue(&nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_SamplingReport{SamplingReport: report},
	}); err != nil {
		job.ReportPending = true
		s.stats.ReportFailures++
		job.UpdatedAt = now.Unix()
		s.persistLocked(job)
		s.opts.Logf("perfsampler: report %s rev %d status %s failed: %v", job.SamplingID, job.Revision, status, err)
		return
	}
	if job.ReportPending {
		job.ReportPending = false
		s.persistLocked(job)
	}
}

func (s *Scheduler) reportRejectedLocked(samplingID string, revision uint64, reason string, now time.Time) {
	if s.opts.Enqueuer == nil {
		return
	}
	_, err := s.opts.Enqueuer.Enqueue(&nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_SamplingReport{SamplingReport: &nodev1.SamplingReport{
			SamplingId:    samplingID,
			Revision:      revision,
			Status:        StatusFailed,
			FailureReason: reason,
		}},
	})
	if err != nil {
		s.stats.ReportFailures++
		s.opts.Logf("perfsampler: report rejected %s rev %d failed: %v", samplingID, revision, err)
	}
	_ = now
}

func (s *Scheduler) activeCountLocked() int {
	count := 0
	for _, job := range s.jobs {
		if !terminal(job.Status) {
			count++
		}
	}
	return count
}

func (s *Scheduler) backoffFor(failureCount int) time.Duration {
	if len(s.opts.Backoff) == 0 {
		return time.Minute
	}
	index := failureCount - 1
	if index < 0 {
		index = 0
	}
	if index >= len(s.opts.Backoff) {
		index = len(s.opts.Backoff) - 1
	}
	return s.opts.Backoff[index]
}

// Jobs 返回作业快照（按 sampling_id 排序，供测试与诊断）。
func (s *Scheduler) Jobs() []Job {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Job, 0, len(s.jobs))
	for _, job := range s.jobs {
		out = append(out, cloneJob(job))
	}
	sort.Slice(out, func(i, j int) bool { return out[i].SamplingID < out[j].SamplingID })
	return out
}

// Job 返回指定作业快照。
func (s *Scheduler) Job(samplingID string) (Job, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	job, ok := s.jobs[samplingID]
	if !ok {
		return Job{}, false
	}
	return cloneJob(job), true
}

// Stats 返回调度器统计快照。
func (s *Scheduler) Stats() Stats {
	s.mu.Lock()
	defer s.mu.Unlock()
	stats := s.stats
	stats.ActiveJobs = s.activeCountLocked()
	stats.InFlight = s.inFlightCount
	return stats
}

func terminal(status string) bool {
	return status == StatusCompleted || status == StatusStopped || status == StatusFailed
}

func validateControl(control *nodev1.SamplingControl, _ string) error {
	if strings.TrimSpace(control.GetProjectId()) == "" {
		return errors.New("project_id is required")
	}
	if strings.TrimSpace(control.GetHostId()) == "" {
		return errors.New("host_id is required")
	}
	if strings.TrimSpace(control.GetTarget()) == "" {
		return errors.New("target is required")
	}
	if strings.TrimSpace(control.GetCredentialAlias()) == "" {
		return errors.New("credential_alias is required")
	}
	method := strings.TrimSpace(control.GetMethod())
	if method != "ssh" && method != "winrm" {
		return fmt.Errorf("unsupported method %q", method)
	}
	if method == "winrm" && len(control.GetJumpHosts()) > 0 {
		return errors.New("winrm does not support jump hosts")
	}
	issued := control.GetIssuedAt()
	started := control.GetStartedAt()
	if started == 0 {
		started = issued
	}
	if issued <= 0 || control.GetExpiresAt() <= issued || started > issued {
		return errors.New("invalid sampling window")
	}
	return nil
}

func authorizationDeadline(issued, expires, provided int64) int64 {
	auth := issued + int64(maxAuthorization/time.Second)
	if expires > 0 && expires < auth {
		auth = expires
	}
	if provided > 0 && provided < auth {
		auth = provided
	}
	return auth
}

func staggerOffset(samplingID string, interval time.Duration) time.Duration {
	seconds := int64(interval / time.Second)
	if seconds <= 0 {
		return 0
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(samplingID))
	return time.Duration(int64(h.Sum32()%uint32(seconds))) * time.Second
}

func nextRunUnix(nowUnix int64, delay time.Duration) int64 {
	seconds := int64(delay / time.Second)
	if seconds <= 0 {
		seconds = 1
	}
	return nowUnix + seconds
}

func sanitizeReason(reason string) string {
	reason = strings.TrimSpace(reason)
	if reason == "" {
		return "sample_failed"
	}
	if len(reason) > 64 {
		reason = reason[:64]
	}
	return reason
}

func convertJumpHosts(items []*nodev1.JumpHost) []JumpHost {
	if len(items) == 0 {
		return nil
	}
	out := make([]JumpHost, 0, len(items))
	for _, item := range items {
		if item == nil {
			continue
		}
		out = append(out, JumpHost{Address: item.GetAddress(), CredentialAlias: item.GetCredentialAlias()})
	}
	return out
}

func copyStringMap(src map[string]string) map[string]string {
	if len(src) == 0 {
		return nil
	}
	out := make(map[string]string, len(src))
	for k, v := range src {
		out[k] = v
	}
	return out
}

func cloneJob(job *Job) Job {
	if job == nil {
		return Job{}
	}
	out := *job
	if len(job.JumpHosts) > 0 {
		out.JumpHosts = append([]JumpHost(nil), job.JumpHosts...)
	}
	out.CredentialVersions = copyStringMap(job.CredentialVersions)
	return out
}

type roundResult struct {
	samples       []metrics.MetricSample
	gaps          []metrics.SamplingGap
	sampledAt     time.Time
	err           error
	reason        string
	unrecoverable bool
}

func (s *Scheduler) runRound(ctx context.Context, job Job) roundResult {
	if s.opts.Opener == nil {
		return roundResult{err: errors.New("perfsampler: session opener not configured"), reason: "opener_unavailable", unrecoverable: true}
	}
	if s.opts.Credentials != nil && len(job.CredentialVersions) > 0 {
		for alias, want := range job.CredentialVersions {
			got, err := s.opts.Credentials.Version(alias)
			if err != nil || got != want {
				return roundResult{err: fmt.Errorf("perfsampler: credential %s version mismatch", alias),
					reason: "credential_invalid", unrecoverable: true}
			}
		}
	}
	req := executor.Request{
		TaskID:          job.TaskID,
		ProjectID:       job.ProjectID,
		Method:          job.Method,
		Target:          job.Target,
		CredentialAlias: job.CredentialAlias,
		Operator:        job.Operator,
		JumpHosts:       convertExecutorJumpHosts(job.JumpHosts),
	}
	session, err := s.opts.Opener.Open(ctx, req)
	if err != nil {
		return classifyRoundError(ctx, err, "connect_failed")
	}
	defer func() {
		if closeErr := session.Close(); closeErr != nil {
			s.opts.Logf("perfsampler: close session %s: %v", job.SamplingID, closeErr)
		}
	}()
	sampler := s.samplerFor(job)
	if sampler == nil {
		return roundResult{err: fmt.Errorf("perfsampler: unsupported method %q", job.Method),
			reason: "unsupported_method", unrecoverable: true}
	}
	runner := &auditedRunner{
		session:    session,
		host:       job.Target,
		operator:   job.Operator,
		taskID:     job.TaskID,
		samplingID: job.SamplingID,
		now:        s.opts.Now,
	}
	sampledAt := s.opts.Now().UTC()
	round, err := sampler.Sample(ctx, runner, sampledAt)
	s.enqueueAudits(runner.entries)
	if err != nil {
		return classifyRoundError(ctx, err, "sample_failed")
	}
	if len(round.Gaps) > 0 {
		s.opts.Logf("perfsampler: job %s round gaps: %+v", job.SamplingID, round.Gaps)
	}
	return roundResult{samples: round.Samples, gaps: round.Gaps, sampledAt: sampledAt}
}

func (s *Scheduler) samplerFor(job Job) RoundSampler {
	s.mu.Lock()
	defer s.mu.Unlock()
	current, ok := s.jobs[job.SamplingID]
	if !ok || current.DesiredStatus != DesiredRunning || terminal(current.Status) {
		return nil
	}
	if sampler, ok := s.samplers[job.SamplingID]; ok {
		return sampler
	}
	sampler := s.opts.SamplerFactory(job.Method)
	if sampler != nil {
		s.samplers[job.SamplingID] = sampler
	}
	return sampler
}

func (s *Scheduler) enqueueAudits(entries []*nodev1.AuditEntry) {
	if len(entries) == 0 || s.opts.Enqueuer == nil {
		return
	}
	if _, err := s.opts.Enqueuer.Enqueue(&nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_AuditBatch{AuditBatch: &nodev1.AuditBatch{Items: entries}},
	}); err != nil {
		s.opts.Logf("perfsampler: enqueue audit batch failed: %v", err)
	}
}

func classifyRoundError(ctx context.Context, err error, fallback string) roundResult {
	if ctx.Err() != nil {
		switch {
		case errors.Is(ctx.Err(), context.DeadlineExceeded):
			return roundResult{err: err, reason: "timeout"}
		case errors.Is(ctx.Err(), context.Canceled):
			return roundResult{err: ctx.Err(), reason: "cancelled"}
		}
	}
	var reasoned executor.ReasonedError
	if errors.As(err, &reasoned) {
		reason := string(reasoned.FailureReason())
		unrecoverable := reason == string(executor.ReasonCredentialInvalid) ||
			reason == string(executor.ReasonOSUnsupported)
		return roundResult{err: err, reason: reason, unrecoverable: unrecoverable}
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return roundResult{err: err, reason: "timeout"}
	}
	if errors.Is(err, context.Canceled) {
		return roundResult{err: err, reason: "cancelled"}
	}
	return roundResult{err: err, reason: fallback}
}

func convertExecutorJumpHosts(items []JumpHost) []executor.JumpHost {
	if len(items) == 0 {
		return nil
	}
	out := make([]executor.JumpHost, 0, len(items))
	for _, item := range items {
		out = append(out, executor.JumpHost{Address: item.Address, CredentialAlias: item.CredentialAlias})
	}
	return out
}
