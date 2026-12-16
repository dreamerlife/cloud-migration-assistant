package session

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/url"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"cma/node/internal/config"
	nodev1 "cma/node/internal/pb/nodev1"
)

func clientConfig(pki *testPKI, addr, proxy string) *config.Config {
	return &config.Config{
		NodeID:      "node-1",
		ConsoleAddr: addr,
		CertFile:    pki.clientCertFile,
		KeyFile:     pki.clientKeyFile,
		CAFile:      pki.caFile,
		HTTPSProxy:  proxy,
	}
}

func fastOptions() Options {
	return Options{
		InitialBackoff:   time.Millisecond,
		MaxBackoff:       5 * time.Millisecond,
		DialTimeout:      2 * time.Second,
		HandshakeTimeout: 3 * time.Second,
		// 测试证书有效期 24 小时，落在续签窗口内；与续签无关的用例统一关闭。
		DisableCertRenewal: true,
		Logf:               func(string, ...any) {},
	}
}

func TestSessionHandshakeHeartbeatAndAck(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30}
	addr := startGRPCServer(t, pki, svc)

	ready := make(chan string, 1)
	opts := fastOptions()
	opts.DisableCertRenewal = true
	opts.OnReady = func(protocol string) { ready <- protocol }
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	select {
	case protocol := <-ready:
		if protocol != ProtocolV1 {
			t.Fatalf("protocol = %q, want %q", protocol, ProtocolV1)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("session did not become ready")
	}
	waitFor(t, 3*time.Second, func() bool { return svc.heartbeat.Load() >= 1 }, "first heartbeat")
	if s.ReadyCount() != 1 {
		t.Fatalf("ready count = %d, want 1", s.ReadyCount())
	}
	hello := svc.hello()
	if hello.GetNodeId() != "node-1" || hello.GetMode() != nodev1.NodeMode_NODE_MODE_COLLECT ||
		hello.GetVersion() != DefaultVersion || len(hello.GetProtocols()) != 1 || hello.GetProtocols()[0] != ProtocolV1 {
		t.Fatalf("unexpected hello: %v", hello)
	}
	// 心跳不带序号：控制台不应回复 Ack，也不应把心跳计入上报序号。
	if svc.acks.Load() != 0 {
		t.Fatalf("server acks = %d, want 0 for seq-less heartbeat", svc.acks.Load())
	}
	if s.LastAckedSeq() != 0 {
		t.Fatalf("last acked seq = %d, want 0", s.LastAckedSeq())
	}
}

func TestSessionHeartbeatTicker(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 1}
	addr := startGRPCServer(t, pki, svc)
	opts := fastOptions()
	opts.DisableCertRenewal = true
	s := NewWithOptions(clientConfig(pki, addr, ""), "migrate", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	waitFor(t, 5*time.Second, func() bool { return svc.heartbeat.Load() >= 2 }, "periodic heartbeat")
	if got := svc.hello().GetMode(); got != nodev1.NodeMode_NODE_MODE_MIGRATE {
		t.Fatalf("mode = %v, want migrate", got)
	}
}

func TestSessionReconnectsAfterServerDrop(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, dropAfterWelcome: 2}
	addr := startGRPCServer(t, pki, svc)
	opts := fastOptions()
	opts.DisableCertRenewal = true
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	waitFor(t, 5*time.Second, func() bool { return s.ReadyCount() >= 3 && svc.hellos.Load() >= 3 }, "3 successful sessions")
	if got := svc.connects.Load(); got != 3 {
		t.Fatalf("server connections = %d, want 3", got)
	}
}

// TestSessionProxyMtls1000Reconnects 对应 T0-06 完成标准：
// 经 HTTP CONNECT 代理与模拟负载均衡（TCP 透传）的 mTLS 长连接，1000 次断线重连全部恢复。
func TestSessionProxyMtls1000Reconnects(t *testing.T) {
	const drops = 1000
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, dropAfterWelcome: drops}
	serverAddr := startGRPCServer(t, pki, svc)
	relayAddr := startTCPRelay(t, serverAddr)
	_, relayPort, err := net.SplitHostPort(relayAddr)
	if err != nil {
		t.Fatal(err)
	}
	proxyAddr, proxyConnects := startConnectProxy(t, "proxyuser:proxypass")
	proxyURL := "http://proxyuser:proxypass@" + proxyAddr
	target := "localhost:" + relayPort

	opts := fastOptions()
	opts.DisableCertRenewal = true
	opts.InitialBackoff = time.Millisecond
	opts.MaxBackoff = 4 * time.Millisecond
	var readyMu sync.Mutex
	var protocols []string
	opts.OnReady = func(protocol string) {
		readyMu.Lock()
		protocols = append(protocols, protocol)
		readyMu.Unlock()
	}
	s := NewWithOptions(clientConfig(pki, target, proxyURL), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	// 首次连接 + 1000 次断线重连 = 1001 次成功握手
	waitFor(t, 120*time.Second, func() bool {
		return s.ReadyCount() >= drops+1 && svc.hellos.Load() >= drops+1
	}, "1001 successful sessions through proxy")
	waitFor(t, 3*time.Second, func() bool { return svc.heartbeat.Load() >= 1 }, "heartbeat after final reconnect")

	if got := s.ReadyCount(); got != drops+1 {
		t.Fatalf("ready count = %d, want %d", got, drops+1)
	}
	if got := svc.hellos.Load(); got != drops+1 {
		t.Fatalf("server hellos = %d, want %d", got, drops+1)
	}
	if got := proxyConnects.Load(); got < drops+1 {
		t.Fatalf("proxy CONNECT count = %d, want >= %d", got, drops+1)
	}
	readyMu.Lock()
	for _, p := range protocols {
		if p != ProtocolV1 {
			readyMu.Unlock()
			t.Fatalf("negotiated protocol = %q, want %q", p, ProtocolV1)
		}
	}
	readyMu.Unlock()
	t.Logf("reconnects=%d proxy_connects=%d", drops, proxyConnects.Load())
}

func TestSessionRejectsUnexpectedProtocol(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{protocol: "cma.node.v9", heartbeatSeconds: 30}
	addr := startGRPCServer(t, pki, svc)
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", fastOptions())
	go s.Run()
	waitFor(t, 3*time.Second, func() bool { return svc.connects.Load() >= 2 }, "client retry after bad protocol")
	if s.ReadyCount() != 0 {
		t.Fatalf("ready count = %d, want 0", s.ReadyCount())
	}
	s.Close()
	s.Wait()
}

func TestSessionRejectsClientCertFromOtherCA(t *testing.T) {
	serverPKI := newTestPKI(t)
	otherPKI := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30}
	addr := startGRPCServer(t, serverPKI, svc)

	logged := make(chan string, 8)
	opts := fastOptions()
	opts.Logf = func(format string, args ...any) {
		select {
		case logged <- format:
		default:
		}
	}
	cfg := &config.Config{
		NodeID:      "node-1",
		ConsoleAddr: addr,
		CertFile:    otherPKI.clientCertFile,
		KeyFile:     otherPKI.clientKeyFile,
		CAFile:      serverPKI.caFile,
	}
	s := NewWithOptions(cfg, "collect", opts)
	go s.Run()
	select {
	case <-logged:
	case <-time.After(5 * time.Second):
		t.Fatal("expected reconnect log for rejected mTLS handshake")
	}
	if s.ReadyCount() != 0 || svc.hellos.Load() != 0 {
		t.Fatalf("unexpected handshake success: ready=%d hellos=%d", s.ReadyCount(), svc.hellos.Load())
	}
	s.Close()
	s.Wait()
}

func TestSessionCloseWhileUnavailable(t *testing.T) {
	pki := newTestPKI(t)
	// 取一个已关闭的端口模拟控制台不可达
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := lis.Addr().String()
	_ = lis.Close()

	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", fastOptions())
	go s.Run()
	time.Sleep(50 * time.Millisecond)
	s.Close()
	done := make(chan struct{})
	go func() {
		s.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("session did not stop after Close")
	}
	s.Close() // 重复关闭安全
	if s.ReadyCount() != 0 {
		t.Fatalf("ready count = %d, want 0", s.ReadyCount())
	}
}

func TestSessionRequiresNodeID(t *testing.T) {
	pki := newTestPKI(t)
	cfg := clientConfig(pki, "localhost:443", "")
	cfg.NodeID = ""
	logged := make(chan struct{}, 4)
	opts := fastOptions()
	opts.Logf = func(string, ...any) {
		select {
		case logged <- struct{}{}:
		default:
		}
	}
	s := NewWithOptions(cfg, "collect", opts)
	go s.Run()
	select {
	case <-logged:
	case <-time.After(3 * time.Second):
		t.Fatal("expected validation error log")
	}
	s.Close()
	s.Wait()
}

func TestTLSConfigErrors(t *testing.T) {
	pki := newTestPKI(t)
	cases := []struct {
		name string
		cfg  *config.Config
	}{
		{"missing files", &config.Config{NodeID: "n", ConsoleAddr: "localhost:443"}},
		{"missing cert file", &config.Config{NodeID: "n", ConsoleAddr: "localhost:443",
			CertFile: pki.clientCertFile + ".nope", KeyFile: pki.clientKeyFile, CAFile: pki.caFile}},
		{"bad ca", &config.Config{NodeID: "n", ConsoleAddr: "localhost:443",
			CertFile: pki.clientCertFile, KeyFile: pki.clientKeyFile, CAFile: pki.clientCertFile + ".missing"}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			s := New(tc.cfg, "collect")
			if _, err := s.tlsConfig(); err == nil {
				t.Fatal("expected error")
			}
		})
	}
	badCA := t.TempDir() + "/bad.pem"
	if err := os.WriteFile(badCA, []byte("not a cert"), 0o600); err != nil {
		t.Fatal(err)
	}
	s := New(&config.Config{NodeID: "n", ConsoleAddr: "localhost:443",
		CertFile: pki.clientCertFile, KeyFile: pki.clientKeyFile, CAFile: badCA}, "collect")
	if _, err := s.tlsConfig(); err == nil {
		t.Fatal("expected invalid ca error")
	}
	// 正常配置：TLS 版本下限与 ServerName
	s = New(clientConfig(pki, "cma.example.com:443", ""), "collect")
	got, err := s.tlsConfig()
	if err != nil {
		t.Fatal(err)
	}
	if got.MinVersion != tls.VersionTLS12 || got.ServerName != "cma.example.com" || len(got.Certificates) != 1 {
		t.Fatalf("unexpected tls config: %+v", got)
	}
}

func TestDialerValidation(t *testing.T) {
	pki := newTestPKI(t)
	for _, proxy := range []string{"socks5://127.0.0.1:1080", "://bad", "http://", "http://host:badport"} {
		s := New(clientConfig(pki, "localhost:443", proxy), "collect")
		_, err := s.dialer()
		if err == nil {
			t.Fatalf("proxy %q: expected error", proxy)
		}
	}
	s := New(clientConfig(pki, "localhost:443", ""), "collect")
	if _, err := s.dialer(); err != nil {
		t.Fatalf("direct dialer error: %v", err)
	}
}

func TestDialViaProxyAuthRejected(t *testing.T) {
	proxyAddr, _ := startConnectProxy(t, "good:pass")
	u, err := url.Parse("http://user:wrong@" + proxyAddr)
	if err != nil {
		t.Fatal(err)
	}
	conn, err := dialViaProxy(context.Background(), &net.Dialer{Timeout: time.Second}, u, "127.0.0.1:443")
	if err == nil {
		_ = conn.Close()
		t.Fatal("expected 407 error")
	}
	if !strings.Contains(err.Error(), "407") {
		t.Fatalf("error = %v, want proxy 407", err)
	}
}

func TestDialViaProxyBufferedData(t *testing.T) {
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = lis.Close() }()
	go func() {
		conn, err := lis.Accept()
		if err != nil {
			return
		}
		defer func() { _ = conn.Close() }()
		buf := make([]byte, 1024)
		_, _ = conn.Read(buf)
		_, _ = conn.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\nPING"))
	}()
	u, err := url.Parse("http://" + lis.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	conn, err := dialViaProxy(ctx, &net.Dialer{Timeout: time.Second}, u, "127.0.0.1:443")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	got := make([]byte, 4)
	if _, err := io.ReadFull(conn, got); err != nil {
		t.Fatal(err)
	}
	if string(got) != "PING" {
		t.Fatalf("buffered data = %q, want PING", got)
	}
}

func TestSessionUsesHTTPSProxyEnv(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30}
	addr := startGRPCServer(t, pki, svc)
	proxyAddr, conns := startConnectProxy(t, "")
	t.Setenv("HTTPS_PROXY", "http://"+proxyAddr)

	opts := fastOptions()
	opts.Logf = func(string, ...any) {}
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	waitFor(t, 5*time.Second, func() bool { return s.ReadyCount() >= 1 }, "session through HTTPS_PROXY env")
	if conns.Load() < 1 {
		t.Fatalf("proxy CONNECT count = %d, want >= 1", conns.Load())
	}
}

func TestConfigProxyOverridesEnv(t *testing.T) {
	pki := newTestPKI(t)
	t.Setenv("HTTPS_PROXY", "socks5://invalid-host:1")
	s := New(clientConfig(pki, "localhost:443", "http://127.0.0.1:7890"), "collect")
	if _, err := s.dialer(); err != nil {
		t.Fatalf("config proxy should override env: %v", err)
	}
}

func TestSessionBackoffResetsAfterReadyAndDisconnectCallback(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, dropAfterWelcome: 4}
	addr := startGRPCServer(t, pki, svc)

	var disconnected atomic.Int64
	var readyCount atomic.Int64
	var mu sync.Mutex
	var lastDisconnect time.Time
	var gaps []time.Duration

	opts := Options{
		InitialBackoff:     50 * time.Millisecond,
		MaxBackoff:         2 * time.Second,
		DialTimeout:        2 * time.Second,
		HandshakeTimeout:   3 * time.Second,
		DisableCertRenewal: true,
		Logf:               func(string, ...any) {},
		OnDisconnect: func(error) {
			disconnected.Add(1)
			mu.Lock()
			lastDisconnect = time.Now()
			mu.Unlock()
		},
		OnReady: func(string) {
			now := time.Now()
			mu.Lock()
			if !lastDisconnect.IsZero() {
				gaps = append(gaps, now.Sub(lastDisconnect))
			}
			lastDisconnect = time.Time{}
			mu.Unlock()
			readyCount.Add(1)
		},
	}
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	waitFor(t, 5*time.Second, func() bool {
		return readyCount.Load() >= 5 && disconnected.Load() >= 4
	}, "5 ready states and 4 disconnects")
	mu.Lock()
	defer mu.Unlock()
	if len(gaps) != 4 {
		t.Fatalf("recovery gaps = %d, want 4", len(gaps))
	}
	for i, gap := range gaps {
		if gap > 350*time.Millisecond {
			t.Fatalf("gap[%d] = %s, backoff should reset to 50ms after each ready", i, gap)
		}
	}
}

func TestNextBackoff(t *testing.T) {
	if got := nextBackoff(time.Second, 30*time.Second); got != 2*time.Second {
		t.Fatalf("got %s", got)
	}
	if got := nextBackoff(16*time.Second, 30*time.Second); got != 30*time.Second {
		t.Fatalf("got %s, want cap 30s", got)
	}
	if got := nextBackoff(5*time.Second, 3*time.Second); got != 3*time.Second {
		t.Fatalf("got %s, want cap 3s", got)
	}
	if got := nextBackoff(time.Duration(1<<62), 30*time.Second); got != 30*time.Second {
		t.Fatalf("got %s, want cap on overflow", got)
	}
}

func TestDialViaProxyConnectRejected(t *testing.T) {
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = lis.Close() }()
	go func() {
		conn, err := lis.Accept()
		if err != nil {
			return
		}
		defer func() { _ = conn.Close() }()
		buf := make([]byte, 1024)
		_, _ = conn.Read(buf)
		_, _ = io.WriteString(conn, "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n")
	}()
	u, err := url.Parse("http://" + lis.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	conn, err := dialViaProxy(ctx, &net.Dialer{Timeout: time.Second}, u, "console.cma.test:443")
	if err == nil {
		_ = conn.Close()
		t.Fatal("expected error for rejected CONNECT")
	}
	if !strings.Contains(err.Error(), "405") {
		t.Fatalf("error = %v, want status 405", err)
	}
}

func TestNewDefaults(t *testing.T) {
	pki := newTestPKI(t)
	cfg := &config.Config{NodeID: "n-1", ConsoleAddr: "localhost:443", CertFile: pki.clientCertFile,
		KeyFile: pki.clientKeyFile, CAFile: pki.caFile}
	s := New(cfg, "collect")
	if s.opts.NodeID != "n-1" || s.opts.Version != DefaultVersion || s.opts.Protocols[0] != ProtocolV1 {
		t.Fatalf("unexpected defaults: %+v", s.opts)
	}
	if s.opts.InitialBackoff != defaultInitialBackoff || s.opts.MaxBackoff != defaultMaxBackoff ||
		s.opts.DialTimeout != defaultDialTimeout || s.opts.HandshakeTimeout != defaultHandshakeTimeout {
		t.Fatalf("unexpected timing defaults: %+v", s.opts)
	}
	if nodeMode("unknown") != nodev1.NodeMode_NODE_MODE_UNSPECIFIED {
		t.Fatal("unknown mode should map to UNSPECIFIED")
	}
	s2 := NewWithOptions(cfg, "collect", Options{NodeID: "x", InitialBackoff: 5 * time.Second, MaxBackoff: time.Second})
	if s2.opts.MaxBackoff != 5*time.Second {
		t.Fatalf("max backoff = %s, want clamped to initial", s2.opts.MaxBackoff)
	}
}
