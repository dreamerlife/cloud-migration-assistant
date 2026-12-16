package session

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// TestHeartbeatCarriesNoSequence 心跳不带序号：控制台不入账本、不回复 Ack，
// 序号空间留给断连续传的业务上报（T1-09 决定）。
func TestHeartbeatCarriesNoSequence(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 1}
	addr := startGRPCServer(t, pki, svc)
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", fastOptions())
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	waitFor(t, 5*time.Second, func() bool { return svc.heartbeat.Load() >= 3 }, "3 heartbeats")
	if svc.acks.Load() != 0 || svc.uploads.Load() != 0 {
		t.Fatalf("heartbeat must not be acked or counted as upload: acks=%d uploads=%d",
			svc.acks.Load(), svc.uploads.Load())
	}
	if svc.lastSeq() != 0 {
		t.Fatalf("max seq = %d, want 0", svc.lastSeq())
	}
}

// TestUploadSequenceSurvivesReconnect 上报序号必须跨连接单调递增：
// 控制台按 (node_id, seq) 记账，重连后序号归零会被判为重复而静默丢弃。
func TestUploadSequenceSurvivesReconnect(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, dropAfterWelcome: 1}
	addr := startGRPCServer(t, pki, svc)
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", fastOptions())
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	waitFor(t, 5*time.Second, func() bool { return s.ReadyCount() >= 2 }, "reconnect after drop")
	waitFor(t, 3*time.Second, func() bool { return svc.heartbeat.Load() >= 1 }, "heartbeat on second connection")

	seqs := make([]uint64, 0, 3)
	for i := 0; i < 3; i++ {
		seq := s.NextSeq()
		if err := s.Send(seq, &nodev1.NodeMessage{
			Body: &nodev1.NodeMessage_TaskEvent{TaskEvent: &nodev1.TaskEvent{TaskId: "t-1"}},
		}); err != nil {
			t.Fatalf("send upload %d: %v", i, err)
		}
		seqs = append(seqs, seq)
	}
	for i := 1; i < len(seqs); i++ {
		if seqs[i] <= seqs[i-1] {
			t.Fatalf("sequence not monotonic: %v", seqs)
		}
	}
	waitFor(t, 3*time.Second, func() bool { return s.LastAckedSeq() >= seqs[len(seqs)-1] }, "ack for last upload")
}

// TestSendRejectsInvalidMessages 握手、心跳与续签请求不得携带序号；未连接时发送应报错。
func TestSendRejectsInvalidMessages(t *testing.T) {
	pki := newTestPKI(t)
	s := New(clientConfig(pki, "127.0.0.1:1", ""), "collect")
	taskEvent := &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_TaskEvent{TaskEvent: &nodev1.TaskEvent{TaskId: "t-1"}},
	}

	if err := s.Send(1, nil); err == nil {
		t.Fatal("expected error for nil message")
	}
	if err := s.Send(0, taskEvent); err == nil {
		t.Fatal("expected error for zero sequence number")
	}
	if err := s.Send(1, &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{NodeId: "node-1"}},
	}); err == nil {
		t.Fatal("expected error for hello carrying sequence")
	}
	if err := s.Send(1, &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_Heartbeat{Heartbeat: &nodev1.Heartbeat{}},
	}); err == nil {
		t.Fatal("expected error for heartbeat carrying sequence")
	}
	if err := s.Send(1, &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_CertRenewRequest{CertRenewRequest: &nodev1.CertRenewRequest{CsrPem: "x"}},
	}); err == nil {
		t.Fatal("expected error for renewal request carrying sequence")
	}
	if err := s.Send(1, taskEvent); err == nil {
		t.Fatal("expected not-connected error")
	}
	// 校验失败的调用不得消耗序号。
	if got := s.NextSeq(); got != 1 {
		t.Fatalf("NextSeq = %d, want 1 (rejected sends must not consume sequence numbers)", got)
	}
}

// TestMemorySeqMonotonic 进程内序号分配器跨调用单调递增。
func TestMemorySeqMonotonic(t *testing.T) {
	seq := NewMemorySeq()
	var prev uint64
	for i := 0; i < 100; i++ {
		got := seq.Next()
		if got <= prev {
			t.Fatalf("seq %d = %d, want > %d", i, got, prev)
		}
		prev = got
	}
}

// TestCertRenewalWritesAndReconnects 证书进入续签窗口时，节点在流内提交 CSR，
// 收到新证书后写盘并立即重连，新连接使用新证书。
func TestCertRenewalWritesAndReconnects(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, pki: pki, renewCN: "node-1"}
	addr := startGRPCServer(t, pki, svc)

	// 独立的证书与私钥文件，便于断言续签后内容确实被替换。
	dir := t.TempDir()
	certFile := filepath.Join(dir, "node.crt")
	keyFile := filepath.Join(dir, "node.key")
	caFile := filepath.Join(dir, "ca.crt")
	copyFile(t, pki.clientCertFile, certFile)
	copyFile(t, pki.clientKeyFile, keyFile)
	copyFile(t, pki.caFile, caFile)
	before, err := os.ReadFile(certFile)
	if err != nil {
		t.Fatal(err)
	}

	renewed := make(chan time.Time, 1)
	opts := fastOptions()
	opts.DisableCertRenewal = false
	opts.OnCertRenewed = func(expiresAt time.Time) { renewed <- expiresAt }
	s := NewWithOptions(configWithFiles(pki, addr, certFile, keyFile, caFile), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	select {
	case expiresAt := <-renewed:
		if !expiresAt.After(time.Now()) {
			t.Fatalf("renewed expiry = %s, want future", expiresAt)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("certificate was not renewed")
	}

	after, err := os.ReadFile(certFile)
	if err != nil {
		t.Fatal(err)
	}
	if string(after) == string(before) {
		t.Fatal("certificate file was not replaced")
	}
	// 续签后立即重连：新连接用新证书完成握手。
	waitFor(t, 10*time.Second, func() bool { return s.ReadyCount() >= 2 }, "reconnect with renewed certificate")
	if svc.renewReqs.Load() < 1 {
		t.Fatalf("renew requests = %d, want >= 1", svc.renewReqs.Load())
	}
}

// TestCertRenewalFailureKeepsConnection 续签失败时节点保持连接并继续用旧证书，
// 不改动磁盘上的证书文件。
func TestCertRenewalFailureKeepsConnection(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30, pki: pki, renewFail: true}
	addr := startGRPCServer(t, pki, svc)

	dir := t.TempDir()
	certFile := filepath.Join(dir, "node.crt")
	keyFile := filepath.Join(dir, "node.key")
	caFile := filepath.Join(dir, "ca.crt")
	copyFile(t, pki.clientCertFile, certFile)
	copyFile(t, pki.clientKeyFile, keyFile)
	copyFile(t, pki.caFile, caFile)
	before, err := os.ReadFile(certFile)
	if err != nil {
		t.Fatal(err)
	}

	opts := fastOptions()
	opts.DisableCertRenewal = false
	opts.MaxBackoff = 20 * time.Millisecond
	s := NewWithOptions(configWithFiles(pki, addr, certFile, keyFile, caFile), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()

	waitFor(t, 10*time.Second, func() bool { return svc.renewReqs.Load() >= 2 }, "repeated renew attempts")
	after, err := os.ReadFile(certFile)
	if err != nil {
		t.Fatal(err)
	}
	if string(after) != string(before) {
		t.Fatal("certificate file must stay unchanged when renewal fails")
	}
}

func TestShouldRenew(t *testing.T) {
	now := time.Date(2026, 12, 16, 0, 0, 0, 0, time.UTC)
	cases := []struct {
		name      string
		expiresAt time.Time
		want      bool
	}{
		{"far future", now.Add(300 * 24 * time.Hour), false},
		{"exactly 30 days", now.Add(30 * 24 * time.Hour), true},
		{"inside window", now.Add(29 * 24 * time.Hour), true},
		{"already expired", now.Add(-time.Hour), true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := shouldRenew(tc.expiresAt, now); got != tc.want {
				t.Fatalf("shouldRenew = %v, want %v", got, tc.want)
			}
		})
	}
}

func TestCertificateExpiryErrors(t *testing.T) {
	if _, err := certificateExpiry(filepath.Join(t.TempDir(), "missing.crt")); err == nil {
		t.Fatal("expected error for missing certificate")
	}
	bad := filepath.Join(t.TempDir(), "bad.crt")
	if err := os.WriteFile(bad, []byte("not a certificate"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := certificateExpiry(bad); err == nil {
		t.Fatal("expected error for malformed certificate")
	}
}

func TestApplyRenewalRejectsBadResponses(t *testing.T) {
	pki := newTestPKI(t)
	dir := t.TempDir()
	certFile := filepath.Join(dir, "node.crt")
	keyFile := filepath.Join(dir, "node.key")
	copyFile(t, pki.clientCertFile, certFile)
	copyFile(t, pki.clientKeyFile, keyFile)
	target := renewTarget{certFile: certFile, keyFile: keyFile}

	key, _, err := newRenewRequest("node-1")
	if err != nil {
		t.Fatal(err)
	}
	if err := applyRenewal(target, key, &nodev1.CertRenewResponse{}); err == nil {
		t.Fatal("expected error for empty certificate")
	}
	// 用另一把密钥签发的证书与本地私钥不配对，必须拒绝写盘。
	otherKey, _, err := newRenewRequest("node-1")
	if err != nil {
		t.Fatal(err)
	}
	certPEM, err := os.ReadFile(pki.clientCertFile)
	if err != nil {
		t.Fatal(err)
	}
	if err := applyRenewal(target, otherKey, &nodev1.CertRenewResponse{
		CertificatePem: string(certPEM),
	}); err == nil {
		t.Fatal("expected mismatch error")
	}
	if err := applyRenewal(target, key, &nodev1.CertRenewResponse{
		CertificatePem:   string(certPEM),
		CaCertificatePem: "not a ca",
	}); err == nil {
		t.Fatal("expected error for malformed ca chain")
	}
	// 证书由无关 CA 签发时必须拒绝。
	otherPKI := newTestPKI(t)
	otherCAPEM, err := os.ReadFile(otherPKI.caFile)
	if err != nil {
		t.Fatal(err)
	}
	if err := applyRenewal(target, key, &nodev1.CertRenewResponse{
		CertificatePem:   string(certPEM),
		CaCertificatePem: string(otherCAPEM),
	}); err == nil {
		t.Fatal("expected error for certificate not signed by returned ca")
	}
}
