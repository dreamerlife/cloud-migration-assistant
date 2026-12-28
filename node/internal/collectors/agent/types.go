package agent

import (
	"fmt"
	"strconv"
	"strings"
	"time"
)

const (
	// ModeEBPFPoll 表示 eBPF 补充 + 1 秒轮询均已启用。
	ModeEBPFPoll = "ebpf+poll"
	// ModePoll 表示仅 1 秒轮询（eBPF 不可用或关闭时的回退模式）。
	ModePoll = "poll"

	// DefaultPollInterval 默认轮询间隔 1 秒。
	DefaultPollInterval = time.Second
	// DefaultSampleInterval 默认性能采样间隔 10 秒（T3-01 使用）。
	DefaultSampleInterval = 10 * time.Second
	// DefaultShortConnThreshold 短连接判定阈值 5 秒。
	DefaultShortConnThreshold = 5 * time.Second
	// DefaultDedupeWindow 轮询与 eBPF 事件去重窗口 5 秒。
	DefaultDedupeWindow = 5 * time.Second
	// DefaultRetention 已关闭连接记录在内存中保留时长 60 秒（防止长期运行内存增长）。
	DefaultRetention = 60 * time.Second
	// DefaultCPULimitPercent 默认 CPU 自限 2%。
	DefaultCPULimitPercent = 2.0
	// DefaultMemoryLimitMB 默认内存上限 100 MB。
	DefaultMemoryLimitMB = 100
	// EBPFMinKernelMajor / EBPFMinKernelMinor：eBPF 补充的最低内核版本 4.18。
	EBPFMinKernelMajor = 4
	EBPFMinKernelMinor = 18
	// EBPFAttachPoint eBPF 挂载点（原始 tracepoint，内核 4.16+）。
	EBPFAttachPoint = "raw_tracepoint/inet_sock_set_state"

	// TCP 状态常量（与内核 TCP_ESTABLISHED 等一致）。
	TCPEstablished = 1
	TCPSynSent     = 2
	TCPSynRecv     = 3
	TCPFinWait1    = 4
	TCPFinWait2    = 5
	TCPTimeWait    = 6
	TCPClose       = 7
	TCPCloseWait   = 8
	TCPLastAck     = 9
	TCPListen      = 10
	TCPClosing     = 11
	TCPNewSynRecv  = 12

	protoTCP = 6
)

// Config Agent 短连接采集配置。
type Config struct {
	// PollInterval 轮询间隔，默认 1 秒。
	PollInterval time.Duration `json:"poll_interval"`
	// SampleInterval 性能采样间隔（T3-01 使用），默认 10 秒。
	SampleInterval time.Duration `json:"sample_interval"`
	// ShortConnThreshold 短连接判定阈值，默认 5 秒。
	ShortConnThreshold time.Duration `json:"short_conn_threshold"`
	// DedupeWindow 轮询与 eBPF 事件去重窗口，默认 5 秒。
	DedupeWindow time.Duration `json:"dedupe_window"`
	// Retention 已关闭记录保留时长，默认 60 秒。
	Retention time.Duration `json:"retention"`
	// ProcNetDir /proc/net 目录（测试可替换）。
	ProcNetDir string `json:"proc_net_dir"`
	// DisableEBPF 是否禁用 eBPF 补充（默认 false，即内核 ≥ 4.18 时尝试启用；失败自动回退轮询）。
	DisableEBPF bool `json:"disable_ebpf"`
	// DisableSockDiag 是否禁用 netlink sock_diag（只使用 /proc/net，用于测试与降级）。
	DisableSockDiag bool `json:"disable_sock_diag"`
	// CPULimitPercent CPU 自限百分比（100% = 1 核），默认 2。
	CPULimitPercent float64 `json:"cpu_limit_percent"`
	// MemoryLimitMB 内存上限（MB），默认 100；通过 GOMEMLIMIT 施加软限制。
	MemoryLimitMB int `json:"memory_limit_mb"`
	// KernelReleaseOverride 覆盖内核版本探测（测试用）。
	KernelReleaseOverride string `json:"-"`
}

// DefaultConfig 返回默认配置。
func DefaultConfig() Config {
	return Config{
		PollInterval:       DefaultPollInterval,
		SampleInterval:     DefaultSampleInterval,
		ShortConnThreshold: DefaultShortConnThreshold,
		DedupeWindow:       DefaultDedupeWindow,
		Retention:          DefaultRetention,
		ProcNetDir:         "/proc/net",
		CPULimitPercent:    DefaultCPULimitPercent,
		MemoryLimitMB:      DefaultMemoryLimitMB,
	}
}

// Normalize 填充零值默认项并修正非法值。
func (c Config) Normalize() Config {
	d := DefaultConfig()
	if c.PollInterval <= 0 {
		c.PollInterval = d.PollInterval
	}
	if c.SampleInterval <= 0 {
		c.SampleInterval = d.SampleInterval
	}
	if c.ShortConnThreshold <= 0 {
		c.ShortConnThreshold = d.ShortConnThreshold
	}
	if c.DedupeWindow <= 0 {
		c.DedupeWindow = d.DedupeWindow
	}
	if c.Retention <= 0 {
		c.Retention = d.Retention
	}
	if c.ProcNetDir == "" {
		c.ProcNetDir = d.ProcNetDir
	}
	if c.CPULimitPercent <= 0 {
		c.CPULimitPercent = d.CPULimitPercent
	}
	if c.MemoryLimitMB <= 0 {
		c.MemoryLimitMB = d.MemoryLimitMB
	}
	return c
}

// Validate 校验配置。
func (c Config) Validate() error {
	if c.PollInterval < 0 || c.SampleInterval < 0 || c.ShortConnThreshold < 0 ||
		c.DedupeWindow < 0 || c.Retention < 0 {
		return fmt.Errorf("interval/threshold must be non-negative")
	}
	if c.CPULimitPercent < 0 || c.MemoryLimitMB < 0 {
		return fmt.Errorf("resource limits must be non-negative")
	}
	return nil
}

// EBPFCapability eBPF 补充能力状态。
type EBPFCapability struct {
	KernelEligible bool   `json:"kernel_eligible"`
	Active         bool   `json:"active"`
	AttachPoint    string `json:"attach_point,omitempty"`
	Reason         string `json:"reason,omitempty"`
}

// Capabilities 采集器能力上报结构（随 Agent 上报，T3-01 接入协议）。
type Capabilities struct {
	OS                  string         `json:"os"`
	Arch                string         `json:"arch"`
	KernelRelease       string         `json:"kernel_release"`
	KernelVersion       string         `json:"kernel_version"`
	KernelMinForEBPF    string         `json:"kernel_min_for_ebpf"`
	ProcNetAvailable    bool           `json:"proc_net_available"`
	ProcNetError        string         `json:"proc_net_error,omitempty"`
	SockDiagAvailable   bool           `json:"sock_diag_available"`
	SockDiagError       string         `json:"sock_diag_error,omitempty"`
	EBPF                EBPFCapability `json:"ebpf"`
	Mode                string         `json:"mode"`
	Fallback            bool           `json:"fallback"`
	FallbackReason      string         `json:"fallback_reason,omitempty"`
	PollIntervalMS      int64          `json:"poll_interval_ms"`
	ShortConnThresholdS float64        `json:"short_conn_threshold_s"`
	CPULimitPercent     float64        `json:"cpu_limit_percent"`
	MemoryLimitMB       int            `json:"memory_limit_mb"`
	GOMemLimitBytes     int64          `json:"go_mem_limit_bytes"`
	MemoryLimitApplied  bool           `json:"memory_limit_applied"`
}

// Conn 一条 TCP 连接（来自 /proc/net 或 sock_diag 或 eBPF）。
type Conn struct {
	Proto      string `json:"proto"`
	Family     int    `json:"family"`
	LocalAddr  string `json:"local_addr"`
	LocalPort  uint16 `json:"local_port"`
	RemoteAddr string `json:"remote_addr"`
	RemotePort uint16 `json:"remote_port"`
	State      int    `json:"state"`
	StateName  string `json:"state_name"`
	UID        uint32 `json:"uid"`
	Inode      uint64 `json:"inode"`
	PID        uint32 `json:"pid,omitempty"`
}

// Key 返回连接唯一键（用于轮询/eBPF 去重）。
// 格式与 net.JoinHostPort 一致：proto|localHost:localPort|remoteHost:remotePort，
// IPv6 地址带方括号。
func (c Conn) Key() string {
	b := make([]byte, 0, len(c.Proto)+len(c.LocalAddr)+len(c.RemoteAddr)+24)
	b = append(b, c.Proto...)
	b = append(b, '|')
	b = appendHostPort(b, c.LocalAddr, c.LocalPort)
	b = append(b, '|')
	b = appendHostPort(b, c.RemoteAddr, c.RemotePort)
	return string(b)
}

func appendHostPort(b []byte, host string, port uint16) []byte {
	if strings.ContainsRune(host, ':') && !strings.HasPrefix(host, "[") {
		b = append(b, '[')
		b = append(b, host...)
		b = append(b, ']')
	} else {
		b = append(b, host...)
	}
	b = append(b, ':')
	return strconv.AppendUint(b, uint64(port), 10)
}

// Trackable 是否是需要跟踪的 TCP 连接状态（排除 LISTEN、CLOSE、TIME_WAIT）。
func (c Conn) Trackable() bool {
	switch c.State {
	case TCPListen, TCPClose, TCPTimeWait:
		return false
	default:
		return c.State > 0
	}
}

// TCPStateName 返回 TCP 状态名。
func TCPStateName(state int) string {
	switch state {
	case TCPEstablished:
		return "ESTABLISHED"
	case TCPSynSent:
		return "SYN_SENT"
	case TCPSynRecv:
		return "SYN_RECV"
	case TCPFinWait1:
		return "FIN_WAIT1"
	case TCPFinWait2:
		return "FIN_WAIT2"
	case TCPTimeWait:
		return "TIME_WAIT"
	case TCPClose:
		return "CLOSE"
	case TCPCloseWait:
		return "CLOSE_WAIT"
	case TCPLastAck:
		return "LAST_ACK"
	case TCPListen:
		return "LISTEN"
	case TCPClosing:
		return "CLOSING"
	case TCPNewSynRecv:
		return "NEW_SYN_RECV"
	default:
		return fmt.Sprintf("UNKNOWN(%d)", state)
	}
}

// Direction 连接方向（来自 eBPF 状态迁移推断）。
const (
	DirectionOutbound = "outbound"
	DirectionInbound  = "inbound"
	DirectionUnknown  = "unknown"
)

// Source 采集来源标识。
const (
	SourcePoll = "poll"
	SourceEBPF = "ebpf"
)

// EventKind 事件类型。
const (
	EventNew    = "new"
	EventMerged = "merged"
	EventClosed = "closed"
)

// Record 去重后的连接记录。
type Record struct {
	Key        string    `json:"key"`
	Conn       Conn      `json:"conn"`
	Direction  string    `json:"direction,omitempty"`
	Sources    []string  `json:"sources"`
	FirstSeen  time.Time `json:"first_seen"`
	LastSeen   time.Time `json:"last_seen"`
	Closed     bool      `json:"closed"`
	ClosedAt   time.Time `json:"closed_at,omitempty"`
	ShortConn  bool      `json:"short_conn"`
	ObservedMS int64     `json:"observed_ms"`
}

// Event 采集事件（供验证工具与 T3-01 上报消费）。
type Event struct {
	Kind      string    `json:"kind"`
	Source    string    `json:"source"`
	Key       string    `json:"key,omitempty"`
	Conn      Conn      `json:"conn,omitempty"`
	Direction string    `json:"direction,omitempty"`
	Sources   []string  `json:"sources,omitempty"`
	FirstSeen time.Time `json:"first_seen,omitempty"`
	LastSeen  time.Time `json:"last_seen,omitempty"`
	Time      time.Time `json:"time"`
}

// EBPFConn eBPF 上报的连接事件。
type EBPFConn struct {
	Conn
	OldState  int
	NewState  int
	Direction string
	PID       uint32
	TGID      uint32
	Time      time.Time
}

// Stats 运行统计。
type Stats struct {
	PollCycles              uint64  `json:"poll_cycles"`
	PollErrors              uint64  `json:"poll_errors"`
	PollConnections         uint64  `json:"poll_connections"`
	LastPollDurationMS      float64 `json:"last_poll_duration_ms"`
	LastPollAt              string  `json:"last_poll_at,omitempty"`
	PollErrorLast           string  `json:"poll_error_last,omitempty"`
	PollErrorFirst          string  `json:"poll_error_first,omitempty"`
	EffectivePollIntervalMS float64 `json:"effective_poll_interval_ms"`
	ThrottledCycles         uint64  `json:"throttled_cycles"`
	EBPFEvents              uint64  `json:"ebpf_events"`
	EBPFLostSamples         uint64  `json:"ebpf_lost_samples"`
	EBPFErrorLast           string  `json:"ebpf_error_last,omitempty"`
	NewConnections          uint64  `json:"new_connections"`
	MergedEvents            uint64  `json:"merged_events"`
	DuplicateEvents         uint64  `json:"duplicate_events"`
	ClosedConnections       uint64  `json:"closed_connections"`
	ShortConnections        uint64  `json:"short_connections"`
	WindowNew5s             uint64  `json:"window_new_5s"`
	RecordsRetained         int     `json:"records_retained"`
}
