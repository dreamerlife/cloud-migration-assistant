package executor

import (
	"context"
	"errors"
	"fmt"
	"log"
	"sync"
	"sync/atomic"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/whitelist"
)

const (
	// DefaultConcurrency 默认并发 50（PRD 性能：单个采集节点 50 并发）。
	DefaultConcurrency = 50
	// MaxConcurrency 并发上限，任务请求超过时按上限执行。
	MaxConcurrency = 200
	// DefaultHostTimeout 单主机执行超时 30 秒（PRD 对目标机的影响）。
	DefaultHostTimeout = 30 * time.Second

	// TaskEvent 状态（T2-07 定稿任务状态词表后保持一致）。
	StatusRunning   = "running"
	StatusCompleted = "completed"
	StatusFailed    = "failed"
	StatusCancelled = "cancelled"

	// AuditEntry 结果状态。
	AuditResultOK      = "ok"
	AuditResultDenied  = "denied"
	AuditResultError   = "error"
	AuditResultTimeout = "timeout"
)

// Task 一次采集任务的节点侧输入（由 CollectTask 转换）。
type Task struct {
	TaskID          string
	ProjectID       string
	Method          string
	Targets         []string
	CredentialAlias string
	Operator        string
	JumpHosts       []JumpHost
	Items           []string
	PerfDays        int32
	Concurrency     int32
	InstallToken    string
}

// FromProto 把协议 CollectTask 转为执行器任务。
func FromProto(task *nodev1.CollectTask) Task {
	if task == nil {
		return Task{}
	}
	jump := make([]JumpHost, 0, len(task.GetJumpHosts()))
	for _, item := range task.GetJumpHosts() {
		jump = append(jump, JumpHost{Address: item.GetAddress(), CredentialAlias: item.GetCredentialAlias()})
	}
	return Task{
		TaskID:          task.GetTaskId(),
		ProjectID:       task.GetProjectId(),
		Method:          task.GetMethod(),
		Targets:         append([]string(nil), task.GetTargets()...),
		CredentialAlias: task.GetCredentialAlias(),
		Operator:        task.GetOperator(),
		JumpHosts:       jump,
		Items:           append([]string(nil), task.GetItems()...),
		PerfDays:        task.GetPerfDays(),
		Concurrency:     task.GetConcurrency(),
		InstallToken:    task.GetInstallToken(),
	}
}

// Reporter 上报消息出口；buffer.Queue 满足该接口（入队时分配序号，Ack 后删除）。
type Reporter interface {
	Enqueue(body *nodev1.NodeMessage) (uint64, error)
}

// Options 执行器参数；零值使用默认值。
type Options struct {
	Concurrency    int
	MaxConcurrency int
	HostTimeout    time.Duration
	Classifier     ErrorClassifier
	Checkpoints    CheckpointStore
	Now            func() time.Time
	Logf           func(format string, args ...any)
}

func (o Options) normalized() Options {
	if o.Concurrency <= 0 {
		o.Concurrency = DefaultConcurrency
	}
	if o.MaxConcurrency <= 0 {
		o.MaxConcurrency = MaxConcurrency
	}
	if o.Classifier == nil {
		o.Classifier = DefaultClassifier{}
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	if o.Logf == nil {
		o.Logf = log.Printf
	}
	return o
}

// Executor 并发调度采集任务：按主机并发执行采集器、隔离单机失败、执行白名单与审计，
// 并把 TaskEvent / HostBatch / ConnectionBatch / AuditBatch 写入上报队列。
type Executor struct {
	collector Collector
	reporter  Reporter
	opts      Options
}

// New 创建执行器。
func New(collector Collector, reporter Reporter, opts Options) *Executor {
	return &Executor{collector: collector, reporter: reporter, opts: opts.normalized()}
}

// Summary 任务执行汇总（供测试与日志）。
type Summary struct {
	TaskID      string
	Status      string
	Total       int
	Completed   int
	Failed      int
	Hosts       int
	Connections int
	Audits      int
	Failures    []Failure
}

type outcome struct {
	target    string
	result    CollectResult
	audits    []*nodev1.AuditEntry
	failure   *Failure
	cancelled bool
}

type auditCollector struct {
	mu       sync.Mutex
	host     string
	operator string
	now      func() time.Time
	entries  []*nodev1.AuditEntry
}

func (a *auditCollector) add(command, result string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.entries = append(a.entries, &nodev1.AuditEntry{
		Host:     a.host,
		Command:  command,
		Operator: a.operator,
		Ts:       a.now().Unix(),
		Result:   result,
	})
}

type guardedRunner struct {
	ctx     context.Context
	osName  string
	session Session
	audit   *auditCollector
}

func (g *guardedRunner) Run(_ context.Context, command string, sudo bool) (CommandResult, error) {
	if err := whitelist.Check(g.osName, command, sudo); err != nil {
		g.audit.add(command, AuditResultDenied)
		return CommandResult{}, err
	}
	result, err := g.session.Exec(g.ctx, command, sudo)
	if err == nil && result.ExitCode == 0 {
		g.audit.add(command, AuditResultOK)
		return result, nil
	}
	switch {
	case errors.Is(err, context.DeadlineExceeded) || errors.Is(g.ctx.Err(), context.DeadlineExceeded):
		g.audit.add(command, AuditResultTimeout)
		if err == nil {
			err = g.ctx.Err()
		}
	case errors.Is(err, context.Canceled) || errors.Is(g.ctx.Err(), context.Canceled):
		g.audit.add(command, AuditResultError)
		if err == nil {
			err = g.ctx.Err()
		}
	default:
		g.audit.add(command, AuditResultError)
	}
	return result, err
}

// effectiveConcurrency 计算实际并发：任务值优先，缺省取默认值，超过上限按上限。
func (e *Executor) effectiveConcurrency(requested int32) int {
	value := e.opts.Concurrency
	if requested > 0 {
		value = int(requested)
	}
	if value > e.opts.MaxConcurrency {
		value = e.opts.MaxConcurrency
	}
	if value < 1 {
		value = 1
	}
	return value
}

// Run 执行一次采集任务；支持检查点续跑（跳过已成功主机）、只重试失败主机与取消释放资源。
// 取消时保留检查点，任务完成/失败时删除检查点；ctx 取消不计入 HostFailure（任务状态为 cancelled）。
func (e *Executor) Run(ctx context.Context, task Task) Summary {
	total := len(task.Targets)
	summary := Summary{TaskID: task.TaskID, Total: total}
	if e.collector == nil {
		summary.Status = StatusFailed
		e.emitTaskEvent(task.TaskID, StatusFailed, 0, nil)
		return summary
	}

	completedSet := map[string]bool{}
	var priorCompleted []string
	if e.opts.Checkpoints != nil && task.TaskID != "" {
		checkpoint, found, err := e.opts.Checkpoints.LoadCheckpoint(task.TaskID)
		if err != nil {
			e.opts.Logf("executor: load checkpoint %s: %v", task.TaskID, err)
		} else if found {
			for _, target := range checkpoint.Completed {
				if !completedSet[target] {
					completedSet[target] = true
					priorCompleted = append(priorCompleted, target)
				}
			}
		}
	}
	tracker := newCheckpointTracker(e.opts.Checkpoints, task.TaskID, priorCompleted, e.opts.Now, e.opts.Logf)

	pending := make([]string, 0, total)
	skipped := 0
	for _, target := range task.Targets {
		if completedSet[target] {
			skipped++
			continue
		}
		pending = append(pending, target)
	}
	e.emitTaskEvent(task.TaskID, StatusRunning, percentOf(skipped, total), nil)
	if total == 0 {
		summary.Status = StatusCompleted
		if e.emitTaskEvent(task.TaskID, StatusCompleted, 100, nil) {
			tracker.delete()
		}
		return summary
	}
	if len(pending) == 0 {
		summary.Completed = total
		summary.Status = StatusCompleted
		if e.emitTaskEvent(task.TaskID, StatusCompleted, 100, nil) {
			tracker.delete()
		}
		return summary
	}

	concurrency := e.effectiveConcurrency(task.Concurrency)
	results := make([]outcome, len(pending))
	sem := make(chan struct{}, concurrency)
	var wg sync.WaitGroup
	done := int32(skipped)

	for i, target := range pending {
		wg.Add(1)
		go func(idx int, target string) {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				results[idx] = outcome{target: target, cancelled: true}
				return
			}
			if ctx.Err() != nil {
				results[idx] = outcome{target: target, cancelled: true}
				return
			}
			out := e.runHost(ctx, task, target)
			if ctx.Err() != nil && out.failure != nil && out.failure.Reason == string(ReasonCancelled) {
				out.cancelled = true
				out.failure = nil
			}
			if !e.emitHostResults(task.TaskID, out) && out.failure == nil && !out.cancelled {
				out.failure = &Failure{Target: target, Reason: string(ReasonUnknown), Detail: "采集结果入队失败"}
			}
			if out.failure == nil && !out.cancelled {
				tracker.markCompleted(target)
			}
			results[idx] = out
			processed := atomic.AddInt32(&done, 1)
			e.emitTaskEvent(task.TaskID, StatusRunning, percentOf(int(processed), total), nil)
		}(i, target)
	}
	wg.Wait()

	failures := make([]Failure, 0)
	summary.Completed = skipped
	for _, out := range results {
		if out.cancelled {
			continue
		}
		if out.failure != nil {
			failures = append(failures, *out.failure)
			continue
		}
		summary.Completed++
	}
	summary.Failed = len(failures)
	summary.Failures = failures
	for _, out := range results {
		summary.Hosts += len(out.result.Hosts)
		summary.Connections += len(out.result.Connections)
		summary.Audits += len(out.audits)
	}
	percent := 100
	switch {
	case ctx.Err() != nil:
		summary.Status = StatusCancelled
		percent = percentOf(int(atomic.LoadInt32(&done)), total)
	case summary.Failed > 0 && summary.Completed == 0:
		summary.Status = StatusFailed
	default:
		summary.Status = StatusCompleted
	}
	if e.emitTaskEvent(task.TaskID, summary.Status, percent, failures) && summary.Status != StatusCancelled {
		tracker.delete()
	}
	return summary
}

func percentOf(done, total int) int {
	if total <= 0 {
		return 0
	}
	percent := done * 100 / total
	if percent > 100 {
		return 100
	}
	if percent < 0 {
		return 0
	}
	return percent
}

func (e *Executor) runHost(ctx context.Context, task Task, target string) outcome {
	timeout := e.opts.HostTimeout
	// 安装还需下载、换证并等待首个上报回执，普通配置采集沿用 30 秒上限。
	if timeout <= 0 {
		timeout = DefaultHostTimeout
		if task.Method == "agent" {
			timeout = 3 * time.Minute
		}
	}
	hostCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	req := Request{
		TaskID:          task.TaskID,
		ProjectID:       task.ProjectID,
		Method:          task.Method,
		Target:          target,
		CredentialAlias: task.CredentialAlias,
		Operator:        task.Operator,
		JumpHosts:       task.JumpHosts,
		Items:           task.Items,
		PerfDays:        task.PerfDays,
		InstallToken:    task.InstallToken,
	}
	out := outcome{target: target}
	session, err := e.collector.Open(hostCtx, req)
	if err != nil {
		out.failure = e.failure(target, err)
		return out
	}
	defer func() {
		if closeErr := session.Close(); closeErr != nil {
			e.opts.Logf("executor: close session for %s: %v", target, closeErr)
		}
	}()
	audit := &auditCollector{host: target, operator: task.Operator, now: e.opts.Now}
	guarded := &guardedRunner{ctx: hostCtx, osName: session.OS(), session: session, audit: audit}
	result, err := e.collector.Collect(hostCtx, req, session, guarded)
	out.result = result
	out.audits = append(audit.entries, result.Audits...)
	if err != nil {
		if errors.Is(hostCtx.Err(), context.DeadlineExceeded) {
			err = fmt.Errorf("host timeout: %w", context.DeadlineExceeded)
		}
		out.failure = e.failure(target, err)
	}
	return out
}

func (e *Executor) failure(target string, err error) *Failure {
	reason := e.opts.Classifier.Classify(err)
	if err != nil {
		// 原始错误仅写入节点日志，供运维排查；上报的详情为产品级文案。
		e.opts.Logf("executor: host %s failure reason=%s detail=%v", target, reason, err)
	}
	detail := failureDetail(reason)
	for _, cause := range []error{ErrSSHHostUnknown, ErrSSHHostChanged, ErrAgentAddressMissing} {
		if errors.Is(err, cause) {
			detail = cause.Error()
			break
		}
	}
	return &Failure{Target: target, Reason: string(reason), Detail: detail}
}

func failureDetail(reason FailureReason) string {
	switch reason {
	case ReasonCredentialInvalid:
		return "凭据验证失败，请检查用户名、密码或密钥"
	case ReasonNetworkUnreachable:
		return "无法连接目标主机，请检查网络与防火墙"
	case ReasonConnectTimeout:
		return "连接目标主机超时"
	case ReasonPermissionDenied:
		return "账号权限不足"
	case ReasonWinRMDisabled:
		return "目标主机未开启 WinRM"
	case ReasonOSUnsupported:
		return "目标系统不在支持范围"
	case ReasonCancelled:
		return "任务已取消"
	default:
		return "采集执行失败，请查看节点日志"
	}
}

func (e *Executor) emit(body *nodev1.NodeMessage) bool {
	if e.reporter == nil || body == nil {
		return false
	}
	if _, err := e.reporter.Enqueue(body); err != nil {
		e.opts.Logf("executor: enqueue %T: %v", body.GetBody(), err)
		return false
	}
	return true
}

func (e *Executor) emitTaskEvent(taskID, status string, percent int, failures []Failure) bool {
	event := &nodev1.TaskEvent{TaskId: taskID, Status: status, Percent: int32(percent)}
	for _, failure := range failures {
		event.Failures = append(event.Failures, &nodev1.HostFailure{
			Target: failure.Target, Reason: failure.Reason, Detail: failure.Detail,
		})
	}
	msg := &nodev1.NodeMessage{Body: &nodev1.NodeMessage_TaskEvent{TaskEvent: event}}
	if status == StatusRunning {
		return e.emit(msg)
	}
	// 终态先入队再清检查点。持久化持续失败时保留恢复边界。
	for attempt := 0; attempt < 3; attempt++ {
		if e.emit(msg) {
			return true
		}
	}
	e.opts.Logf("executor: task %s terminal event %s not persisted", taskID, status)
	return false
}

func (e *Executor) emitHostResults(taskID string, out outcome) bool {
	// 单个批次失败后仍尝试上报审计，所有结果都持久化后才推进检查点。
	ok := true
	send := func(message *nodev1.NodeMessage) {
		if !e.emit(message) {
			ok = false
		}
	}
	if len(out.result.Hosts) > 0 {
		batch := &nodev1.HostBatch{TaskId: taskID}
		for _, host := range out.result.Hosts {
			batch.Hosts = append(batch.Hosts, &nodev1.HostRecord{
				Ip:          host.IP,
				Hostname:    host.Hostname,
				Source:      host.Source,
				PayloadJson: host.PayloadJSON,
				CollectedAt: host.CollectedAt.Unix(),
			})
		}
		send(&nodev1.NodeMessage{Body: &nodev1.NodeMessage_HostBatch{HostBatch: batch}})
	}
	if len(out.result.Connections) > 0 {
		batch := &nodev1.ConnectionBatch{}
		for _, conn := range out.result.Connections {
			batch.Items = append(batch.Items, &nodev1.Connection{
				SrcIp: conn.SrcIP, DstIp: conn.DstIP, DstPort: conn.DstPort, Process: conn.Process,
				FirstSeen: conn.FirstSeen, LastSeen: conn.LastSeen, Count: conn.Count,
			})
		}
		send(&nodev1.NodeMessage{Body: &nodev1.NodeMessage_ConnectionBatch{ConnectionBatch: batch}})
	}
	if len(out.audits) > 0 {
		for _, entry := range out.audits {
			entry.TaskId = taskID
		}
		send(&nodev1.NodeMessage{Body: &nodev1.NodeMessage_AuditBatch{
			AuditBatch: &nodev1.AuditBatch{Items: out.audits},
		}})
	}
	if len(out.result.Metrics) > 0 {
		send(&nodev1.NodeMessage{Body: &nodev1.NodeMessage_MetricBatch{
			MetricBatch: &nodev1.MetricBatch{Points: out.result.Metrics},
		}})
	}
	if len(out.result.AgentInstalls) > 0 {
		batch := &nodev1.AgentInstallBatch{}
		for _, report := range out.result.AgentInstalls {
			batch.Items = append(batch.Items, &nodev1.AgentInstallReport{
				TaskId:         report.TaskID,
				Target:         report.Target,
				Action:         report.Action,
				Reason:         report.Reason,
				OsName:         report.OSName,
				OsVersion:      report.OSVersion,
				Arch:           report.Arch,
				Mode:           report.Mode,
				Fallback:       report.Fallback,
				FallbackReason: report.FallbackReason,
				AgentVersion:   report.AgentVersion,
			})
		}
		send(&nodev1.NodeMessage{Body: &nodev1.NodeMessage_AgentInstallBatch{AgentInstallBatch: batch}})
	}
	return ok
}
