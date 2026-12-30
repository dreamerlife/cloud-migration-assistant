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

	sendOnce := func(clientTLS *tls.Config, mutate ...func(*nodev1.AgentReport)) (*nodev1.AgentAck, error) {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		conn, err := grpc.NewClient(lis.Addr().String(), grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)))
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
			HostIp:     "10.0.1.9",
			InstanceId: "inst-valid",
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
		for _, m := range mutate {
			m(req)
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

	validCert := makeSignedCert(t, ca, caKey, "agent:10.0.1.9", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), false)
	validTLS := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{validCert}, RootCAs: pool, ServerName: "127.0.0.1"}
	// 4.1) 尚无活跃实例时拒绝控制指令（不将指令遗留到后续任意实例）
	if svc.QueueControl("10.0.1.9", "stop", "ctl-0", 0, 0) {
		t.Fatalf("control must be rejected before any agent instance reported")
	}
	ack, err := sendOnce(validTLS)
	if err != nil {
		t.Fatalf("expected valid mTLS report to succeed, got %v", err)
	}
	if !ack.GetOk() || ack.GetControlAction() != "" {
		t.Fatalf("unexpected ack before control: %+v", ack)
	}

	rep.mu.Lock()
	if len(rep.msgs) != 3 {
		t.Fatalf("expected 3 queued messages (host/conn/metric), got %d", len(rep.msgs))
	}
	var doc map[string]any
	hostPayload := rep.msgs[0].GetHostBatch().GetHosts()[0].GetPayloadJson()
	rep.mu.Unlock()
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

	// 4.2) 活跃实例存在后入队控制指令；下一次上报 Ack 携带指令标识、目标实例与有效期
	if !svc.QueueControl("10.0.1.9", "stop", "ctl-1", time.Now().Unix(), time.Now().Add(DefaultAgentControlTTL).Unix()) {
		t.Fatalf("control should bind to active agent instance")
	}
	ack, err = sendOnce(validTLS)
	if err != nil {
		t.Fatalf("second valid mTLS report: %v", err)
	}
	if ack.GetControlAction() != "stop" || ack.GetControlId() != "ctl-1" || ack.GetInstanceId() != "inst-valid" ||
		ack.GetExpiresAt() <= time.Now().Unix() {
		t.Fatalf("unexpected control ack: %+v", ack)
	}
	// 指令在收到执行结果前保持待执行（断流重试可重发），同一 control_id 由 Agent 去重。
	if action, id, inst, ok := svc.PendingControl("10.0.1.9"); !ok || action != "stop" || id != "ctl-1" || inst != "inst-valid" {
		t.Fatalf("pending control = %s/%s/%s ok=%v, want stop/ctl-1/inst-valid", action, id, inst, ok)
	}

	// 4.3) Agent 回传执行结果：转发控制台并清除待执行指令
	ack, err = sendOnce(validTLS, func(r *nodev1.AgentReport) {
		r.Metrics = nil
		r.Connections = nil
		r.HostPayloadJson = nil
		r.Capabilities = nil
		r.ControlResult = &nodev1.AgentControlResult{
			ControlId: "ctl-1", InstanceId: "inst-valid", Action: "stop", Ok: true, ExecutedAt: time.Now().Unix(),
		}
	})
	if err != nil {
		t.Fatalf("report with control result: %v", err)
	}
	if ack.GetControlAction() != "" {
		t.Fatalf("completed control must not be delivered again: %+v", ack)
	}
	if _, _, _, ok := svc.PendingControl("10.0.1.9"); ok {
		t.Fatal("pending control not cleared after agent result")
	}
	rep.mu.Lock()
	last := rep.msgs[len(rep.msgs)-1]
	rep.mu.Unlock()
	if cr := last.GetAgentControlResult(); cr == nil || cr.GetControlId() != "ctl-1" || cr.GetHostIp() != "10.0.1.9" || !cr.GetOk() {
		t.Fatalf("control result not forwarded to console queue: %+v", last)
	}
}

// 控制指令绑定到具体 Agent 安装实例、有效期失效、新指令覆盖旧指令，且旧指令不会作用于重新安装实例。
func TestAgentControlLifecycle(t *testing.T) {
	now := time.Unix(1_800_000_000, 0).UTC()
	svc := NewAgentServer(AgentServerOptions{Now: func() time.Time { return now }})
	host := "10.0.0.5"

	if svc.QueueControl(host, "uninstall", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()) {
		t.Fatal("control accepted without active agent instance")
	}
	svc.mu.Lock()
	svc.observeInstanceLocked(host, "inst-A", now)
	svc.mu.Unlock()
	if !svc.QueueControl(host, "uninstall", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()) {
		t.Fatal("control not bound to active instance")
	}
	if c := svc.controlForLocked(host, "inst-other", now.Unix()); c != nil {
		t.Fatalf("control leaked to another instance: %+v", c)
	}
	if c := svc.controlForLocked(host, "inst-A", now.Unix()); c == nil || c.ID != "ctl-1" || c.Action != "uninstall" || c.InstanceID != "inst-A" {
		t.Fatalf("control for instance A missing: %+v", c)
	}

	// 同一主机重新安装（实例 B 上报）：绑定旧实例的指令必须失效并清除。
	svc.mu.Lock()
	svc.observeInstanceLocked(host, "inst-B", now.Add(5*time.Second))
	svc.mu.Unlock()
	if _, _, _, ok := svc.PendingControl(host); ok {
		t.Fatal("stale control retained after agent instance changed")
	}

	// 新指令只作用于当前实例 B；随后同主机新指令覆盖旧指令。
	now = now.Add(10 * time.Second)
	if !svc.QueueControl(host, "stop", "ctl-2", now.Unix(), now.Add(time.Minute).Unix()) {
		t.Fatal("control for new instance rejected")
	}
	if c := svc.controlForLocked(host, "inst-A", now.Unix()); c != nil {
		t.Fatalf("stale instance A received new control: %+v", c)
	}
	if c := svc.controlForLocked(host, "inst-B", now.Unix()); c == nil || c.ID != "ctl-2" {
		t.Fatalf("instance B did not receive control: %+v", c)
	}
	if !svc.QueueControl(host, "uninstall", "ctl-3", now.Unix(), now.Add(time.Minute).Unix()) {
		t.Fatal("superseding control rejected")
	}
	if action, id, _, ok := svc.PendingControl(host); !ok || action != "uninstall" || id != "ctl-3" {
		t.Fatalf("latest control did not supersede older: %s/%s/%v", action, id, ok)
	}

	// 有效期届满：不再下发、待执行清理、过期指令拒绝入队。
	now = now.Add(2 * time.Minute)
	if c := svc.controlForLocked(host, "inst-B", now.Unix()); c != nil {
		t.Fatalf("expired control delivered: %+v", c)
	}
	if _, _, _, ok := svc.PendingControl(host); ok {
		t.Fatal("expired control retained")
	}
	if svc.QueueControl(host, "stop", "ctl-4", now.Unix(), now.Unix()) {
		t.Fatal("already-expired control accepted")
	}

	// 实例长时间未上报（超过活跃窗口）后不再接收控制指令。
	now = now.Add(agentInstanceActiveWindow + time.Second)
	if svc.QueueControl(host, "stop", "ctl-5", now.Unix(), now.Add(time.Minute).Unix()) {
		t.Fatal("control accepted for inactive instance")
	}
}

// 拒单返回产品级原因，并可构造显式失败回执（ok=false）避免控制台只能显示过期未确认。
func TestQueueControlRejectionProducesProductReasonAndResult(t *testing.T) {
	now := time.Unix(1_800_000_000, 0).UTC()
	svc := NewAgentServer(AgentServerOptions{Now: func() time.Time { return now }})
	host := "10.0.0.5"

	if ok, reason := svc.QueueControlWithReason("", "stop", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()); ok || reason != "控制指令参数无效" {
		t.Fatalf("invalid host rejected = %v, %q", ok, reason)
	}
	if ok, reason := svc.QueueControlWithReason(host, "reboot", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()); ok || reason != "控制指令参数无效" {
		t.Fatalf("invalid action = %v, %q", ok, reason)
	}
	if ok, reason := svc.QueueControlWithReason(host, "stop", "ctl-1", now.Unix(), now.Unix()); ok || reason != "控制指令已过期" {
		t.Fatalf("expired control = %v, %q", ok, reason)
	}
	if ok, reason := svc.QueueControlWithReason(host, "stop", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()); ok || reason != "目标主机没有在线的 Agent 实例" {
		t.Fatalf("no active instance = %v, %q", ok, reason)
	}
	svc.mu.Lock()
	svc.observeInstanceLocked(host, "inst-A", now)
	svc.mu.Unlock()
	now = now.Add(agentInstanceActiveWindow + time.Second)
	if ok, reason := svc.QueueControlWithReason(host, "stop", "ctl-1", now.Unix(), now.Add(time.Minute).Unix()); ok || reason != "目标主机的 Agent 未在线" {
		t.Fatalf("inactive instance = %v, %q", ok, reason)
	}

	msg := ControlRejectionMessage(&nodev1.AgentControlRequest{HostIp: host, Action: "uninstall",
		ControlId: "ctl-reject"}, "目标主机没有在线的 Agent 实例", now)
	cr := msg.GetAgentControlResult()
	if cr == nil || cr.GetOk() || cr.GetError() != "目标主机没有在线的 Agent 实例" ||
		cr.GetControlId() != "ctl-reject" || cr.GetAction() != "uninstall" || cr.GetHostIp() != host {
		t.Fatalf("unexpected rejection result: %+v", cr)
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
	conn, err := grpc.NewClient(lis.Addr().String(),
		grpc.WithTransportCredentials(credentials.NewTLS(clientTLS)))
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
