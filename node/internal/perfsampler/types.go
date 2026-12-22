// Package perfsampler 实现无代理 60 秒持续性能采样作业的调度、持久化、授权、停止与恢复（A-03）。
package perfsampler

import (
	"context"
	"log"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/collectors/linux"
	"cma/node/internal/collectors/metrics"
	"cma/node/internal/collectors/windows"
	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
)

const (
	// StatusPending 待启动（本地短暂状态，上报时映射为 running）。
	StatusPending = "pending"
	// StatusRunning 采样中。
	StatusRunning = "running"
	// StatusDegraded 采样异常（可恢复失败或离线授权耗尽）。
	StatusDegraded = "degraded"
	// StatusStopping 停止中（保留给持久化恢复）。
	StatusStopping = "stopping"
	// StatusCompleted 已到期。
	StatusCompleted = "completed"
	// StatusStopped 已停止。
	StatusStopped = "stopped"
	// StatusFailed 不可恢复失败。
	StatusFailed = "failed"

	DesiredRunning = "running"
	DesiredStopped = "stopped"

	// maxAuthorization 单次签发最长离线采样授权（90 分钟）。
	maxAuthorization = 90 * time.Minute
	// defaultMinRenewInterval 每次签发满 30 分钟后才接受在线复核续期。
	defaultMinRenewInterval = 30 * time.Minute
)

// JumpHost 采样作业的跳板机配置（只含地址与凭据别名，不含凭据明文）。
type JumpHost struct {
	Address         string `json:"address"`
	CredentialAlias string `json:"credential_alias"`
}

// Job 逐主机无代理采样作业（持久化到节点 upload.db 的 perf_sampler_job 表）。
type Job struct {
	SamplingID         string            `json:"sampling_id"`
	Revision           uint64            `json:"revision"`
	ProjectID          string            `json:"project_id"`
	TaskID             string            `json:"task_id,omitempty"`
	HostID             string            `json:"host_id"`
	Target             string            `json:"target"`
	Method             string            `json:"method"`
	CredentialAlias    string            `json:"credential_alias"`
	JumpHosts          []JumpHost        `json:"jump_hosts,omitempty"`
	CredentialVersions map[string]string `json:"credential_versions,omitempty"`
	Operator           string            `json:"operator,omitempty"`
	StartedAt          int64             `json:"started_at"`
	ExpiresAt          int64             `json:"expires_at"`
	IssuedAt           int64             `json:"issued_at"`
	AuthorizedUntil    int64             `json:"authorized_until"`
	DesiredStatus      string            `json:"desired_status"`
	Status             string            `json:"status"`
	StopReason         string            `json:"stop_reason,omitempty"`
	NextRunAt          int64             `json:"next_run_at"`
	LastSampledAt      int64             `json:"last_sampled_at,omitempty"`
	FailureCount       int               `json:"failure_count"`
	FailureReason      string            `json:"failure_reason,omitempty"`
	ReportPending      bool              `json:"report_pending,omitempty"`
	UpdatedAt          int64             `json:"updated_at"`
}

// StoredJob 持久化存储记录（由 buffer.Queue 的 perf_sampler_job 表提供）。
type StoredJob struct {
	SamplingID string
	Payload    []byte
	UpdatedAt  time.Time
}

// JobStore 采样作业持久化端口。
type JobStore interface {
	LoadJobs() ([]StoredJob, error)
	SaveJob(job StoredJob) error
	DeleteJob(samplingID string) error
}

// SessionOpener 打开目标主机受控会话（executor.Router / linux.Collector / windows.Collector 均满足）。
type SessionOpener interface {
	Open(ctx context.Context, req executor.Request) (executor.Session, error)
}

// CredentialVersionChecker 校验节点 vault 中凭据当前版本与作业绑定的版本一致。
type CredentialVersionChecker interface {
	Version(alias string) (string, error)
}

// MetricSink 指标预聚合出口（*aggregator.Aggregator 满足）。
type MetricSink interface {
	AddBatch(samples []aggregator.Sample)
}

// Enqueuer 本地持久上报队列出口（*buffer.Queue 满足，自动分配 seq > 0）。
type Enqueuer interface {
	Enqueue(body *nodev1.NodeMessage) (uint64, error)
}

// RoundSampler 单轮采样器（linux.MetricSampler / windows.MetricSampler 均满足）。
type RoundSampler interface {
	Sample(ctx context.Context, runner executor.CommandRunner, now time.Time) (metrics.SamplingRound, error)
}

// SamplerFactory 按 method 创建单主机采样器（测试可注入假实现）。
type SamplerFactory func(method string) RoundSampler

// Options 调度器参数；零值使用默认值。
type Options struct {
	Store             JobStore
	Opener            SessionOpener
	Credentials       CredentialVersionChecker
	Metrics           MetricSink
	Enqueuer          Enqueuer
	Concurrency       int
	Interval          time.Duration
	HostTimeout       time.Duration
	MaxActiveJobs     int
	TerminalRetention time.Duration
	TickInterval      time.Duration
	Backoff           []time.Duration
	MinRenewInterval  time.Duration
	// DisableStagger 关闭初始错峰（仅测试使用；生产按 sampling_id 在周期内错峰）。
	DisableStagger bool
	SamplerFactory SamplerFactory
	Now            func() time.Time
	Logf           func(format string, args ...any)
}

func (o Options) normalized() Options {
	if o.Concurrency <= 0 {
		o.Concurrency = 20
	}
	if o.Interval <= 0 {
		o.Interval = 60 * time.Second
	}
	if o.HostTimeout <= 0 {
		o.HostTimeout = 30 * time.Second
	}
	if o.MaxActiveJobs <= 0 {
		o.MaxActiveJobs = 500
	}
	if o.TerminalRetention <= 0 {
		o.TerminalRetention = 7 * 24 * time.Hour
	}
	if o.TickInterval <= 0 {
		o.TickInterval = time.Second
	}
	if len(o.Backoff) == 0 {
		o.Backoff = []time.Duration{60 * time.Second, 5 * time.Minute, 15 * time.Minute}
	}
	if o.MinRenewInterval <= 0 {
		o.MinRenewInterval = defaultMinRenewInterval
	}
	if o.SamplerFactory == nil {
		o.SamplerFactory = defaultSamplerFactory
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	if o.Logf == nil {
		o.Logf = log.Printf
	}
	return o
}

func defaultSamplerFactory(method string) RoundSampler {
	switch method {
	case "ssh":
		return linux.NewMetricSampler()
	case "winrm":
		return windows.NewMetricSampler()
	default:
		return nil
	}
}

// Stats 调度器运行统计（供日志、测试与容量评估）。
type Stats struct {
	ActiveJobs        int
	InFlight          int
	MaxInFlight       int
	Dispatched        uint64
	Succeeded         uint64
	Failed            uint64
	Degraded          uint64
	Completed         uint64
	Stopped           uint64
	CapacityRejected  uint64
	ReportFailures    uint64
	ReportRetries     uint64
	LastRoundDuration time.Duration
}
