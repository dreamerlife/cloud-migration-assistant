package executor

import (
	"context"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// JumpHost 跳板机配置（T2-04 实现连接）。
type JumpHost struct {
	Address         string
	CredentialAlias string
}

// Request 单台主机的采集请求（由 CollectTask 转换）。
type Request struct {
	TaskID          string
	ProjectID       string
	Method          string
	Target          string
	CredentialAlias string
	Operator        string
	JumpHosts       []JumpHost
	Items           []string
	PerfDays        int32
	InstallToken    string
}

// CommandResult 单条白名单命令的执行结果。
type CommandResult struct {
	Stdout   []byte
	Stderr   []byte
	ExitCode int
}

// CommandRunner 是 executor 注入给采集器的受控命令执行器：
// 每条命令先经白名单精确校验并写审计，再通过采集器的连接执行。
type CommandRunner interface {
	Run(ctx context.Context, command string, sudo bool) (CommandResult, error)
}

// BatchCommandRunner 是 CommandRunner 的可选扩展：一次执行多条已逐条校验的只读命令。
// 本机 Windows Agent 的 PowerShell 实现用它把一轮配置采集合并为少量进程调用，
// 降低冷启动 CPU 峰值与工作集占用；结果按命令文本索引，语义与逐条 Run 一致。
type BatchCommandRunner interface {
	RunBatch(ctx context.Context, commands []string) (map[string]CommandResult, error)
}

// Session 是采集器建立的目标主机连接；Exec 为原始命令执行，只允许 executor 在
// 通过白名单校验后调用。
type Session interface {
	OS() string
	Exec(ctx context.Context, command string, sudo bool) (CommandResult, error)
	Close() error
}

// Collector 由 T2-03（Linux/SSH）与 T2-05（Windows/WinRM）实现：
//   - Open 建立连接（含跳板机与凭据），失败返回结构化错误；
//   - Collect 通过受控执行器 exec 逐条执行采集命令并解析结果。
type Collector interface {
	Open(ctx context.Context, req Request) (Session, error)
	Collect(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error)
}

// HostRecord 单台主机的结构化采集结果（写入 HostBatch）。
type HostRecord struct {
	IP          string
	Hostname    string
	Source      string
	PayloadJSON []byte
	CollectedAt time.Time
}

// Connection 跨主机连接记录（写入 ConnectionBatch，T2-03/T2-06 使用）。
type Connection struct {
	SrcIP     string
	DstIP     string
	DstPort   int32
	Process   string
	FirstSeen int64
	LastSeen  int64
	Count     int64
}

// AgentInstallReport Agent 安装结果（写入 AgentInstallBatch，T3-02）。
type AgentInstallReport struct {
	TaskID         string
	Target         string
	Action         string
	Reason         string
	OSName         string
	OSVersion      string
	Arch           string
	Mode           string
	Fallback       bool
	FallbackReason string
	AgentVersion   string
}

// CollectResult 单台主机的采集结果。
type CollectResult struct {
	Hosts         []HostRecord
	Connections   []Connection
	AgentInstalls []AgentInstallReport
	// Metrics 云 API 同步等产生的监控指标点（经 MetricBatch 上报，T3-04）。
	Metrics []*nodev1.MetricPoint
	// Audits 采集器自行执行受控安装动作时生成的审计记录（经白名单 runner 的命令已由 executor 记录）。
	Audits []*nodev1.AuditEntry
}

// Failure 主机级失败（TaskEvent.failures）。
type Failure struct {
	Target string
	Reason string
	Detail string
}

// FailureReason 结构化失败原因码（T2-06 定稿完整分类，禁止字符串模糊匹配驱动业务）。
type FailureReason string

const (
	ReasonCredentialInvalid  FailureReason = "credential_invalid"
	ReasonNetworkUnreachable FailureReason = "network_unreachable"
	ReasonConnectTimeout     FailureReason = "connect_timeout"
	ReasonPermissionDenied   FailureReason = "permission_denied"
	ReasonWinRMDisabled      FailureReason = "winrm_disabled"
	ReasonOSUnsupported      FailureReason = "os_unsupported"
	ReasonCancelled          FailureReason = "cancelled"
	ReasonUnknown            FailureReason = "unknown"
)

// ErrorClassifier 错误分类接口（T2-06 结构化六类分类，默认实现见 DefaultClassifier）。
type ErrorClassifier interface {
	Classify(err error) FailureReason
}

// ReasonedError 由采集器/传输层返回、自带原因码的错误（executor 优先采用）。
type ReasonedError interface {
	FailureReason() FailureReason
}
