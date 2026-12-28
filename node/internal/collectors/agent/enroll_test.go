package agent

import (
	"context"
	"crypto/ecdsa"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"

	nodev1 "cma/node/internal/pb/nodev1"
)

type fakeEnrollServer struct {
	nodev1.UnimplementedAgentServiceServer
	mu      sync.Mutex
	calls   int
	caCert  *x509.Certificate
	caKey   *ecdsa.PrivateKey
	caPEM   []byte
	token   string
	issueCN string
}

func (f *fakeEnrollServer) Enroll(_ context.Context, req *nodev1.AgentEnrollRequest) (*nodev1.AgentEnrollResponse, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls++
	if req.GetToken() != f.token {
		return &nodev1.AgentEnrollResponse{RequestId: req.GetRequestId(), Ok: false,
			Error: "安装令牌无效、已过期或已用完"}, nil
	}
	block, _ := pem.Decode([]byte(req.GetCsrPem()))
	if block == nil {
		return &nodev1.AgentEnrollResponse{RequestId: req.GetRequestId(), Ok: false, Error: "bad csr"}, nil
	}
	csr, err := x509.ParseCertificateRequest(block.Bytes)
	if err != nil {
		return &nodev1.AgentEnrollResponse{RequestId: req.GetRequestId(), Ok: false, Error: "bad csr"}, nil
	}
	cn := f.issueCN
	if cn == "" {
		cn = "agent:" + req.GetHostIp()
	}
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()),
		Subject:      pkix.Name{CommonName: cn},
		NotBefore:    time.Now().Add(-time.Minute),
		NotAfter:     time.Now().Add(365 * 24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, f.caCert, csr.PublicKey, f.caKey)
	if err != nil {
		return nil, err
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	return &nodev1.AgentEnrollResponse{
		RequestId:        req.GetRequestId(),
		Ok:               true,
		CertificatePem:   string(certPEM),
		CaCertificatePem: string(f.caPEM),
		ExpiresAt:        time.Now().Add(24 * time.Hour).Unix(),
	}, nil
}

func TestEnsureCertificateEnrollsAndSkipsWhenValid(t *testing.T) {
	ca, caKey, caPEM := makeTestCA(t)
	serverCert := makeSignedCert(t, ca, caKey, "127.0.0.1", time.Now().Add(-time.Hour), time.Now().Add(time.Hour), true)
	lis, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := grpc.NewServer(grpc.Creds(credentials.NewTLS(&tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{serverCert},
	})))
	fake := &fakeEnrollServer{caCert: ca, caKey: caKey, caPEM: caPEM, token: "valid-token"}
	nodev1.RegisterAgentServiceServer(srv, fake)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()

	dir := agentTestDir(t)
	caFile := filepath.Join(dir, "ca.crt")
	if err := os.WriteFile(caFile, caPEM, 0o644); err != nil {
		t.Fatal(err)
	}
	cfg := EnrollConfig{
		Addr:     lis.Addr().String(),
		CAFile:   caFile,
		CertFile: filepath.Join(dir, "agent.crt"),
		KeyFile:  filepath.Join(dir, "agent.key"),
		HostIP:   "10.0.0.10",
		Hostname: "host-10",
		Token:    "valid-token",
	}
	if err := EnsureCertificate(context.Background(), cfg); err != nil {
		t.Fatalf("EnsureCertificate: %v", err)
	}
	certPEM, err := os.ReadFile(cfg.CertFile)
	if err != nil {
		t.Fatal(err)
	}
	block, _ := pem.Decode(certPEM)
	if block == nil {
		t.Fatal("invalid certificate PEM")
	}
	cert, err := x509.ParseCertificate(block.Bytes)
	if err != nil {
		t.Fatal(err)
	}
	if cert.Subject.CommonName != "agent:10.0.0.10" {
		t.Fatalf("certificate CN = %q", cert.Subject.CommonName)
	}
	if _, err := os.Stat(cfg.KeyFile); err != nil {
		t.Fatalf("key file missing: %v", err)
	}
	if fake.calls != 1 {
		t.Fatalf("enroll calls = %d, want 1", fake.calls)
	}
	// 已有有效证书：不再发起换证
	if err := EnsureCertificate(context.Background(), cfg); err != nil {
		t.Fatalf("second EnsureCertificate: %v", err)
	}
	if fake.calls != 1 {
		t.Fatalf("enroll calls after reuse = %d, want 1", fake.calls)
	}

	// 无效令牌被拒绝且不写证书
	badCfg := cfg
	badCfg.CertFile = filepath.Join(dir, "bad.crt")
	badCfg.KeyFile = filepath.Join(dir, "bad.key")
	badCfg.Token = "bad-token"
	if err := EnsureCertificate(context.Background(), badCfg); err == nil {
		t.Fatal("expected invalid token rejection")
	}
	if _, err := os.Stat(badCfg.CertFile); !os.IsNotExist(err) {
		t.Fatal("cert file should not be written on failure")
	}
	// 缺少令牌且无有效证书时报错
	noToken := cfg
	noToken.CertFile = filepath.Join(dir, "none.crt")
	noToken.KeyFile = filepath.Join(dir, "none.key")
	noToken.Token = ""
	if err := EnsureCertificate(context.Background(), noToken); err == nil {
		t.Fatal("expected missing token error")
	}
	// 签发 CN 不匹配的证书被拒绝
	fake.mu.Lock()
	fake.issueCN = "agent:10.0.0.99"
	fake.mu.Unlock()
	mismatch := cfg
	mismatch.CertFile = filepath.Join(dir, "mismatch.crt")
	mismatch.KeyFile = filepath.Join(dir, "mismatch.key")
	if err := EnsureCertificate(context.Background(), mismatch); err == nil {
		t.Fatal("expected CN mismatch rejection")
	}
}
