package agent

import (
	"context"
	"crypto/ecdsa"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"

	"cma/node/internal/certkit"
	nodev1 "cma/node/internal/pb/nodev1"
)

// EnrollConfig Agent 安装令牌换证参数（T3-03）。
type EnrollConfig struct {
	Addr     string
	CAFile   string
	CertFile string
	KeyFile  string
	HostIP   string
	Hostname string
	Token    string
	Now      func() time.Time
	// DialFn 测试注入的 gRPC 拨号实现；为空时使用 TLS 拨号。
	DialFn func(ctx context.Context, tlsConfig *tls.Config, addr string) (*grpc.ClientConn, error)
}

// ChainOnlyVerify 按 CA 池校验证书链，不校验主机名与 EKU（节点证书 CN=node_id、无 SAN，EKU 为 clientAuth）。
func ChainOnlyVerify(pool *x509.CertPool, now func() time.Time) func(rawCerts [][]byte, _ [][]*x509.Certificate) error {
	if now == nil {
		now = time.Now
	}
	return func(rawCerts [][]byte, _ [][]*x509.Certificate) error {
		if len(rawCerts) == 0 {
			return errors.New("empty certificate chain")
		}
		certs := make([]*x509.Certificate, 0, len(rawCerts))
		for _, raw := range rawCerts {
			cert, err := x509.ParseCertificate(raw)
			if err != nil {
				return fmt.Errorf("parse certificate: %w", err)
			}
			certs = append(certs, cert)
		}
		intermediates := x509.NewCertPool()
		for _, cert := range certs[1:] {
			intermediates.AddCert(cert)
		}
		if _, err := certs[0].Verify(x509.VerifyOptions{
			Roots:         pool,
			Intermediates: intermediates,
			KeyUsages:     []x509.ExtKeyUsage{x509.ExtKeyUsageAny},
			CurrentTime:   now(),
		}); err != nil {
			return fmt.Errorf("verify certificate chain: %w", err)
		}
		return nil
	}
}

// EnsureCertificate 确保 Agent 持有有效的客户端证书（T3-03）：
// 已有证书且 7 天内不过期则直接返回；否则本地生成 EC P-256 密钥与 CSR（CN = agent:<host_ip>），
// 向采集节点 AgentService.Enroll 提交安装令牌换取证书，校验签发结果与密钥配对后原子写盘。
func EnsureCertificate(ctx context.Context, cfg EnrollConfig) error {
	if cfg.Now == nil {
		cfg.Now = time.Now
	}
	now := cfg.Now()
	if certPEM, err := os.ReadFile(cfg.CertFile); err == nil {
		if keyPEM, err := os.ReadFile(cfg.KeyFile); err == nil {
			if _, err := tls.X509KeyPair(certPEM, keyPEM); err == nil {
				if cert, err := certkit.ParseCertificate(certPEM); err == nil &&
					cert.NotAfter.After(now.Add(7*24*time.Hour)) {
					return nil
				}
			}
		}
	}
	if cfg.Addr == "" || cfg.CAFile == "" || cfg.CertFile == "" || cfg.KeyFile == "" {
		return errors.New("agent: enroll requires collector address, ca, cert and key files")
	}
	token := strings.TrimSpace(cfg.Token)
	if token == "" {
		return errors.New("agent: install token is required to enroll certificate")
	}
	hostIP := strings.TrimSpace(cfg.HostIP)
	if hostIP == "" {
		return errors.New("agent: host ip is required to enroll certificate")
	}
	caPEM, err := os.ReadFile(cfg.CAFile)
	if err != nil {
		return fmt.Errorf("read ca: %w", err)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(caPEM) {
		return errors.New("agent: ca file contains no valid certificate")
	}

	key, err := certkit.GenerateKey()
	if err != nil {
		return err
	}
	csrPEM, err := certkit.CreateCSR(key, "agent:"+hostIP)
	if err != nil {
		return err
	}
	tlsCfg := &tls.Config{
		MinVersion:            tls.VersionTLS12,
		RootCAs:               pool,
		InsecureSkipVerify:    true,
		VerifyPeerCertificate: ChainOnlyVerify(pool, cfg.Now),
	}
	var conn *grpc.ClientConn
	if cfg.DialFn != nil {
		conn, err = cfg.DialFn(ctx, tlsCfg, cfg.Addr)
	} else {
		conn, err = grpc.NewClient(cfg.Addr, grpc.WithTransportCredentials(credentials.NewTLS(tlsCfg)))
	}
	if err != nil {
		return fmt.Errorf("dial collector: %w", err)
	}
	defer func() { _ = conn.Close() }()

	callCtx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	resp, err := nodev1.NewAgentServiceClient(conn).Enroll(callCtx, &nodev1.AgentEnrollRequest{
		Token:    token,
		CsrPem:   csrPEM,
		HostIp:   hostIP,
		Hostname: cfg.Hostname,
	})
	if err != nil {
		return fmt.Errorf("enroll rpc: %w", err)
	}
	if !resp.GetOk() {
		return fmt.Errorf("enroll rejected: %s", resp.GetError())
	}
	certPEM := []byte(resp.GetCertificatePem())
	if len(certPEM) == 0 {
		return errors.New("enroll response missing certificate")
	}
	cert, err := certkit.ParseCertificate(certPEM)
	if err != nil {
		return fmt.Errorf("parse issued certificate: %w", err)
	}
	verifyPool := pool
	if respCA := resp.GetCaCertificatePem(); respCA != "" {
		if p := x509.NewCertPool(); p.AppendCertsFromPEM([]byte(respCA)) {
			verifyPool = p
		}
	}
	if _, err := cert.Verify(x509.VerifyOptions{
		Roots:       verifyPool,
		KeyUsages:   []x509.ExtKeyUsage{x509.ExtKeyUsageAny},
		CurrentTime: cfg.Now(),
	}); err != nil {
		return fmt.Errorf("verify issued certificate: %w", err)
	}
	if cert.Subject.CommonName != "agent:"+hostIP {
		return fmt.Errorf("unexpected certificate common name %q", cert.Subject.CommonName)
	}
	pub, ok := cert.PublicKey.(*ecdsa.PublicKey)
	if !ok || pub.X.Cmp(key.PublicKey.X) != 0 || pub.Y.Cmp(key.PublicKey.Y) != 0 {
		return errors.New("issued certificate does not match private key")
	}
	keyPEM, err := certkit.EncodeKey(key)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(cfg.CertFile), 0o755); err != nil {
		return fmt.Errorf("create cert dir: %w", err)
	}
	if err := os.MkdirAll(filepath.Dir(cfg.KeyFile), 0o700); err != nil {
		return fmt.Errorf("create key dir: %w", err)
	}
	return certkit.WriteKeyPair(cfg.CertFile, cfg.KeyFile, certPEM, keyPEM)
}
