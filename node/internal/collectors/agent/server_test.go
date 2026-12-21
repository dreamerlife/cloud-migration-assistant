package agent

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"net"
	"sync"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"
)

type memReporter struct {
	mu   sync.Mutex
	seq  uint64
	msgs []*nodev1.NodeMessage
}

func (m *memReporter) Enqueue(body *nodev1.NodeMessage) (uint64, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.seq++
	m.msgs = append(m.msgs, body)
	return m.seq, nil
}

type memMetricSink struct {
	mu    sync.Mutex
	count int
}

func (m *memMetricSink) Consume(_ string, pts []*nodev1.MetricPoint) {
	m.mu.Lock()
	m.count += len(pts)
	m.mu.Unlock()
}

type backfillMetricSink struct {
	memMetricSink
	backfilled int
	calls      int
}

func (m *backfillMetricSink) Backfill(_ string, pts []*nodev1.MetricPoint) (int, int, error) {
	m.mu.Lock()
	m.backfilled += len(pts)
	m.calls++
	m.mu.Unlock()
	return len(pts), 1, nil
}

type mapTokenValidator struct {
	mu     sync.Mutex
	tokens map[string]int
}

func (v *mapTokenValidator) ValidateAndConsume(token string, _ time.Time) error {
	v.mu.Lock()
	defer v.mu.Unlock()
	left, ok := v.tokens[token]
	if !ok || left <= 0 {
		return ErrInvalidToken
	}
	v.tokens[token] = left - 1
	return nil
}

func makeTestCA(t *testing.T) (*x509.Certificate, *ecdsa.PrivateKey, []byte) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "cma-test-ca"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		IsCA:                  true,
		BasicConstraintsValid: true,
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return cert, key, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
}

func makeSignedCert(t *testing.T, ca *x509.Certificate, caKey *ecdsa.PrivateKey, cn string, notBefore, notAfter time.Time, isServer bool) tls.Certificate {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()),
		Subject:      pkix.Name{CommonName: cn},
		NotBefore:    notBefore,
		NotAfter:     notAfter,
		KeyUsage:     x509.KeyUsageDigitalSignature,
	}
	if isServer {
		tmpl.ExtKeyUsage = []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}
		tmpl.IPAddresses = []net.IP{net.ParseIP("127.0.0.1")}
	} else {
		tmpl.ExtKeyUsage = []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth}
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, ca, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}
}

func makeCSR(t *testing.T, cn string) []byte {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.CertificateRequest{Subject: pkix.Name{CommonName: cn}}
	der, err := x509.CreateCertificateRequest(rand.Reader, tmpl, key)
	if err != nil {
		t.Fatal(err)
	}
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE REQUEST", Bytes: der})
}

func TestAgentCA_TokenExchangeBoundaries(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	validator := &mapTokenValidator{tokens: map[string]int{"valid-tok": 1}}
	agentCA := NewAgentCA(ca, caKey, caPEM, validator)
	csr := makeCSR(t, "10.0.0.10")

	// 正常签发
	resp, err := agentCA.IssueCertificate(CertIssueRequest{HostIP: "10.0.0.10", Token: "valid-tok", CSRPEM: csr})
	if err != nil {
		t.Fatalf("expected valid cert issuance, got %v", err)
	}
	if len(resp.CertificatePEM) == 0 || len(resp.CACertificatePEM) == 0 {
		t.Fatalf("missing pem output")
	}
	// 单次令牌再次使用应被拒绝
	if _, err := agentCA.IssueCertificate(CertIssueRequest{HostIP: "10.0.0.10", Token: "valid-tok", CSRPEM: csr}); err == nil {
		t.Fatalf("expected exhausted token error")
	}
	// 未知令牌应被拒绝
	if _, err := agentCA.IssueCertificate(CertIssueRequest{HostIP: "10.0.0.10", Token: "bad-tok", CSRPEM: csr}); err == nil {
		t.Fatalf("expected invalid token error")
	}
	// 无效 CSR 应被拒绝
	validator2 := &mapTokenValidator{tokens: map[string]int{"tok2": 1}}
	agentCA2 := NewAgentCA(ca, caKey, caPEM, validator2)
	if _, err := agentCA2.IssueCertificate(CertIssueRequest{HostIP: "10.0.0.10", Token: "tok2", CSRPEM: []byte("not-a-csr")}); err == nil {
		t.Fatalf("expected invalid csr error")
	}
}

func TestAgentServer_MTLSRejectsInvalidCertsAndForwardsReports(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	otherCA, otherCAKey, _ := makeTestCA(t)
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(caPEM)

	serverCert := makeSignedCert(t, ca, caKey, "127.0.0.1", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), true)
	tlsCfg := &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{serverCert},
		ClientCAs:    pool,
		ClientAuth:   tls.RequireAndVerifyClientCert,
	}

	rep := &memReporter{}
	sink := &memMetricSink{}
	gs, svc, lis, err := StartAgentGRPCServer("127.0.0.1:0", tlsCfg, AgentServerOptions{Reporter: rep, MetricSink: sink})
	if err != nil {
		t.Fatal(err)
	}
	defer gs.Stop()
	go func() { _ = gs.Serve(lis) }()

	sendOnce := func(clientTLS *tls.Config) (*nodev1.AgentAck, error) {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		conn, err := grpc.DialContext(ctx, lis.Addr().String(), grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)), grpc.WithBlock())
		if err != nil {
			return nil, err
		}
		defer func() { _ = conn.Close() }()
		cli := nodev1.NewAgentServiceClient(conn)
		stream, err := cli.Report(ctx)
		if err != nil {
			return nil, err
		}
		req := &nodev1.AgentReport{
			HostIp: "10.0.1.9",
			Capabilities: &nodev1.AgentCapabilities{
				Os:             "linux",
				Arch:           "amd64",
				KernelRelease:  "3.10.0",
				Mode:           ModePoll,
				Fallback:       true,
				FallbackReason: "kernel < 4.18",
			},
			HostPayloadJson: []byte(`{"system":{"hostname":"node-a"}}`),
			Connections:     []*nodev1.Connection{{SrcIp: "10.0.1.9", DstIp: "10.0.1.2", DstPort: 3306, Protocol: "tcp", Count: 1}},
			Metrics:         []*nodev1.MetricPoint{{HostIp: "10.0.1.9", Metric: "cpu", Ts: time.Now().Unix(), Avg: 12.5, Max: 12.5}},
			CollectedAt:     time.Now().Unix(),
		}
		if err := stream.Send(req); err != nil {
			return nil, err
		}
		return stream.CloseAndRecv()
	}

	// 1) 无客户端证书应被拒绝
	noCertTLS := &tls.Config{MinVersion: tls.VersionTLS12, RootCAs: pool, ServerName: "127.0.0.1"}
	if _, err := sendOnce(noCertTLS); err == nil {
		t.Fatalf("expected missing client cert to be rejected")
	}

	// 2) 伪造/不受信任 CA 签发证书应被拒绝
	forgedCert := makeSignedCert(t, otherCA, otherCAKey, "10.0.1.9", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), false)
	forgedTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{forgedCert}, RootCAs: pool, ServerName: "127.0.0.1"}
	if _, err := sendOnce(forgedTLS); err == nil {
		t.Fatalf("expected forged client cert to be rejected")
	}

	// 3) 过期证书应被拒绝
	expiredCert := makeSignedCert(t, ca, caKey, "10.0.1.9", time.Now().Add(-2*time.Hour), time.Now().Add(-time.Hour), false)
	expiredTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{expiredCert}, RootCAs: pool, ServerName: "127.0.0.1"}
	if _, err := sendOnce(expiredTLS); err == nil {
		t.Fatalf("expected expired client cert to be rejected")
	}

	// 4) 合法 mTLS 证书应成功接收，写入队列且标记「依赖不完整」，并返回控制指令
	svc.QueueControl("10.0.1.9", "stop")
	validCert := makeSignedCert(t, ca, caKey, "agent:10.0.1.9", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), false)
	validTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{validCert}, RootCAs: pool, ServerName: "127.0.0.1"}
	ack, err := sendOnce(validTLS)
	if err != nil {
		t.Fatalf("expected valid mTLS report to succeed, got %v", err)
	}
	if !ack.GetOk() || ack.GetControlAction() != "stop" {
		t.Fatalf("unexpected ack: %+v", ack)
	}

	rep.mu.Lock()
	defer rep.mu.Unlock()
	if len(rep.msgs) != 3 {
		t.Fatalf("expected 3 queued messages (host/conn/metric), got %d", len(rep.msgs))
	}
	var doc map[string]any
	hostPayload := rep.msgs[0].GetHostBatch().GetHosts()[0].GetPayloadJson()
	if err := json.Unmarshal(hostPayload, &doc); err != nil {
		t.Fatalf("unmarshal enriched host payload: %v", err)
	}
	flags, _ := doc["flags"].([]any)
	foundFlag := false
	for _, f := range flags {
		if f == FlagIncompleteDependency {
			foundFlag = true
		}
	}
	if !foundFlag {
		t.Fatalf("expected flag %q in %+v", FlagIncompleteDependency, doc)
	}
	if sink.count != 1 {
		t.Fatalf("expected metricSink count=1, got %d", sink.count)
	}
}

type fakeEnroller struct {
	mu      sync.Mutex
	calls   int
	lastReq *nodev1.AgentEnrollRequest
	resp    *nodev1.AgentEnrollResponse
	err     error
}

func (f *fakeEnroller) Enroll(_ context.Context, req *nodev1.AgentEnrollRequest) (*nodev1.AgentEnrollResponse, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls++
	f.lastReq = req
	if f.err != nil {
		return nil, f.err
	}
	if f.resp != nil {
		return f.resp, nil
	}
	return &nodev1.AgentEnrollResponse{RequestId: req.GetRequestId(), Ok: true}, nil
}

func TestAgentServer_EnrollAllowsNoClientCertAndReportRequiresCert(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(caPEM)
	serverCert := makeSignedCert(t, ca, caKey, "127.0.0.1", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), true)
	tlsCfg := &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{serverCert},
		ClientCAs:    pool,
		ClientAuth:   tls.VerifyClientCertIfGiven,
	}
	enroller := &fakeEnroller{}
	rep := &memReporter{}
	gs, _, lis, err := StartAgentGRPCServer("127.0.0.1:0", tlsCfg,
		AgentServerOptions{Reporter: rep, Enroller: enroller})
	if err != nil {
		t.Fatal(err)
	}
	defer gs.Stop()
	go func() { _ = gs.Serve(lis) }()

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	clientTLS := &tls.Config{MinVersion: tls.VersionTLS12, RootCAs: pool, ServerName: "127.0.0.1"}
	conn, err := grpc.DialContext(ctx, lis.Addr().String(),
		grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)), grpc.WithBlock())
	if err != nil {
		t.Fatalf("dial without client cert: %v", err)
	}
	defer func() { _ = conn.Close() }()
	cli := nodev1.NewAgentServiceClient(conn)

	// 无客户端证书可以调用 Enroll（令牌换证）
	enrollResp, err := cli.Enroll(ctx, &nodev1.AgentEnrollRequest{
		RequestId: "req-1", Token: "valid-token", CsrPem: string(makeCSR(t, "10.0.0.10")), HostIp: "10.0.0.10",
	})
	if err != nil {
		t.Fatalf("Enroll without client cert: %v", err)
	}
	if !enrollResp.GetOk() || enrollResp.GetRequestId() != "req-1" || enroller.calls != 1 ||
		enroller.lastReq.GetToken() != "valid-token" || enroller.lastReq.GetHostIp() != "10.0.0.10" {
		t.Fatalf("unexpected enroll result: %+v calls=%d", enrollResp, enroller.calls)
	}
	// 无效请求字段直接拒绝且不转发
	badResp, err := cli.Enroll(ctx, &nodev1.AgentEnrollRequest{RequestId: "req-2", Token: "", CsrPem: "x", HostIp: "10.0.0.10"})
	if err != nil || badResp.GetOk() || enroller.calls != 1 {
		t.Fatalf("invalid enroll should be rejected locally: %+v err=%v calls=%d", badResp, err, enroller.calls)
	}

	// 无客户端证书调用 Report 必须被拒绝
	stream, err := cli.Report(ctx)
	if err == nil {
		err = stream.Send(&nodev1.AgentReport{HostIp: "10.0.0.10"})
	}
	if err == nil {
		_, err = stream.CloseAndRecv()
	}
	if err == nil {
		t.Fatal("expected Report without client certificate to be rejected")
	}
}

func TestAgentServer_MetricSinkOwnsEnqueueSkipsRawForward(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(caPEM)

	serverCert := makeSignedCert(t, ca, caKey, "127.0.0.1", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), true)
	tlsCfg := &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{serverCert},
		ClientCAs:    pool,
		ClientAuth:   tls.RequireAndVerifyClientCert,
	}

	rep := &memReporter{}
	sink := &memMetricSink{}
	gs, _, lis, err := StartAgentGRPCServer("127.0.0.1:0", tlsCfg, AgentServerOptions{
		Reporter:              rep,
		MetricSink:            sink,
		MetricSinkOwnsEnqueue: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer gs.Stop()
	go func() { _ = gs.Serve(lis) }()

	clientCert := makeSignedCert(t, ca, caKey, "agent:10.0.1.20", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), false)
	clientTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{clientCert}, RootCAs: pool, ServerName: "127.0.0.1"}

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	conn, err := grpc.NewClient(lis.Addr().String(), grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()

	stream, err := nodev1.NewAgentServiceClient(conn).Report(ctx)
	if err != nil {
		t.Fatal(err)
	}
	err = stream.Send(&nodev1.AgentReport{
		HostIp:      "10.0.1.20",
		Metrics:     []*nodev1.MetricPoint{{HostIp: "10.0.1.20", Metric: "cpu", Ts: time.Now().Unix(), Avg: 45, Max: 45}},
		CollectedAt: time.Now().Unix(),
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := stream.CloseAndRecv(); err != nil {
		t.Fatal(err)
	}

	sink.mu.Lock()
	sinkCount := sink.count
	sink.mu.Unlock()
	if sinkCount != 1 {
		t.Fatalf("expected metricSink count=1, got %d", sinkCount)
	}
	rep.mu.Lock()
	defer rep.mu.Unlock()
	if len(rep.msgs) != 0 {
		t.Fatalf("expected 0 raw metric messages forwarded when MetricSinkOwnsEnqueue=true, got %d", len(rep.msgs))
	}
}

func TestAgentServer_RoutesHistoricalMetricsToBackfill(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(caPEM)

	serverCert := makeSignedCert(t, ca, caKey, "127.0.0.1", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), true)
	tlsCfg := &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{serverCert},
		ClientCAs:    pool,
		ClientAuth:   tls.RequireAndVerifyClientCert,
	}

	rep := &memReporter{}
	sink := &backfillMetricSink{}
	gs, _, lis, err := StartAgentGRPCServer("127.0.0.1:0", tlsCfg, AgentServerOptions{
		Reporter:              rep,
		MetricSink:            sink,
		MetricSinkOwnsEnqueue: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer gs.Stop()
	go func() { _ = gs.Serve(lis) }()

	clientCert := makeSignedCert(t, ca, caKey, "agent:10.0.1.21", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), false)
	clientTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{clientCert}, RootCAs: pool, ServerName: "127.0.0.1"}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	conn, err := grpc.NewClient(lis.Addr().String(), grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()

	stream, err := nodev1.NewAgentServiceClient(conn).Report(ctx)
	if err != nil {
		t.Fatal(err)
	}
	oldTS := time.Now().Add(-50 * time.Minute).Truncate(time.Minute).Unix()
	// 模拟断网期间同一分钟的 6 个 10 秒样本分 6 条 AgentReport 补发，应在流结束时合并为一次 Backfill 聚合。
	for i := int64(0); i < 6; i++ {
		if err := stream.Send(&nodev1.AgentReport{
			HostIp:      "10.0.1.21",
			Metrics:     []*nodev1.MetricPoint{{HostIp: "10.0.1.21", Metric: "cpu", Ts: oldTS + i*10, Avg: 10 + float64(i), Max: 10 + float64(i)}},
			CollectedAt: oldTS + i*10,
		}); err != nil {
			t.Fatal(err)
		}
	}
	liveTS := time.Now().Unix()
	if err := stream.Send(&nodev1.AgentReport{
		HostIp:      "10.0.1.21",
		Metrics:     []*nodev1.MetricPoint{{HostIp: "10.0.1.21", Metric: "cpu", Ts: liveTS, Avg: 20, Max: 20}},
		CollectedAt: liveTS,
	}); err != nil {
		t.Fatal(err)
	}
	if _, err := stream.CloseAndRecv(); err != nil {
		t.Fatal(err)
	}

	sink.mu.Lock()
	consumed, backfilled, calls := sink.count, sink.backfilled, sink.calls
	sink.mu.Unlock()
	if consumed != 1 || backfilled != 6 || calls != 1 {
		t.Fatalf("expected 1 live consumed and 6 historical backfilled in 1 call, got consumed=%d backfilled=%d calls=%d",
			consumed, backfilled, calls)
	}
	rep.mu.Lock()
	defer rep.mu.Unlock()
	if len(rep.msgs) != 0 {
		t.Fatalf("expected 0 raw metric messages forwarded, got %d", len(rep.msgs))
	}
}
