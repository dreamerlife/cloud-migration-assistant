// Package session 维护与控制台的 gRPC 双向流（架构 3.3、ADR-09）：mTLS、HTTP CONNECT 代理、
// 协议协商、30 秒心跳、断线指数退避重连、证书续签。
package session

import (
	"context"
	"crypto/ecdsa"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"log"
	"net"
	"net/url"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/keepalive"

	"cma/node/internal/config"
	nodev1 "cma/node/internal/pb/nodev1"
)

const (
	// ProtocolV1 当前节点协议版本（proto/cma/node/v1）。
	ProtocolV1 = "cma.node.v1"
	// DefaultVersion 节点程序版本，可在 Options.Version 覆盖。
	DefaultVersion = "1.0.0"

	defaultHeartbeat        = 30 * time.Second
	defaultInitialBackoff   = time.Second
	defaultMaxBackoff       = 30 * time.Second
	defaultDialTimeout      = 10 * time.Second
	defaultHandshakeTimeout = 10 * time.Second

	// keepalive 参数（ADR-09 第 5 节）：用于发现半开连接。
	// 控制台侧 permit-keep-alive-time 必须小于这里的 Time，否则会被判定 too_many_pings。
	defaultKeepaliveTime    = 30 * time.Second
	defaultKeepaliveTimeout = 10 * time.Second

	// renewCheckInterval 长连接存续期间复查证书到期时间的周期。
	defaultRenewCheckInterval = time.Hour
)

// errCertRenewed 证书续签写盘成功后的主动重连信号：立即用新证书重新握手，
// 不退避、不回调 OnDisconnect（这是预期内的重连，不是故障）。
var errCertRenewed = errors.New("certificate renewed")

// Options 会话参数；零值使用默认值，主要供测试与后续任务覆写。
type Options struct {
	NodeID           string
	Version          string
	Protocols        []string
	InitialBackoff   time.Duration
	MaxBackoff       time.Duration
	DialTimeout      time.Duration
	HandshakeTimeout time.Duration
	// SeqSource 分配上报序号；为 nil 时使用进程内实现。T1-10 接入本地队列后由持久实现替换。
	SeqSource SeqSource
	// SupportsSampling 在 Hello 中声明支持逐主机授权采样（A-03），由控制台决定是否协商成功。
	SupportsSampling bool
	// AgentAdvertiseAddr 供 Agent 接入的可达地址 host:port；配置后随 Hello 上报，未配置不上报。
	AgentAdvertiseAddr string
	// DisableCertRenewal 关闭证书续签；仅用于测试。生产节点必须保持开启。
	DisableCertRenewal bool
	// OnReady 收到 Welcome 并完成协议协商后回调。
	OnReady func(protocol string)
	// OnDisconnect 已建立的连接断开或出错时回调（停止会话导致的中断不回调）。
	OnDisconnect func(err error)
	// OnMessage 收到非握手消息（Ack 等）时回调。
	OnMessage func(*nodev1.ConsoleMessage)
	// OnAck 收到控制台对上报序号的确认时回调；同一条流内序号单调不减。
	// 本地队列据此删除已确认的消息（T1-10）。
	OnAck func(seq uint64)
	// OnCertRenewed 证书续签写盘成功后回调，参数为新证书到期时间。
	OnCertRenewed func(expiresAt time.Time)
	// Logf 记录重连日志；为 nil 时使用 log.Printf。
	Logf func(format string, args ...any)
}

type Session struct {
	cfg  *config.Config
	mode string
	opts Options
	seq  SeqSource

	stop      chan struct{}
	done      chan struct{}
	closeOnce sync.Once

	mu     sync.Mutex
	cancel context.CancelFunc

	// sendMu 串行化 stream.Send（gRPC 允许一个 goroutine 发送、另一个接收，但不允许并发发送）
	// 与当前流指针；连接未建立时 stream 为 nil。
	sendMu sync.Mutex
	stream nodev1.NodeService_ConnectClient

	readyCount atomic.Uint64
	lastAcked  atomic.Uint64
}

// New 使用默认参数创建会话。
func New(cfg *config.Config, mode string) *Session {
	return NewWithOptions(cfg, mode, Options{})
}

// NewWithOptions 使用指定参数创建会话，未设置的项取默认值。
func NewWithOptions(cfg *config.Config, mode string, opts Options) *Session {
	if opts.NodeID == "" {
		opts.NodeID = cfg.NodeID
	}
	if opts.Version == "" {
		opts.Version = DefaultVersion
	}
	if len(opts.Protocols) == 0 {
		opts.Protocols = []string{ProtocolV1}
	}
	if strings.TrimSpace(opts.AgentAdvertiseAddr) == "" {
		opts.AgentAdvertiseAddr = strings.TrimSpace(cfg.AgentAdvertiseAddr)
	}
	if opts.InitialBackoff <= 0 {
		opts.InitialBackoff = defaultInitialBackoff
	}
	if opts.MaxBackoff <= 0 {
		opts.MaxBackoff = defaultMaxBackoff
	}
	if opts.MaxBackoff < opts.InitialBackoff {
		opts.MaxBackoff = opts.InitialBackoff
	}
	if opts.DialTimeout <= 0 {
		opts.DialTimeout = defaultDialTimeout
	}
	if opts.HandshakeTimeout <= 0 {
		opts.HandshakeTimeout = defaultHandshakeTimeout
	}
	if opts.SeqSource == nil {
		opts.SeqSource = NewMemorySeq()
	}
	if opts.Logf == nil {
		opts.Logf = log.Printf
	}
	return &Session{
		cfg:  cfg,
		mode: mode,
		opts: opts,
		seq:  opts.SeqSource,
		stop: make(chan struct{}),
		done: make(chan struct{}),
	}
}

// Run 持续维持与控制台的长连接：断线或握手失败后按指数退避重连，直到 Close。
func (s *Session) Run() {
	defer close(s.done)
	backoff := s.opts.InitialBackoff
	for {
		if s.stopped() {
			return
		}
		ready, err := s.runOnce()
		if errors.Is(err, errCertRenewed) {
			// 续签成功：立即用新证书重新握手，不退避、不算断线。
			backoff = s.opts.InitialBackoff
			continue
		}
		if err != nil && !s.stopped() && !errors.Is(err, context.Canceled) {
			if ready && s.opts.OnDisconnect != nil {
				s.opts.OnDisconnect(err)
			}
			s.opts.Logf("session: %v, retry in %s", err, backoff)
		}
		if s.stopped() {
			return
		}
		if ready {
			backoff = s.opts.InitialBackoff
		}
		timer := time.NewTimer(backoff)
		select {
		case <-s.stop:
			timer.Stop()
			return
		case <-timer.C:
		}
		if !ready {
			backoff = nextBackoff(backoff, s.opts.MaxBackoff)
		}
	}
}

// nextBackoff 指数退避：加倍但不超过上限。
func nextBackoff(current, max time.Duration) time.Duration {
	next := current * 2
	if next > max || next <= 0 {
		return max
	}
	return next
}

// Close 停止会话并中止当前连接。
func (s *Session) Close() {
	s.closeOnce.Do(func() {
		close(s.stop)
		s.mu.Lock()
		cancel := s.cancel
		s.mu.Unlock()
		if cancel != nil {
			cancel()
		}
	})
}

// Wait 等待 Run 退出；需在 Run 启动后调用。
func (s *Session) Wait() { <-s.done }

// ReadyCount 返回成功完成握手（收到 Welcome）的次数。
func (s *Session) ReadyCount() uint64 { return s.readyCount.Load() }

// LastAckedSeq 返回控制台最近一次确认的上报序号。
func (s *Session) LastAckedSeq() uint64 { return s.lastAcked.Load() }

func (s *Session) stopped() bool {
	select {
	case <-s.stop:
		return true
	default:
		return false
	}
}

// runOnce 建立一次连接并处理会话，返回本次是否曾完成握手以及结束原因。
func (s *Session) runOnce() (bool, error) {
	if s.opts.NodeID == "" {
		return false, errors.New("node_id is required")
	}
	if s.cfg.ConsoleAddr == "" {
		return false, errors.New("console address is required")
	}
	tlsCfg, err := s.tlsConfig()
	if err != nil {
		return false, err
	}
	dial, err := s.dialer()
	if err != nil {
		return false, err
	}

	ctx, cancel := context.WithCancel(context.Background())
	s.mu.Lock()
	if s.stopped() {
		s.mu.Unlock()
		cancel()
		return false, context.Canceled
	}
	s.cancel = cancel
	s.mu.Unlock()
	defer func() {
		cancel()
		s.mu.Lock()
		s.cancel = nil
		s.mu.Unlock()
	}()
	go func() {
		select {
		case <-s.stop:
			cancel()
		case <-ctx.Done():
		}
	}()

	conn, err := grpc.NewClient("passthrough:///"+s.cfg.ConsoleAddr,
		grpc.WithTransportCredentials(credentials.NewTLS(tlsCfg)),
		grpc.WithContextDialer(dial),
		grpc.WithNoProxy(),
		grpc.WithKeepaliveParams(keepalive.ClientParameters{
			Time:                defaultKeepaliveTime,
			Timeout:             defaultKeepaliveTimeout,
			PermitWithoutStream: true,
		}),
	)
	if err != nil {
		return false, fmt.Errorf("create client: %w", err)
	}
	defer func() { _ = conn.Close() }()

	stream, err := nodev1.NewNodeServiceClient(conn).Connect(ctx)
	if err != nil {
		return false, fmt.Errorf("open stream: %w", err)
	}
	s.setStream(stream)
	defer s.setStream(nil)
	hello := &nodev1.NodeMessage{Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{
		NodeId:           s.opts.NodeID,
		Mode:             nodeMode(s.mode),
		Version:          s.opts.Version,
		Protocols:        s.opts.Protocols,
		SupportsSampling: s.opts.SupportsSampling,
	}}}
	if addr := strings.TrimSpace(s.opts.AgentAdvertiseAddr); addr != "" {
		hello.GetHello().AgentAdvertiseAddr = &addr
	}
	if err := stream.Send(hello); err != nil {
		return false, fmt.Errorf("send hello: %w", err)
	}

	type recvResult struct {
		msg *nodev1.ConsoleMessage
		err error
	}
	firstCh := make(chan recvResult, 1)
	go func() {
		msg, err := stream.Recv()
		firstCh <- recvResult{msg: msg, err: err}
	}()

	timer := time.NewTimer(s.opts.HandshakeTimeout)
	var welcome *nodev1.Welcome
	select {
	case r := <-firstCh:
		timer.Stop()
		if r.err != nil {
			return false, fmt.Errorf("receive welcome: %w", r.err)
		}
		welcome = r.msg.GetWelcome()
		if welcome == nil {
			return false, fmt.Errorf("expected welcome, got %T", r.msg.GetBody())
		}
	case <-timer.C:
		return false, errors.New("welcome timeout")
	case <-ctx.Done():
		timer.Stop()
		return false, ctx.Err()
	}

	if welcome.GetProtocol() == "" {
		return false, errors.New("server returned empty protocol")
	}
	if !contains(s.opts.Protocols, welcome.GetProtocol()) {
		return false, fmt.Errorf("server selected unsupported protocol %q", welcome.GetProtocol())
	}
	interval := time.Duration(welcome.GetHeartbeatSeconds()) * time.Second
	if interval <= 0 {
		interval = defaultHeartbeat
	}

	s.readyCount.Add(1)
	if s.opts.OnReady != nil {
		s.opts.OnReady(welcome.GetProtocol())
	}

	recvCh := make(chan recvResult, 16)
	go func() {
		for {
			msg, err := stream.Recv()
			select {
			case recvCh <- recvResult{msg: msg, err: err}:
			case <-ctx.Done():
				return
			}
			if err != nil {
				return
			}
		}
	}()

	ticker := time.NewTicker(interval)
	defer ticker.Stop()

	// 心跳不带序号（seq = 0）：控制台不入账本、不回复 Ack，序号空间留给断连续传的业务上报。
	sendHeartbeat := func() error {
		return s.send(&nodev1.NodeMessage{
			Body: &nodev1.NodeMessage_Heartbeat{Heartbeat: &nodev1.Heartbeat{
				Ts:           time.Now().Unix(),
				RunningTasks: 0,
			}},
		})
	}
	if err := sendHeartbeat(); err != nil {
		return true, fmt.Errorf("send heartbeat: %w", err)
	}

	// 续签：握手成功后立即复查一次，此后每 renewCheckInterval 复查。
	// 同一连接上同时只允许一个在途续签请求；写盘成功后返回 errCertRenewed 触发立即重连。
	var pendingKey *ecdsa.PrivateKey
	requestRenew := func() {
		if s.opts.DisableCertRenewal || pendingKey != nil {
			return
		}
		expiresAt, err := certificateExpiry(s.cfg.CertFile)
		if err != nil {
			s.opts.Logf("session: read certificate expiry: %v", err)
			return
		}
		if !shouldRenew(expiresAt, time.Now()) {
			return
		}
		key, msg, err := newRenewRequest(s.opts.NodeID)
		if err != nil {
			s.opts.Logf("session: build renew request: %v", err)
			return
		}
		if err := s.send(msg); err != nil {
			s.opts.Logf("session: send renew request: %v", err)
			return
		}
		pendingKey = key
	}
	requestRenew()

	renewTicker := time.NewTicker(defaultRenewCheckInterval)
	defer renewTicker.Stop()

	for {
		select {
		case <-ctx.Done():
			_ = stream.CloseSend()
			return true, ctx.Err()
		case <-ticker.C:
			if err := sendHeartbeat(); err != nil {
				return true, fmt.Errorf("send heartbeat: %w", err)
			}
		case <-renewTicker.C:
			requestRenew()
		case r := <-recvCh:
			if r.err != nil {
				return true, fmt.Errorf("stream closed: %w", r.err)
			}
			if renew := r.msg.GetCertRenewResponse(); renew != nil {
				if pendingKey == nil {
					s.opts.Logf("session: unexpected cert renew response, ignored")
					continue
				}
				target := renewTarget{certFile: s.cfg.CertFile, keyFile: s.cfg.KeyFile, caFile: s.cfg.CAFile}
				if err := applyRenewal(target, pendingKey, renew); err != nil {
					// 写盘失败时磁盘上仍是可用的旧证书，保持连接并在下一个周期重试。
					s.opts.Logf("session: apply renewed certificate: %v", err)
					pendingKey = nil
					continue
				}
				expiresAt := time.Unix(renew.GetExpiresAt(), 0)
				if s.opts.OnCertRenewed != nil {
					s.opts.OnCertRenewed(expiresAt)
				}
				s.opts.Logf("session: certificate renewed, expires %s, reconnecting",
					expiresAt.UTC().Format(time.RFC3339))
				return true, errCertRenewed
			}
			if ack := r.msg.GetAck(); ack != nil {
				if ack.GetSeq() > s.lastAcked.Load() {
					s.lastAcked.Store(ack.GetSeq())
				}
				if s.opts.OnAck != nil {
					s.opts.OnAck(ack.GetSeq())
				}
			}
			if s.opts.OnMessage != nil {
				s.opts.OnMessage(r.msg)
			}
		}
	}
}

// setStream 登记或清空当前流；清空后 Send 返回未连接错误。
func (s *Session) setStream(stream nodev1.NodeService_ConnectClient) {
	s.sendMu.Lock()
	s.stream = stream
	s.sendMu.Unlock()
}

// send 串行化发送；连接未建立或已断开时返回错误。
func (s *Session) send(msg *nodev1.NodeMessage) error {
	s.sendMu.Lock()
	defer s.sendMu.Unlock()
	if s.stream == nil {
		return errors.New("session is not connected")
	}
	return s.stream.Send(msg)
}

// Send 发送一条业务上报消息。序号由调用方提供：本地队列在入队时持久化分配（T1-10），
// 保证序号跨连接、跨重启单调递增，控制台据此按 (node_id, seq) 幂等入账。
// 调用方应在收到对应 Ack 后才从本地队列删除该消息。
func (s *Session) Send(seq uint64, body *nodev1.NodeMessage) error {
	if body == nil {
		return errors.New("message is required")
	}
	if seq == 0 {
		return errors.New("upload sequence number must be greater than zero")
	}
	if body.GetHello() != nil {
		return errors.New("hello must not carry a sequence number")
	}
	if body.GetHeartbeat() != nil || body.GetCertRenewRequest() != nil {
		return errors.New("heartbeat and certificate renewal must not carry a sequence number")
	}
	return s.send(&nodev1.NodeMessage{Seq: seq, Body: body.GetBody()})
}

// SendControl 发送不占用上报序号的控制响应（seq = 0，T2-01 的 CredentialResponse）。
// 控制响应不入本地队列、不消耗业务上报序号，控制台也不会回复 Ack。
func (s *Session) SendControl(body *nodev1.NodeMessage) error {
	if body == nil {
		return errors.New("message is required")
	}
	if body.GetHello() != nil || body.GetHeartbeat() != nil || body.GetCertRenewRequest() != nil {
		return errors.New("hello, heartbeat and certificate renewal are managed by session")
	}
	if body.GetCredentialResponse() == nil && body.GetAgentEnrollRequest() == nil {
		return errors.New("unsupported control message")
	}
	return s.send(&nodev1.NodeMessage{Body: body.GetBody()})
}

// NextSeq 分配下一个上报序号，供本地队列在入队时取号（T1-10）。
func (s *Session) NextSeq() uint64 { return s.seq.Next() }

func (s *Session) tlsConfig() (*tls.Config, error) {
	if s.cfg.CertFile == "" || s.cfg.KeyFile == "" || s.cfg.CAFile == "" {
		return nil, errors.New("cert, key and ca files are required")
	}
	cert, err := tls.LoadX509KeyPair(s.cfg.CertFile, s.cfg.KeyFile)
	if err != nil {
		return nil, fmt.Errorf("load client certificate: %w", err)
	}
	caPEM, err := os.ReadFile(s.cfg.CAFile)
	if err != nil {
		return nil, fmt.Errorf("read ca: %w", err)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(caPEM) {
		return nil, errors.New("ca file contains no valid certificate")
	}
	host, _, err := net.SplitHostPort(s.cfg.ConsoleAddr)
	if err != nil {
		host = s.cfg.ConsoleAddr
	}
	return &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{cert},
		RootCAs:      pool,
		ServerName:   strings.Trim(host, "[]"),
	}, nil
}

func (s *Session) dialer() (func(context.Context, string) (net.Conn, error), error) {
	direct := &net.Dialer{Timeout: s.opts.DialTimeout}
	proxy := s.cfg.HTTPSProxy
	if proxy == "" {
		proxy = os.Getenv("HTTPS_PROXY")
	}
	if proxy == "" {
		proxy = os.Getenv("https_proxy")
	}
	if proxy == "" {
		return func(ctx context.Context, target string) (net.Conn, error) {
			return direct.DialContext(ctx, "tcp", target)
		}, nil
	}
	proxyURL, err := url.Parse(proxy)
	if err != nil {
		return nil, fmt.Errorf("invalid proxy url: %w", err)
	}
	if proxyURL.Scheme != "http" {
		return nil, fmt.Errorf("unsupported proxy scheme %q: only http CONNECT proxy is supported", proxyURL.Scheme)
	}
	if proxyURL.Host == "" {
		return nil, errors.New("proxy url has no host")
	}
	return func(ctx context.Context, target string) (net.Conn, error) {
		return dialViaProxy(ctx, direct, proxyURL, target)
	}, nil
}

func nodeMode(mode string) nodev1.NodeMode {
	switch mode {
	case "migrate":
		return nodev1.NodeMode_NODE_MODE_MIGRATE
	case "collect":
		return nodev1.NodeMode_NODE_MODE_COLLECT
	default:
		return nodev1.NodeMode_NODE_MODE_UNSPECIFIED
	}
}

func contains(items []string, target string) bool {
	for _, item := range items {
		if item == target {
			return true
		}
	}
	return false
}
