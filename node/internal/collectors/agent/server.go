package agent

import (
	"context"
	"crypto/ecdsa"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"os"
	"strings"
	"sync"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/peer"
	"google.golang.org/grpc/status"
)

const (
	// DefaultAgentListen Agent 上报服务默认监听地址（TCP 8443，mTLS）。
	DefaultAgentListen = ":8443"
	// DefaultAgentCertTTL Agent 客户端证书默认有效期（1 年）。
	DefaultAgentCertTTL = 365 * 24 * time.Hour
	// agentBackfillThreshold 上报样本时间早于当前时间超过该阈值时视为断网重连后的历史补采（T3-14）。
	// 与聚合器 30 秒宽限期对齐：阈值内的样本仍由正常聚合路径处理。
	agentBackfillThreshold = 30 * time.Second
	// maxPendingBackfillPoints 单条流内暂存的历史样本上限（约 6 小时 × 9 指标的 10 秒样本），防止异常流占满内存。
	maxPendingBackfillPoints = 200000
	// DefaultAgentControlTTL 控制指令默认有效期：过期后不再下发、Agent 也不再执行。
	DefaultAgentControlTTL = 2 * time.Minute
	// agentInstanceActiveWindow 实例最近一次上报在此窗口内才视为活跃并可接收控制指令。
	agentInstanceActiveWindow = 90 * time.Second
)

var (
	// ErrInvalidToken 表示安装令牌无效、已过期或已用尽。
	ErrInvalidToken = errors.New("agent: invalid, expired, or exhausted install token")
	// ErrInvalidCSR 表示 CSR 无效或自签名校验失败。
	ErrInvalidCSR = errors.New("agent: invalid certificate signing request")
)

// EnqueueReporter 上报队列出口（buffer.Queue 满足该接口，入队自动分配 seq > 0）。
type EnqueueReporter interface {
	Enqueue(body *nodev1.NodeMessage) (uint64, error)
}

// MetricSink 指标接收端口（T3-11 聚合器实现，默认可为空）。
type MetricSink interface {
	Consume(hostIP string, points []*nodev1.MetricPoint)
}

// BackfillMetricSink 可选端口：支持将断网重连后的历史指标样本按原始时间戳补采聚合（T3-14）。
type BackfillMetricSink interface {
	Backfill(hostIP string, points []*nodev1.MetricPoint) (int, int, error)
}

// TokenValidator 校验并消费 Agent 安装令牌（严禁记录明文令牌）。
type TokenValidator interface {
	ValidateAndConsume(token string, now time.Time) error
}

// Enroller 将 Agent 换证请求经节点 mTLS 长连接转发控制台（控制台校验安装令牌并用 CA 签发证书）。
type Enroller interface {
	Enroll(ctx context.Context, req *nodev1.AgentEnrollRequest) (*nodev1.AgentEnrollResponse, error)
}

const agentCertCNPrefix = "agent:"

// CertIssueRequest Agent 用安装令牌提交 CSR 申请签发客户端证书（私钥不离开 Agent 主机）。
type CertIssueRequest struct {
	HostIP string
	Token  string
	CSRPEM []byte
}

// CertIssueResponse 签发结果。
type CertIssueResponse struct {
	CertificatePEM   []byte
	CACertificatePEM []byte
	ExpiresAt        time.Time
	SerialNumber     string
}

// AgentCA 负责校验安装令牌与 CSR，使用节点 CA 签发 Agent 客户端证书。
type AgentCA struct {
	cert      *x509.Certificate
	caPEM     []byte
	key       *ecdsa.PrivateKey
	validator TokenValidator
	certTTL   time.Duration
	now       func() time.Time
}

// NewAgentCA 构造 AgentCA。
func NewAgentCA(cert *x509.Certificate, key *ecdsa.PrivateKey, caPEM []byte, validator TokenValidator) *AgentCA {
	return &AgentCA{
		cert:      cert,
		caPEM:     append([]byte(nil), caPEM...),
		key:       key,
		validator: validator,
		certTTL:   DefaultAgentCertTTL,
		now:       time.Now,
	}
}

// IssueCertificate 校验安装令牌与 CSR 签名，签发 CN=host_ip 的客户端证书。
func (a *AgentCA) IssueCertificate(req CertIssueRequest) (CertIssueResponse, error) {
	if a == nil || a.cert == nil || a.key == nil {
		return CertIssueResponse{}, errors.New("agent ca not configured")
	}
	if a.validator == nil {
		return CertIssueResponse{}, ErrInvalidToken
	}
	now := a.now()
	if strings.TrimSpace(req.Token) == "" {
		return CertIssueResponse{}, ErrInvalidToken
	}
	if err := a.validator.ValidateAndConsume(req.Token, now); err != nil {
		return CertIssueResponse{}, fmt.Errorf("%w: %v", ErrInvalidToken, err)
	}
	block, _ := pem.Decode(req.CSRPEM)
	if block == nil || block.Type != "CERTIFICATE REQUEST" {
		return CertIssueResponse{}, ErrInvalidCSR
	}
	csr, err := x509.ParseCertificateRequest(block.Bytes)
	if err != nil {
		return CertIssueResponse{}, fmt.Errorf("%w: %v", ErrInvalidCSR, err)
	}
	if err := csr.CheckSignature(); err != nil {
		return CertIssueResponse{}, fmt.Errorf("%w: signature check failed", ErrInvalidCSR)
	}
	cn := strings.TrimSpace(req.HostIP)
	if cn == "" {
		cn = strings.TrimSpace(csr.Subject.CommonName)
	}
	if cn == "" {
		return CertIssueResponse{}, fmt.Errorf("%w: missing host_ip or CN", ErrInvalidCSR)
	}
	if !strings.HasPrefix(cn, agentCertCNPrefix) {
		cn = agentCertCNPrefix + cn
	}

	serialLimit := new(big.Int).Lsh(big.NewInt(1), 128)
	serial, err := rand.Int(rand.Reader, serialLimit)
	if err != nil {
		return CertIssueResponse{}, fmt.Errorf("generate serial: %w", err)
	}
	expires := now.Add(a.certTTL)
	tmpl := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: cn},
		NotBefore:    now.Add(-5 * time.Minute),
		NotAfter:     expires,
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, a.cert, csr.PublicKey, a.key)
	if err != nil {
		return CertIssueResponse{}, fmt.Errorf("sign agent certificate: %w", err)
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	return CertIssueResponse{
		CertificatePEM:   certPEM,
		CACertificatePEM: append([]byte(nil), a.caPEM...),
		ExpiresAt:        expires,
		SerialNumber:     serial.Text(16),
	}, nil
}

// BuildAgentServerTLSConfig 构造 AgentService 服务端 mTLS 配置（TLS 1.2+）：
// 客户端提供证书时校验证书链与有效期（伪造/过期证书握手即被拒绝）；
// Enroll 允许不带客户端证书（安装令牌换取证书），Report 在处理器内强制要求已校验的客户端证书。
func BuildAgentServerTLSConfig(certFile, keyFile, caFile string) (*tls.Config, error) {
	cert, err := tls.LoadX509KeyPair(certFile, keyFile)
	if err != nil {
		return nil, fmt.Errorf("load server key pair: %w", err)
	}
	caPEM, err := os.ReadFile(caFile)
	if err != nil {
		return nil, fmt.Errorf("read ca cert: %w", err)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(caPEM) {
		return nil, errors.New("append ca cert failed")
	}
	return &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{cert},
		ClientCAs:    pool,
		ClientAuth:   tls.VerifyClientCertIfGiven,
	}, nil
}

// AgentServerOptions AgentService 服务端配置。
type AgentServerOptions struct {
	Reporter              EnqueueReporter
	MetricSink            MetricSink
	MetricSinkOwnsEnqueue bool // 为 true 时指标仅交 MetricSink（如 T3-11 聚合器）负责入队，不再直发原始样本。
	Enroller              Enroller
	Now                   func() time.Time
	Logf                  func(format string, args ...any)
}

// AgentServer 实现 proto AgentService 服务端（T3-03）：Enroll 令牌换证 + Report mTLS 上报。
type AgentServer struct {
	nodev1.UnimplementedAgentServiceServer
	reporter              EnqueueReporter
	metricSink            MetricSink
	metricSinkOwnsEnqueue bool
	enroller              Enroller
	now                   func() time.Time
	logf                  func(format string, args ...any)

	mu        sync.Mutex
	controls  map[string]*pendingControl // host_ip -> 当前待执行的远程控制指令
	instances map[string]agentInstance   // host_ip -> 最近一次上报的 Agent 实例
}

// pendingControl 一条已绑定到具体 Agent 实例的远程控制指令。
type pendingControl struct {
	ID          string
	Action      string
	InstanceID  string
	IssuedAt    int64
	ExpiresAt   int64
	DeliveredAt int64
}

// agentInstance 某个 host_ip 最近一次上报的 Agent 安装实例（重新安装/卸载重装生成新标识）。
type agentInstance struct {
	ID       string
	LastSeen time.Time
	HasSeen  bool
}

// NewAgentServer 创建 AgentService gRPC 服务端实现。
func NewAgentServer(opts AgentServerOptions) *AgentServer {
	n := opts.Now
	if n == nil {
		n = time.Now
	}
	l := opts.Logf
	if l == nil {
		l = func(string, ...any) {}
	}
	return &AgentServer{
		reporter:              opts.Reporter,
		metricSink:            opts.MetricSink,
		metricSinkOwnsEnqueue: opts.MetricSinkOwnsEnqueue,
		enroller:              opts.Enroller,
		now:                   n,
		logf:                  l,
		controls:              make(map[string]*pendingControl),
		instances:             make(map[string]agentInstance),
	}
}

// Enroll 校验请求字段后经节点 mTLS 长连接转发控制台校验安装令牌并签发客户端证书。
func (s *AgentServer) Enroll(ctx context.Context, req *nodev1.AgentEnrollRequest) (*nodev1.AgentEnrollResponse, error) {
	if req == nil {
		return nil, status.Error(codes.InvalidArgument, "request is required")
	}
	resp := &nodev1.AgentEnrollResponse{RequestId: req.GetRequestId()}
	token := strings.TrimSpace(req.GetToken())
	csr := strings.TrimSpace(req.GetCsrPem())
	hostIP := strings.TrimSpace(req.GetHostIp())
	if token == "" || csr == "" || len(csr) > 16*1024 || !validAgentHost(hostIP) {
		resp.Ok = false
		resp.Error = "安装令牌或 CSR 无效"
		return resp, nil
	}
	if s.enroller == nil {
		return nil, status.Error(codes.Unavailable, "agent enrollment is unavailable")
	}
	enrollCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	result, err := s.enroller.Enroll(enrollCtx, &nodev1.AgentEnrollRequest{
		RequestId: req.GetRequestId(),
		Token:     token,
		CsrPem:    csr,
		HostIp:    hostIP,
		Hostname:  req.GetHostname(),
	})
	if err != nil {
		return nil, status.Errorf(codes.Unavailable, "enroll via console: %v", err)
	}
	if result == nil {
		return nil, status.Error(codes.Unavailable, "empty enrollment response")
	}
	if result.GetRequestId() == "" {
		result.RequestId = req.GetRequestId()
	}
	return result, nil
}

func validAgentHost(host string) bool {
	if host == "" || len(host) > 128 {
		return false
	}
	for _, r := range host {
		switch {
		case r >= 'a' && r <= 'z', r >= 'A' && r <= 'Z', r >= '0' && r <= '9':
		case r == '.', r == ':', r == '_', r == '-':
		default:
			return false
		}
	}
	return true
}

// verifiedAgentHost 从 mTLS 上下文取出已校验客户端证书的 host（CN = agent:<host_ip>）。
func verifiedAgentHost(ctx context.Context) (string, error) {
	p, ok := peer.FromContext(ctx)
	if !ok {
		return "", status.Error(codes.Unauthenticated, "client certificate required")
	}
	info, ok := p.AuthInfo.(credentials.TLSInfo)
	if !ok || len(info.State.VerifiedChains) == 0 || len(info.State.VerifiedChains[0]) == 0 {
		return "", status.Error(codes.Unauthenticated, "client certificate required")
	}
	leaf := info.State.VerifiedChains[0][0]
	cn := leaf.Subject.CommonName
	if !strings.HasPrefix(cn, agentCertCNPrefix) {
		return "", status.Error(codes.PermissionDenied, "certificate is not an agent certificate")
	}
	host := strings.TrimPrefix(cn, agentCertCNPrefix)
	if !validAgentHost(host) {
		return "", status.Error(codes.PermissionDenied, "invalid agent certificate subject")
	}
	return host, nil
}

// 控制指令入队被拒的产品级原因（不含内部路径或敏感值）。
const (
	controlRejectInvalid    = "控制指令参数无效"
	controlRejectNoInstance = "目标主机没有在线的 Agent 实例"
	controlRejectInactive   = "目标主机的 Agent 未在线"
	controlRejectExpired    = "控制指令已过期"
)

// QueueControl 为指定 host_ip 入队远程控制指令（stop | uninstall）。
// 指令绑定到该主机当前活跃的 Agent 实例（来自最近一次上报的 instance_id），
// 并带有有效期；同一主机的较新指令覆盖并失效先前未执行指令。
// 主机当前没有活跃实例（离线、已停止或尚未上报）时拒绝入队并返回 false。
func (s *AgentServer) QueueControl(hostIP, action, controlID string, issuedAt, expiresAt int64) bool {
	accepted, _ := s.QueueControlWithReason(hostIP, action, controlID, issuedAt, expiresAt)
	return accepted
}

// QueueControlWithReason 与 QueueControl 相同，并在拒绝时返回产品级原因供节点显式回传回执。
func (s *AgentServer) QueueControlWithReason(hostIP, action, controlID string, issuedAt, expiresAt int64) (bool, string) {
	key := strings.TrimSpace(hostIP)
	if key == "" || strings.TrimSpace(controlID) == "" ||
		(action != ControlActionStop && action != ControlActionUninstall) {
		return false, controlRejectInvalid
	}
	now := s.now()
	nowUnix := now.Unix()
	if issuedAt <= 0 {
		issuedAt = nowUnix
	}
	if expiresAt <= 0 {
		expiresAt = now.Add(DefaultAgentControlTTL).Unix()
	}
	if expiresAt <= nowUnix || expiresAt <= issuedAt {
		return false, controlRejectExpired
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.pruneControlsLocked(nowUnix)
	inst, ok := s.instances[key]
	if !ok || !inst.HasSeen {
		return false, controlRejectNoInstance
	}
	if now.Sub(inst.LastSeen) > agentInstanceActiveWindow {
		return false, controlRejectInactive
	}
	s.controls[key] = &pendingControl{
		ID:         controlID,
		Action:     action,
		InstanceID: inst.ID,
		IssuedAt:   issuedAt,
		ExpiresAt:  expiresAt,
	}
	return true, ""
}

// ControlRejectionMessage 节点无法入队控制指令时返回显式失败回执（ok=false，产品级原因，无敏感值），
// 避免控制台在超时后只能显示“已过期，未确认”。
func ControlRejectionMessage(control *nodev1.AgentControlRequest, reason string, now time.Time) *nodev1.NodeMessage {
	if control == nil {
		return nil
	}
	return &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_AgentControlResult{AgentControlResult: &nodev1.AgentControlResult{
			ControlId:  control.GetControlId(),
			Action:     control.GetAction(),
			Ok:         false,
			Error:      reason,
			ExecutedAt: now.Unix(),
			HostIp:     strings.TrimSpace(control.GetHostIp()),
		}},
	}
}

// PendingControl 返回指定主机的待执行控制指令摘要（供日志/测试观察，不含执行结果）。
func (s *AgentServer) PendingControl(hostIP string) (action, controlID, instanceID string, ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.controls[strings.TrimSpace(hostIP)]
	if c == nil {
		return "", "", "", false
	}
	return c.Action, c.ID, c.InstanceID, true
}

func (s *AgentServer) pruneControlsLocked(nowUnix int64) {
	for host, ctrl := range s.controls {
		if ctrl.ExpiresAt > 0 && nowUnix > ctrl.ExpiresAt {
			delete(s.controls, host)
		}
	}
}

// observeInstanceLocked 记录最近上报的 Agent 实例；实例变化时丢弃绑定到旧实例的待执行指令，
// 避免旧指令误作用于重新安装的实例。
func (s *AgentServer) observeInstanceLocked(host, instanceID string, now time.Time) {
	inst, ok := s.instances[host]
	if ok && inst.HasSeen && inst.ID != instanceID {
		if ctrl := s.controls[host]; ctrl != nil && ctrl.InstanceID != instanceID {
			delete(s.controls, host)
		}
	}
	s.instances[host] = agentInstance{ID: instanceID, LastSeen: now, HasSeen: true}
}

// controlForLocked 返回可下发给指定实例的未过期指令（保持待执行状态，直到 Agent 回执结果或过期）。
func (s *AgentServer) controlForLocked(host, instanceID string, nowUnix int64) *pendingControl {
	ctrl := s.controls[host]
	if ctrl == nil {
		return nil
	}
	if ctrl.ExpiresAt > 0 && nowUnix > ctrl.ExpiresAt {
		delete(s.controls, host)
		return nil
	}
	if ctrl.InstanceID != instanceID {
		return nil
	}
	ctrl.DeliveredAt = nowUnix
	cp := *ctrl
	return &cp
}

func (s *AgentServer) completeControlLocked(host, controlID string) {
	ctrl := s.controls[host]
	if ctrl == nil {
		return
	}
	if controlID == "" || ctrl.ID == controlID {
		delete(s.controls, host)
	}
}

// Report 接收 Agent 客户端流，解析能力、主机配置、连接与指标并经本地队列可靠转发控制台。
// 强制要求已校验的 mTLS 客户端证书（CN = agent:<host_ip>），无证书/伪造/过期证书均被拒绝。
func (s *AgentServer) Report(stream nodev1.AgentService_ReportServer) error {
	certHost, err := verifiedAgentHost(stream.Context())
	if err != nil {
		return err
	}
	var lastHostIP string
	var lastInstanceID string
	var lastCaps *nodev1.AgentCapabilities
	var received int
	// 断网重连时 Agent 会把同一分钟的 6 个 10 秒样本拆成多条 AgentReport 放在同一流中补发；
	// 先按流累积历史样本，流结束前统一聚合一次，避免同一分钟桶被多次 Backfill 互相覆盖（T3-14）。
	var pendingBackfill []*nodev1.MetricPoint
	flushBackfill := func() {
		if len(pendingBackfill) == 0 {
			return
		}
		points := pendingBackfill
		pendingBackfill = nil
		if backfill, ok := s.metricSink.(BackfillMetricSink); ok && lastHostIP != "" {
			if _, _, err := backfill.Backfill(lastHostIP, points); err != nil {
				s.logf("agent server: backfill metrics for %s failed: %v", lastHostIP, err)
			}
		} else if s.metricSink != nil && lastHostIP != "" {
			s.metricSink.Consume(lastHostIP, points)
		}
	}

	for {
		report, err := stream.Recv()
		if errors.Is(err, io.EOF) {
			flushBackfill()
			ack := &nodev1.AgentAck{Ok: true}
			if lastHostIP != "" {
				s.mu.Lock()
				ctrl := s.controlForLocked(lastHostIP, lastInstanceID, s.now().Unix())
				s.mu.Unlock()
				if ctrl != nil {
					ack.ControlAction = ctrl.Action
					ack.ControlId = ctrl.ID
					ack.InstanceId = ctrl.InstanceID
					ack.IssuedAt = ctrl.IssuedAt
					ack.ExpiresAt = ctrl.ExpiresAt
					ack.Message = "control command issued by collect node"
				}
			}
			return stream.SendAndClose(ack)
		}
		if err != nil {
			return err
		}
		if report == nil {
			continue
		}
		received++
		hostIP := strings.TrimSpace(report.GetHostIp())
		if hostIP == "" {
			hostIP = certHost
		}
		if !strings.EqualFold(hostIP, certHost) {
			return status.Errorf(codes.PermissionDenied, "host_ip %q does not match certificate host %q", hostIP, certHost)
		}
		lastHostIP = hostIP
		lastInstanceID = strings.TrimSpace(report.GetInstanceId())
		s.mu.Lock()
		s.observeInstanceLocked(lastHostIP, lastInstanceID, s.now())
		if cr := report.GetControlResult(); cr != nil {
			s.completeControlLocked(lastHostIP, cr.GetControlId())
		}
		s.mu.Unlock()
		if report.GetCapabilities() != nil {
			lastCaps = report.GetCapabilities()
		}
		collectedAt := report.GetCollectedAt()
		if collectedAt <= 0 {
			collectedAt = s.now().Unix()
		}

		// 0) 控制指令执行结果 -> 控制台（按实例与指令标识幂等记录）
		if cr := report.GetControlResult(); cr != nil && s.reporter != nil {
			forward := &nodev1.AgentControlResult{
				ControlId:  cr.GetControlId(),
				InstanceId: cr.GetInstanceId(),
				Action:     cr.GetAction(),
				Ok:         cr.GetOk(),
				Error:      cr.GetError(),
				ExecutedAt: cr.GetExecutedAt(),
				HostIp:     firstNonEmptyString(cr.GetHostIp(), lastHostIP),
			}
			msg := &nodev1.NodeMessage{
				Body: &nodev1.NodeMessage_AgentControlResult{AgentControlResult: forward},
			}
			if _, err := s.reporter.Enqueue(msg); err != nil {
				return status.Errorf(codes.Internal, "enqueue control result: %v", err)
			}
			// 回执入队仅记录标识、动作、结果与主机，不输出任何敏感值。
			log.Printf("agent server: queued control result id=%s action=%s ok=%t host=%s",
				forward.GetControlId(), forward.GetAction(), forward.GetOk(), forward.GetHostIp())
		}

		// 1) 主机配置快照与能力上报 -> HostBatch (source=agent)
		if len(report.GetHostPayloadJson()) > 0 || report.GetCapabilities() != nil {
			payload, err := enrichHostPayload(report.GetHostPayloadJson(), lastCaps)
			if err != nil {
				return status.Errorf(codes.Internal, "enrich host payload: %v", err)
			}
			msg := &nodev1.NodeMessage{
				Body: &nodev1.NodeMessage_HostBatch{
					HostBatch: &nodev1.HostBatch{
						Hosts: []*nodev1.HostRecord{{
							Ip:          lastHostIP,
							Source:      "agent",
							PayloadJson: payload,
							CollectedAt: collectedAt,
						}},
					},
				},
			}
			if s.reporter != nil {
				if _, err := s.reporter.Enqueue(msg); err != nil {
					return status.Errorf(codes.Internal, "enqueue host batch: %v", err)
				}
			}
		}

		// 2) 连接 -> ConnectionBatch
		if conns := report.GetConnections(); len(conns) > 0 && s.reporter != nil {
			msg := &nodev1.NodeMessage{
				Body: &nodev1.NodeMessage_ConnectionBatch{
					ConnectionBatch: &nodev1.ConnectionBatch{Items: conns},
				},
			}
			if _, err := s.reporter.Enqueue(msg); err != nil {
				return status.Errorf(codes.Internal, "enqueue connection batch: %v", err)
			}
		}

		// 3) 指标 -> MetricSink（T3-11 聚合器）；当 MetricSinkOwnsEnqueue=true 时不再重复直发原始样本。
		// 断网重连后的历史补采报告（T3-14）走 Backfill，绕过已封口水位按原始时间戳聚合补报。
		if metrics := report.GetMetrics(); len(metrics) > 0 {
			if s.metricSink != nil {
				if s.metricSinkOwnsEnqueue && isBackfillMetrics(report, metrics, s.now()) {
					if _, ok := s.metricSink.(BackfillMetricSink); ok {
						pendingBackfill = append(pendingBackfill, metrics...)
						if len(pendingBackfill) >= maxPendingBackfillPoints {
							flushBackfill()
						}
					} else {
						s.metricSink.Consume(lastHostIP, metrics)
					}
				} else {
					// 正常实时样本到达前先落盘已累积的历史样本，避免同一开放分钟桶乱序覆盖。
					flushBackfill()
					s.metricSink.Consume(lastHostIP, metrics)
				}
			}
			if (s.metricSink == nil || !s.metricSinkOwnsEnqueue) && s.reporter != nil {
				msg := &nodev1.NodeMessage{
					Body: &nodev1.NodeMessage_MetricBatch{
						MetricBatch: &nodev1.MetricBatch{Points: metrics},
					},
				}
				if _, err := s.reporter.Enqueue(msg); err != nil {
					return status.Errorf(codes.Internal, "enqueue metric batch: %v", err)
				}
			}
		}
	}
}

// isBackfillMetrics 判断上报的指标是否属于断网重连后的历史补采样本。
// 以指标点最早时间戳（缺省取 collected_at）早于当前时间超过 agentBackfillThreshold 判定。
func isBackfillMetrics(report *nodev1.AgentReport, metrics []*nodev1.MetricPoint, now time.Time) bool {
	var oldest int64
	for _, p := range metrics {
		if p == nil || p.GetTs() <= 0 {
			continue
		}
		if oldest == 0 || p.GetTs() < oldest {
			oldest = p.GetTs()
		}
	}
	if oldest == 0 && report != nil {
		oldest = report.GetCollectedAt()
	}
	if oldest <= 0 {
		return false
	}
	return now.Unix()-oldest > int64(agentBackfillThreshold/time.Second)
}

// enrichHostPayload 把 AgentCapabilities 与回退标记（依赖不完整）合入 HostRecord payload JSON。
func enrichHostPayload(raw []byte, caps *nodev1.AgentCapabilities) ([]byte, error) {
	doc := make(map[string]any)
	if len(raw) > 0 {
		if err := json.Unmarshal(raw, &doc); err != nil {
			// 非法原始 JSON 时不丢弃能力信息，保留原文在 raw_payload
			doc = map[string]any{"raw_payload": string(raw)}
		}
	}
	if caps != nil {
		fallback := caps.GetFallback() || caps.GetMode() == ModePoll
		doc["agent_capabilities"] = map[string]any{
			"os":                  caps.GetOs(),
			"arch":                caps.GetArch(),
			"kernel_release":      caps.GetKernelRelease(),
			"kernel_version":      caps.GetKernelVersion(),
			"mode":                caps.GetMode(),
			"fallback":            fallback,
			"fallback_reason":     caps.GetFallbackReason(),
			"ebpf_active":         caps.GetEbpfActive(),
			"sock_diag_available": caps.GetSockDiagAvailable(),
			"proc_net_available":  caps.GetProcNetAvailable(),
			"cpu_limit_percent":   caps.GetCpuLimitPercent(),
			"memory_limit_mb":     caps.GetMemoryLimitMb(),
		}
		if fallback {
			flags := appendUniqueFlag(doc["flags"], FlagIncompleteDependency)
			doc["flags"] = flags
		}
	}
	return json.Marshal(doc)
}

func firstNonEmptyString(values ...string) string {
	for _, value := range values {
		if strings.TrimSpace(value) != "" {
			return value
		}
	}
	return ""
}

func appendUniqueFlag(existing any, flag string) []string {
	var out []string
	seen := make(map[string]bool)
	switch v := existing.(type) {
	case []string:
		for _, f := range v {
			if !seen[f] {
				seen[f] = true
				out = append(out, f)
			}
		}
	case []any:
		for _, item := range v {
			if f, ok := item.(string); ok && !seen[f] {
				seen[f] = true
				out = append(out, f)
			}
		}
	}
	if !seen[flag] {
		out = append(out, flag)
	}
	return out
}

// StartAgentGRPCServer 启动带 mTLS 的 AgentService gRPC 服务端并返回服务与监听句柄。
func StartAgentGRPCServer(listenAddr string, tlsCfg *tls.Config, opts AgentServerOptions) (*grpc.Server, *AgentServer, net.Listener, error) {
	if strings.TrimSpace(listenAddr) == "" {
		listenAddr = DefaultAgentListen
	}
	lis, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return nil, nil, nil, fmt.Errorf("listen %s: %w", listenAddr, err)
	}
	var serverOpts []grpc.ServerOption
	if tlsCfg != nil {
		serverOpts = append(serverOpts, grpc.Creds(credentials.NewTLS(tlsCfg)))
	}
	gs := grpc.NewServer(serverOpts...)
	svc := NewAgentServer(opts)
	nodev1.RegisterAgentServiceServer(gs, svc)
	return gs, svc, lis, nil
}
