package agent

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"os"
	"sync"

	"sync/atomic"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/credentials/insecure"
)

// ReporterConfig AgentService.Report 客户端流上报配置。
type ReporterConfig struct {
	Addr        string
	HostIP      string
	TLSEnabled  bool
	TLSCertFile string
	TLSKeyFile  string
	TLSCAFile   string
	ServerName  string
	MaxQueue    int
	RetryMin    time.Duration
	RetryMax    time.Duration
	// InstallToken 安装令牌（T3-02 安装脚本写入令牌文件，T3-03 用于换取 Agent 客户端证书）；
	// 仅保存在内存，不写日志、不回传。
	InstallToken string
}

func (c ReporterConfig) normalize() ReporterConfig {
	if c.MaxQueue <= 0 {
		c.MaxQueue = 512
	}
	if c.RetryMin <= 0 {
		c.RetryMin = time.Second
	}
	if c.RetryMax <= 0 {
		c.RetryMax = 30 * time.Second
	}
	return c
}

// BuildAgentTLSConfig 构造 mTLS 客户端 TLS 配置（TLS 1.2+）。
func BuildAgentTLSConfig(certFile, keyFile, caFile, serverName string) (*tls.Config, error) {
	cert, err := tls.LoadX509KeyPair(certFile, keyFile)
	if err != nil {
		return nil, fmt.Errorf("load client key pair: %w", err)
	}
	caPEM, err := os.ReadFile(caFile)
	if err != nil {
		return nil, fmt.Errorf("read ca cert: %w", err)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(caPEM) {
		return nil, fmt.Errorf("append ca cert failed")
	}
	// 采集节点 AgentService 使用节点证书（CN=node_id、无 SAN、EKU 为 clientAuth），
	// 因此按 CA 链校验证书而不做主机名校验（T3-03）。
	return &tls.Config{
		MinVersion:            tls.VersionTLS12,
		Certificates:          []tls.Certificate{cert},
		RootCAs:               pool,
		ServerName:            serverName,
		InsecureSkipVerify:    true,
		VerifyPeerCertificate: ChainOnlyVerify(pool, time.Now),
	}, nil
}

// ToProtoCapabilities 将采集器 Capabilities 转为 proto 结构随首包上报。
func ToProtoCapabilities(caps Capabilities) *nodev1.AgentCapabilities {
	return &nodev1.AgentCapabilities{
		Os:                caps.OS,
		Arch:              caps.Arch,
		KernelRelease:     caps.KernelRelease,
		KernelVersion:     caps.KernelVersion,
		Mode:              caps.Mode,
		Fallback:          caps.Fallback,
		FallbackReason:    caps.FallbackReason,
		EbpfActive:        caps.EBPF.Active,
		SockDiagAvailable: caps.SockDiagAvailable,
		ProcNetAvailable:  caps.ProcNetAvailable,
		CpuLimitPercent:   caps.CPULimitPercent,
		MemoryLimitMb:     int32(caps.MemoryLimitMB),
	}
}

// ToProtoMetrics 将 MetricSample 切片转为 proto MetricPoint。
func ToProtoMetrics(hostIP string, samples []MetricSample) []*nodev1.MetricPoint {
	out := make([]*nodev1.MetricPoint, 0, len(samples))
	for _, s := range samples {
		out = append(out, &nodev1.MetricPoint{
			HostIp: hostIP,
			Metric: s.Metric,
			Ts:     s.TS,
			Avg:    s.Value,
			Max:    s.Value,
		})
	}
	return out
}

// Reporter 负责通过 mTLS gRPC 客户端流向采集节点 8443 上报并处理远程控制指令。
type Reporter struct {
	cfg     ReporterConfig
	queue   *BoundedQueue[*nodev1.AgentReport]
	ctrl    *ControlHandler
	dialFn  func(context.Context) (*grpc.ClientConn, error)
	sentMu  sync.Mutex
	sentCap bool
	sent    atomic.Uint64
}

// NewReporter 创建上报器。
func NewReporter(cfg ReporterConfig, ctrl *ControlHandler) *Reporter {
	cfg = cfg.normalize()
	return &Reporter{
		cfg:   cfg,
		queue: NewBoundedQueue[*nodev1.AgentReport](cfg.MaxQueue),
		ctrl:  ctrl,
	}
}

// Enqueue 将上报批次写入有界缓冲队列（防 OOM）。
func (r *Reporter) Enqueue(rep *nodev1.AgentReport) {
	if rep == nil {
		return
	}
	r.queue.Push(rep)
}

// QueueLen 返回待发送队列长度。
func (r *Reporter) QueueLen() int { return r.queue.Len() }

// Dropped 返回因有界队列满而丢弃的批次数。
func (r *Reporter) Dropped() uint64 { return r.queue.Dropped() }

// Sent 返回已成功发送的上报批次数（含首次能力上报）。
func (r *Reporter) Sent() uint64 { return r.sent.Load() }

func (r *Reporter) dial(ctx context.Context) (*grpc.ClientConn, error) {
	if r.dialFn != nil {
		return r.dialFn(ctx)
	}
	opts := []grpc.DialOption{}
	if r.cfg.TLSEnabled {
		tlsCfg, err := BuildAgentTLSConfig(r.cfg.TLSCertFile, r.cfg.TLSKeyFile, r.cfg.TLSCAFile, r.cfg.ServerName)
		if err != nil {
			return nil, err
		}
		opts = append(opts, grpc.WithTransportCredentials(credentials.NewTLS(tlsCfg)))
	} else {
		opts = append(opts, grpc.WithTransportCredentials(insecure.NewCredentials()))
	}
	return grpc.NewClient(r.cfg.Addr, opts...)
}

// FlushOnce 建立一次 AgentService.Report 客户端流发送所有缓冲批次（首次携带 capabilities）。
// 失败（建连、建流、发送或 Ack 失败）时把全部未确认批次按原顺序放回队列前端，等待下一次重试。
func (r *Reporter) FlushOnce(ctx context.Context, caps Capabilities) error {
	batch := r.queue.Drain()
	r.sentMu.Lock()
	needCap := !r.sentCap
	r.sentMu.Unlock()
	if len(batch) == 0 && !needCap {
		return nil
	}

	requeue := func(items []*nodev1.AgentReport) {
		r.queue.Prepend(items)
	}

	conn, err := r.dial(ctx)
	if err != nil {
		requeue(batch)
		return err
	}
	defer func() { _ = conn.Close() }()

	client := nodev1.NewAgentServiceClient(conn)
	stream, err := client.Report(ctx)
	if err != nil {
		requeue(batch)
		return err
	}

	sentCount := uint64(0)
	if needCap {
		first := &nodev1.AgentReport{
			HostIp:       r.cfg.HostIP,
			Capabilities: ToProtoCapabilities(caps),
			CollectedAt:  time.Now().Unix(),
		}
		if err := stream.Send(first); err != nil {
			requeue(batch)
			return err
		}
		sentCount++
	}

	for _, b := range batch {
		if err := stream.Send(b); err != nil {
			requeue(batch)
			return err
		}
		sentCount++
	}

	ack, err := stream.CloseAndRecv()
	if err != nil {
		requeue(batch)
		return err
	}
	if !ack.GetOk() {
		requeue(batch)
		return fmt.Errorf("agent: report rejected")
	}
	if needCap {
		r.sentMu.Lock()
		r.sentCap = true
		r.sentMu.Unlock()
	}
	r.sent.Add(sentCount)
	if ack != nil && ack.ControlAction != "" && r.ctrl != nil {
		return r.ctrl.Handle(ack.ControlAction)
	}
	return nil
}
