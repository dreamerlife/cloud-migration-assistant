package session

import (
	"bufio"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/pem"
	"io"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/status"

	"cma/node/internal/config"
	nodev1 "cma/node/internal/pb/nodev1"
)

// TestMain 隔离宿主环境中的代理变量，需要验证 HTTPS_PROXY 的用例用 t.Setenv 设置。
func TestMain(m *testing.M) {
	_ = os.Unsetenv("HTTPS_PROXY")
	_ = os.Unsetenv("https_proxy")
	os.Exit(m.Run())
}

// testPKI 在测试临时目录生成 CA、服务端证书与客户端证书，模拟 mTLS 环境。
type testPKI struct {
	caFile         string
	clientCertFile string
	clientKeyFile  string
	serverCert     tls.Certificate
	caPool         *x509.CertPool
	caCert         *x509.Certificate
	caKey          *ecdsa.PrivateKey
}

func newTestPKI(t *testing.T) *testPKI {
	t.Helper()
	dir := t.TempDir()

	caKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	caTmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "cma-test-ca"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	caDER, err := x509.CreateCertificate(rand.Reader, caTmpl, caTmpl, &caKey.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	caCert, err := x509.ParseCertificate(caDER)
	if err != nil {
		t.Fatal(err)
	}
	caFile := filepath.Join(dir, "ca.pem")
	writePEM(t, caFile, "CERTIFICATE", caDER)

	serverCertFile := filepath.Join(dir, "server.crt")
	serverKeyFile := filepath.Join(dir, "server.key")
	issueCert(t, caCert, caKey, &x509.Certificate{
		SerialNumber: big.NewInt(2),
		Subject:      pkix.Name{CommonName: "localhost"},
		DNSNames:     []string{"localhost"},
		IPAddresses:  []net.IP{net.ParseIP("127.0.0.1")},
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}, serverCertFile, serverKeyFile)
	serverCert, err := tls.LoadX509KeyPair(serverCertFile, serverKeyFile)
	if err != nil {
		t.Fatal(err)
	}

	clientCertFile := filepath.Join(dir, "client.crt")
	clientKeyFile := filepath.Join(dir, "client.key")
	issueCert(t, caCert, caKey, &x509.Certificate{
		SerialNumber: big.NewInt(3),
		Subject:      pkix.Name{CommonName: "test-node"},
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}, clientCertFile, clientKeyFile)

	pool := x509.NewCertPool()
	pool.AddCert(caCert)
	return &testPKI{
		caFile:         caFile,
		clientCertFile: clientCertFile,
		clientKeyFile:  clientKeyFile,
		serverCert:     serverCert,
		caPool:         pool,
		caCert:         caCert,
		caKey:          caKey,
	}
}

func issueCert(t *testing.T, caCert *x509.Certificate, caKey *ecdsa.PrivateKey, tmpl *x509.Certificate, certFile, keyFile string) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl.NotBefore = time.Now().Add(-time.Hour)
	tmpl.NotAfter = time.Now().Add(24 * time.Hour)
	tmpl.KeyUsage = x509.KeyUsageDigitalSignature
	der, err := x509.CreateCertificate(rand.Reader, tmpl, caCert, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	writePEM(t, certFile, "CERTIFICATE", der)
	keyDER, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	writePEM(t, keyFile, "EC PRIVATE KEY", keyDER)
}

func writePEM(t *testing.T, path, blockType string, der []byte) {
	t.Helper()
	data := pem.EncodeToMemory(&pem.Block{Type: blockType, Bytes: der})
	if err := os.WriteFile(path, data, 0o600); err != nil {
		t.Fatal(err)
	}
}

// copyFile 复制证书或私钥到独立路径，便于断言续签前后的文件内容。
func copyFile(t *testing.T, src, dst string) {
	t.Helper()
	data, err := os.ReadFile(src)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dst, data, 0o600); err != nil {
		t.Fatal(err)
	}
}

// configWithFiles 构造指向指定证书文件的节点配置。
func configWithFiles(pki *testPKI, addr, certFile, keyFile, caFile string) *config.Config {
	return &config.Config{
		NodeID:      "node-1",
		ConsoleAddr: addr,
		CertFile:    certFile,
		KeyFile:     keyFile,
		CAFile:      caFile,
	}
}

// testNodeService 模拟控制台 NodeService：握手、心跳、序号确认与证书续签，
// 并可按次数强制断开连接用于验证重连。语义与 cma-node-gateway 的 NodeConnectService 对齐：
// 心跳不带序号故不回复 Ack，只有 seq > 0 的业务上报才回复 Ack。
type testNodeService struct {
	nodev1.UnimplementedNodeServiceServer
	protocol         string
	heartbeatSeconds int32
	dropAfterWelcome int64
	// pki 非空时为证书续签请求签发新证书；为空则忽略续签请求。
	pki *testPKI
	// renewCN 续签证书的 CN；为空时沿用握手上报的 node_id。
	renewCN string
	// renewFail 为真时对续签请求返回错误，用于验证节点保持连接并重试。
	renewFail bool

	connects  atomic.Int64
	hellos    atomic.Int64
	acks      atomic.Int64
	heartbeat atomic.Int64
	renewReqs atomic.Int64
	uploads   atomic.Int64

	mu        sync.Mutex
	lastHello *nodev1.Hello
	maxSeq    uint64
}

func (s *testNodeService) hello() *nodev1.Hello {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.lastHello
}

// lastSeq 返回收到的最大业务上报序号。
func (s *testNodeService) lastSeq() uint64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.maxSeq
}

func (s *testNodeService) Connect(stream nodev1.NodeService_ConnectServer) error {
	idx := s.connects.Add(1)
	msg, err := stream.Recv()
	if err != nil {
		return err
	}
	hello := msg.GetHello()
	if hello == nil {
		return status.Error(codes.InvalidArgument, "first message must be hello")
	}
	if hello.GetNodeId() == "" {
		return status.Error(codes.InvalidArgument, "node_id is required")
	}
	s.hellos.Add(1)
	s.mu.Lock()
	s.lastHello = hello
	s.mu.Unlock()
	protocol := s.protocol
	if protocol == "" {
		protocol = ProtocolV1
	}
	if err := stream.Send(&nodev1.ConsoleMessage{Body: &nodev1.ConsoleMessage_Welcome{
		Welcome: &nodev1.Welcome{Protocol: protocol, HeartbeatSeconds: s.heartbeatSeconds},
	}}); err != nil {
		return err
	}
	if idx <= s.dropAfterWelcome {
		return nil
	}
	for {
		msg, err := stream.Recv()
		if err != nil {
			if err == io.EOF {
				return nil
			}
			return err
		}
		if msg.GetHeartbeat() != nil {
			s.heartbeat.Add(1)
		}
		if renew := msg.GetCertRenewRequest(); renew != nil {
			s.renewReqs.Add(1)
			if s.renewFail {
				return status.Error(codes.Internal, "certificate signing failed")
			}
			resp, err := s.signRenewal(renew.GetCsrPem())
			if err != nil {
				return err
			}
			if err := stream.Send(resp); err != nil {
				return err
			}
		}
		// 与控制台一致：只有 seq > 0 的消息才回复 Ack，心跳与续签请求不带序号。
		if msg.GetSeq() > 0 {
			s.uploads.Add(1)
			s.mu.Lock()
			if msg.GetSeq() > s.maxSeq {
				s.maxSeq = msg.GetSeq()
			}
			s.mu.Unlock()
			if err := stream.Send(&nodev1.ConsoleMessage{Body: &nodev1.ConsoleMessage_Ack{
				Ack: &nodev1.Ack{Seq: msg.GetSeq()},
			}}); err != nil {
				return err
			}
			s.acks.Add(1)
		}
	}
}

// signRenewal 按测试 CA 签发续签证书，CN 取握手上报的节点标识。
func (s *testNodeService) signRenewal(csrPEM string) (*nodev1.ConsoleMessage, error) {
	if s.pki == nil {
		return nil, status.Error(codes.Unimplemented, "certificate renewal not supported")
	}
	block, _ := pem.Decode([]byte(csrPEM))
	if block == nil || block.Type != "CERTIFICATE REQUEST" {
		return nil, status.Error(codes.InvalidArgument, "malformed csr")
	}
	csr, err := x509.ParseCertificateRequest(block.Bytes)
	if err != nil {
		return nil, status.Error(codes.InvalidArgument, "malformed csr")
	}
	if err := csr.CheckSignature(); err != nil {
		return nil, status.Error(codes.InvalidArgument, "csr signature invalid")
	}
	cn := s.renewCN
	if cn == "" {
		cn = s.hello().GetNodeId()
	}
	notAfter := time.Now().Add(365 * 24 * time.Hour)
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()),
		Subject:      pkix.Name{CommonName: cn},
		NotBefore:    time.Now().Add(-5 * time.Minute),
		NotAfter:     notAfter,
		KeyUsage:     x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, s.pki.caCert, csr.PublicKey, s.pki.caKey)
	if err != nil {
		return nil, status.Error(codes.Internal, "sign certificate: "+err.Error())
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	caPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: s.pki.caCert.Raw})
	return &nodev1.ConsoleMessage{Body: &nodev1.ConsoleMessage_CertRenewResponse{
		CertRenewResponse: &nodev1.CertRenewResponse{
			CertificatePem:   string(certPEM),
			CaCertificatePem: string(caPEM),
			ExpiresAt:        notAfter.Unix(),
		},
	}}, nil
}

// startGRPCServer 启动要求客户端证书的 mTLS gRPC 服务，返回监听地址。
func startGRPCServer(t *testing.T, pki *testPKI, svc *testNodeService) string {
	t.Helper()
	tlsCfg := &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{pki.serverCert},
		ClientAuth:   tls.RequireAndVerifyClientCert,
		ClientCAs:    pki.caPool,
	}
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := grpc.NewServer(grpc.Creds(credentials.NewTLS(tlsCfg)))
	nodev1.RegisterNodeServiceServer(srv, svc)
	go func() { _ = srv.Serve(lis) }()
	t.Cleanup(func() {
		srv.Stop()
		_ = lis.Close()
	})
	return lis.Addr().String()
}

// startTCPRelay 模拟按四层转发的负载均衡（TCP 443 透传），mTLS 仍在节点与网关之间端到端建立。
func startTCPRelay(t *testing.T, target string) string {
	t.Helper()
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	var mu sync.Mutex
	var conns []net.Conn
	record := func(c net.Conn) {
		mu.Lock()
		conns = append(conns, c)
		mu.Unlock()
	}
	go func() {
		for {
			client, err := lis.Accept()
			if err != nil {
				return
			}
			record(client)
			go func() {
				upstream, err := net.DialTimeout("tcp", target, 5*time.Second)
				if err != nil {
					_ = client.Close()
					return
				}
				record(upstream)
				done := make(chan struct{}, 2)
				go func() { _, _ = io.Copy(upstream, client); done <- struct{}{} }()
				go func() { _, _ = io.Copy(client, upstream); done <- struct{}{} }()
				<-done
				_ = client.Close()
				_ = upstream.Close()
			}()
		}
	}()
	t.Cleanup(func() {
		_ = lis.Close()
		mu.Lock()
		for _, c := range conns {
			_ = c.Close()
		}
		mu.Unlock()
	})
	return lis.Addr().String()
}

// startConnectProxy 启动只支持 CONNECT 的 HTTP 代理；auth 非空时要求 Proxy-Authorization。
func startConnectProxy(t *testing.T, auth string) (proxyAddr string, connects *atomic.Int64) {
	t.Helper()
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	counter := &atomic.Int64{}
	var mu sync.Mutex
	var conns []net.Conn
	record := func(c net.Conn) {
		mu.Lock()
		conns = append(conns, c)
		mu.Unlock()
	}
	go func() {
		for {
			client, err := lis.Accept()
			if err != nil {
				return
			}
			record(client)
			go handleConnectProxy(client, auth, counter, record)
		}
	}()
	t.Cleanup(func() {
		_ = lis.Close()
		mu.Lock()
		for _, c := range conns {
			_ = c.Close()
		}
		mu.Unlock()
	})
	return lis.Addr().String(), counter
}

func handleConnectProxy(client net.Conn, auth string, counter *atomic.Int64, record func(net.Conn)) {
	defer func() { _ = client.Close() }()
	br := bufio.NewReader(client)
	req, err := http.ReadRequest(br)
	if err != nil {
		return
	}
	if req.Method != http.MethodConnect {
		_, _ = io.WriteString(client, "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n")
		return
	}
	if auth != "" && req.Header.Get("Proxy-Authorization") != "Basic "+base64.StdEncoding.EncodeToString([]byte(auth)) {
		_, _ = io.WriteString(client, "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n")
		return
	}
	upstream, err := net.DialTimeout("tcp", req.Host, 5*time.Second)
	if err != nil {
		_, _ = io.WriteString(client, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
		return
	}
	record(upstream)
	counter.Add(1)
	if _, err := io.WriteString(client, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		_ = upstream.Close()
		return
	}
	done := make(chan struct{}, 2)
	go func() {
		_, _ = io.Copy(upstream, br)
		done <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(client, upstream)
		done <- struct{}{}
	}()
	<-done
	_ = upstream.Close()
	_, _ = io.Copy(io.Discard, br)
}

func waitFor(t *testing.T, timeout time.Duration, cond func() bool, desc string) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", desc)
}
