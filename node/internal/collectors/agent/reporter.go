package agent

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"log"
	"os"
	"strings"
	"sync"

	"sync/atomic"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/credentials/insecure"
)

// errControlExpired 下发的控制指令已超过有效期，不再执行。
var errControlExpired = errors.New("control instruction expired")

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
	// InstanceID 本次安装的 Agent 实例标识（重新安装生成新值），随每次上报携带并用于控制指令实例隔离。
	InstanceID string
	// Now 当前时间函数（测试可注入）；零值 time.Now。
	Now func() time.Time
	// ControlResultTimeout 单次回传控制结果的超时（默认 15 秒）。
	ControlResultTimeout time.Duration
	// ControlResultAttempts 回传控制结果的最大尝试次数（默认 3）。
	ControlResultAttempts int
	// ControlResultRetryDelay 回传失败后的重试间隔（默认 500 毫秒）。
	ControlResultRetryDelay time.Duration
}

func (c ReporterConfig) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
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
	if c.ControlResultTimeout <= 0 {
		c.ControlResultTimeout = 15 * time.Second
	}
	if c.ControlResultAttempts <= 0 {
		c.ControlResultAttempts = 3
	}
	if c.ControlResultRetryDelay <= 0 {
		c.ControlResultRetryDelay = 500 * time.Millisecond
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

	tlsMu  sync.Mutex
	tlsCfg *tls.Config

	// 复用 gRPC 客户端连接：避免每个上报周期重新建立 TCP + mTLS 握手产生 CPU 峰值。
	connMu sync.Mutex
	conn   *grpc.ClientConn

	ctrlMu   sync.Mutex
	executed map[string]time.Time
}

// NewReporter 创建上报器。
func NewReporter(cfg ReporterConfig, ctrl *ControlHandler) *Reporter {
	cfg = cfg.normalize()
	return &Reporter{
		cfg:      cfg,
		queue:    NewBoundedQueue[*nodev1.AgentReport](cfg.MaxQueue),
		ctrl:     ctrl,
		executed: make(map[string]time.Time),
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

// clientTLSConfig 首次建立连接时加载证书并缓存到内存：既避免重复解析证书产生 CPU 峰值，
// 也保证卸载删除证书文件后仍能回传最后一条控制指令执行结果。
func (r *Reporter) clientTLSConfig() (*tls.Config, error) {
	r.tlsMu.Lock()
	defer r.tlsMu.Unlock()
	if r.tlsCfg != nil {
		return r.tlsCfg, nil
	}
	cfg, err := BuildAgentTLSConfig(r.cfg.TLSCertFile, r.cfg.TLSKeyFile, r.cfg.TLSCAFile, r.cfg.ServerName)
	if err != nil {
		return nil, err
	}
	r.tlsCfg = cfg
	return cfg, nil
}

// getConn 返回可复用的 gRPC 客户端连接；不存在时建立。连接异常时由调用方 resetConn 丢弃重建。
func (r *Reporter) getConn(ctx context.Context) (*grpc.ClientConn, error) {
	r.connMu.Lock()
	defer r.connMu.Unlock()
	if r.conn != nil {
		return r.conn, nil
	}
	conn, err := r.dial(ctx)
	if err != nil {
		return nil, err
	}
	r.conn = conn
	return conn, nil
}

func (r *Reporter) resetConn(conn *grpc.ClientConn) {
	if conn == nil {
		return
	}
	r.connMu.Lock()
	if r.conn == conn {
		r.conn = nil
	}
	r.connMu.Unlock()
	_ = conn.Close()
}

func (r *Reporter) dial(ctx context.Context) (*grpc.ClientConn, error) {
	if r.dialFn != nil {
		return r.dialFn(ctx)
	}
	opts := []grpc.DialOption{}
	if r.cfg.TLSEnabled {
		tlsCfg, err := r.clientTLSConfig()
		if err != nil {
			return nil, err
		}
		opts = append(opts, grpc.WithTransportCredentials(credentials.NewTLS(tlsCfg)))
	} else {
		opts = append(opts, grpc.WithTransportCredentials(insecure.NewCredentials()))
	}
	return grpc.NewClient(r.cfg.Addr, opts...)
}

func (r *Reporter) stampInstance(report *nodev1.AgentReport) {
	if report != nil && report.GetInstanceId() == "" && r.cfg.InstanceID != "" {
		report.InstanceId = r.cfg.InstanceID
	}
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

	conn, err := r.getConn(ctx)
	if err != nil {
		requeue(batch)
		return err
	}
	resetOnError := func() { r.resetConn(conn) }

	client := nodev1.NewAgentServiceClient(conn)
	stream, err := client.Report(ctx)
	if err != nil {
		resetOnError()
		requeue(batch)
		return err
	}

	sentCount := uint64(0)
	if needCap {
		first := &nodev1.AgentReport{
			HostIp:       r.cfg.HostIP,
			InstanceId:   r.cfg.InstanceID,
			Capabilities: ToProtoCapabilities(caps),
			CollectedAt:  time.Now().Unix(),
		}
		if err := stream.Send(first); err != nil {
			resetOnError()
			requeue(batch)
			return err
		}
		sentCount++
	}

	for _, b := range batch {
		r.stampInstance(b)
		if err := stream.Send(b); err != nil {
			resetOnError()
			requeue(batch)
			return err
		}
		sentCount++
	}

	ack, err := stream.CloseAndRecv()
	if err != nil {
		resetOnError()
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
	// 控制指令按 Ack 中的实例标识、有效期与指令标识执行一次，并回传执行结果；
	// 结果回传失败不回滚已确认的上报批次，也不会把同一指令反复执行。
	if ack.GetControlAction() != "" && r.ctrl != nil {
		r.handleControl(ctx, ack)
	}
	return nil
}

// handleControl 校验并执行下发的远程控制指令：
//   - 目标实例不匹配（重新安装后的其他实例）或已过期：不执行；
//   - 同一 control_id 重复下发：只执行一次；
//   - 执行成功后先回传结果，再启动延迟清理，最后由 ControlHandler.Stop 结束进程/服务；
//   - 执行失败时回传失败原因并保持运行，避免把“下发成功”等同于“执行成功”。
func (r *Reporter) handleControl(ctx context.Context, ack *nodev1.AgentAck) {
	action := strings.TrimSpace(ack.GetControlAction())
	if action != ControlActionStop && action != ControlActionUninstall {
		return
	}
	if target := strings.TrimSpace(ack.GetInstanceId()); target != "" && target != r.cfg.InstanceID {
		log.Printf("agent: ignore control %q for other instance", action)
		return
	}
	controlID := strings.TrimSpace(ack.GetControlId())
	now := r.cfg.now()
	var execErr error
	switch {
	case ack.GetExpiresAt() > 0 && now.Unix() > ack.GetExpiresAt():
		execErr = errControlExpired
	case controlID != "" && r.alreadyExecuted(controlID, now):
		return
	default:
		if controlID != "" {
			r.markExecuted(controlID, now)
		}
		execErr = r.ctrl.Execute(action)
		if execErr != nil {
			log.Printf("agent: control %q (id=%s) failed: %v", action, controlID, execErr)
		}
	}
	result := &nodev1.AgentReport{
		HostIp:     r.cfg.HostIP,
		InstanceId: r.cfg.InstanceID,
		ControlResult: &nodev1.AgentControlResult{
			ControlId:  controlID,
			InstanceId: r.cfg.InstanceID,
			Action:     action,
			Ok:         execErr == nil,
			Error:      controlResultErrorText(execErr),
			ExecutedAt: r.cfg.now().Unix(),
			HostIp:     r.cfg.HostIP,
		},
	}
	r.sendControlResult(ctx, result)
	if execErr == nil {
		if err := r.ctrl.RunDeferredCleanup(); err != nil {
			log.Printf("agent: start deferred cleanup: %v", err)
		}
		r.ctrl.Stop()
	}
}

// sendControlResult 通过独立短流回传控制指令执行结果，单次超时与重试次数可配置（默认 15 秒、3 次）。
// 使用内存缓存的 TLS 配置，卸载删除证书文件后仍可回传。
func (r *Reporter) sendControlResult(ctx context.Context, result *nodev1.AgentReport) {
	attempts := r.cfg.ControlResultAttempts
	for attempt := 1; attempt <= attempts; attempt++ {
		err := r.sendControlResultOnce(ctx, result)
		if err == nil {
			return
		}
		if attempt == attempts {
			log.Printf("agent: send control result failed after %d attempts: %v", attempts, err)
			return
		}
		log.Printf("agent: send control result attempt %d failed: %v", attempt, err)
		timer := time.NewTimer(r.cfg.ControlResultRetryDelay)
		select {
		case <-ctx.Done():
			timer.Stop()
			return
		case <-timer.C:
		}
	}
}

func (r *Reporter) sendControlResultOnce(ctx context.Context, result *nodev1.AgentReport) error {
	timeoutCtx, cancel := context.WithTimeout(ctx, r.cfg.ControlResultTimeout)
	defer cancel()
	conn, err := r.getConn(timeoutCtx)
	if err != nil {
		return err
	}
	stream, err := nodev1.NewAgentServiceClient(conn).Report(timeoutCtx)
	if err != nil {
		r.resetConn(conn)
		return err
	}
	if err := stream.Send(result); err != nil {
		r.resetConn(conn)
		return err
	}
	if _, err := stream.CloseAndRecv(); err != nil {
		r.resetConn(conn)
		return err
	}
	return nil
}

func (r *Reporter) alreadyExecuted(controlID string, now time.Time) bool {
	r.ctrlMu.Lock()
	defer r.ctrlMu.Unlock()
	expireBefore := now.Add(-30 * time.Minute)
	for id, at := range r.executed {
		if at.Before(expireBefore) {
			delete(r.executed, id)
		}
	}
	_, ok := r.executed[controlID]
	return ok
}

func (r *Reporter) markExecuted(controlID string, now time.Time) {
	r.ctrlMu.Lock()
	r.executed[controlID] = now
	r.ctrlMu.Unlock()
}

// controlResultErrorText 将内部错误映射为可回传控制台的产品级错误原因（不暴露内部路径或敏感值）。
func controlResultErrorText(err error) string {
	if err == nil {
		return ""
	}
	if errors.Is(err, errControlExpired) {
		return "指令已过期，未执行"
	}
	msg := err.Error()
	switch {
	case strings.Contains(msg, "unowned agent"):
		return "Agent 目录归属校验未通过"
	case strings.Contains(msg, "unsafe agent"), strings.Contains(msg, "invalid agent"):
		return "Agent 目录无效"
	case strings.Contains(msg, "service stop timeout"):
		return "Agent 服务停止超时"
	case strings.Contains(msg, "open service"), strings.Contains(msg, "delete service"), strings.Contains(msg, "disable service"):
		return "Agent 服务控制失败"
	default:
		return "Agent 控制指令执行失败"
	}
}
