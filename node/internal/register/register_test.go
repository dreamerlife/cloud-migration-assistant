package register

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"encoding/pem"
	"math/big"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// fakeConsole 模拟控制台注册接口：校验令牌，按 CSR 中的公钥签发证书。
type fakeConsole struct {
	token     string
	nodeID    string
	mode      string
	caCert    *x509.Certificate
	caKey     *ecdsa.PrivateKey
	caPEM     []byte
	requests  int
	lastName  string
	lastCsrCN string
}

func newFakeConsole(t *testing.T, token, nodeID string) *fakeConsole {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "fake-ca"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return &fakeConsole{
		token:  token,
		nodeID: nodeID,
		mode:   "collect",
		caCert: cert,
		caKey:  key,
		caPEM:  pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}),
	}
}

func (f *fakeConsole) handler(t *testing.T) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			t.Errorf("method = %s, want POST", r.Method)
		}
		if r.URL.Path != "/api/v1/nodes/register" {
			t.Errorf("path = %s", r.URL.Path)
		}
		var req registerRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			t.Errorf("decode request: %v", err)
		}
		f.requests++
		f.lastName = req.Name

		write := func(code int, message string, data any) {
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(map[string]any{"code": code, "message": message, "data": data})
		}
		if req.Token != f.token {
			write(40001, "注册令牌无效或已过期", nil)
			return
		}
		block, _ := pem.Decode([]byte(req.CsrPem))
		if block == nil || block.Type != "CERTIFICATE REQUEST" {
			write(40001, "证书签名请求格式非法", nil)
			return
		}
		csr, err := x509.ParseCertificateRequest(block.Bytes)
		if err != nil || csr.CheckSignature() != nil {
			write(40001, "证书签名请求签名无效", nil)
			return
		}
		f.lastCsrCN = csr.Subject.CommonName

		notAfter := time.Now().Add(365 * 24 * time.Hour)
		der, err := x509.CreateCertificate(rand.Reader, &x509.Certificate{
			SerialNumber: big.NewInt(2),
			Subject:      pkix.Name{CommonName: f.nodeID},
			NotBefore:    time.Now().Add(-5 * time.Minute),
			NotAfter:     notAfter,
			KeyUsage:     x509.KeyUsageDigitalSignature,
			ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
		}, f.caCert, csr.PublicKey, f.caKey)
		if err != nil {
			write(50001, "证书签发失败", nil)
			return
		}
		certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
		write(0, "ok", map[string]any{
			"nodeId":           f.nodeID,
			"mode":             f.mode,
			"certificatePem":   string(certPEM),
			"caCertificatePem": string(f.caPEM),
			"expiresAt":        notAfter.UTC().Format(time.RFC3339),
		})
	}
}

func TestRegisterWritesMaterialAndConfig(t *testing.T) {
	console := newFakeConsole(t, "good-token", "6f1c1a52-0f2a-4c1e-9a0a-2b3c4d5e6f70")
	srv := httptest.NewServer(console.handler(t))
	defer srv.Close()

	dir := t.TempDir()
	dataDir := filepath.Join(dir, "data")
	configPath := filepath.Join(dir, "etc", "node.yaml")

	result, err := Run(context.Background(), Options{
		Console:              srv.URL,
		Token:                "good-token",
		Name:                 "web-01",
		ConfigPath:           configPath,
		DataDir:              dataDir,
		AgentAdvertiseAddr:   "10.0.0.9:8443",
		AgentInstallInsecure: true,
		Proxy:                "http://proxy.internal:3128",
		// 代理只验证写入配置，不参与本次请求（httptest 服务不在该代理后面）。
		HTTPClient: srv.Client(),
	})
	if err != nil {
		t.Fatal(err)
	}
	if result.NodeID != console.nodeID || result.Mode != "collect" {
		t.Fatalf("unexpected result: %+v", result)
	}
	if !result.ExpiresAt.After(time.Now()) {
		t.Fatalf("expiresAt = %s, want future", result.ExpiresAt)
	}

	// 证书、私钥与 CA 落盘，且私钥权限收紧。
	for _, path := range []string{result.CertFile, result.KeyFile, result.CAFile} {
		if _, err := os.Stat(path); err != nil {
			t.Fatalf("expected %s to exist: %v", path, err)
		}
	}
	info, err := os.Stat(result.KeyFile)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("key perm = %v, want 0600", info.Mode().Perm())
	}

	// 签发的证书 CN 为控制台分配的节点标识，与本地私钥配对。
	certPEM, err := os.ReadFile(result.CertFile)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(pemBlock(t, certPEM))
	if err != nil {
		t.Fatal(err)
	}
	if cert.Subject.CommonName != console.nodeID {
		t.Fatalf("certificate CN = %q, want %q", cert.Subject.CommonName, console.nodeID)
	}
	if console.lastCsrCN != "web-01" {
		t.Fatalf("csr CN = %q, want node name", console.lastCsrCN)
	}

	config, err := os.ReadFile(configPath)
	if err != nil {
		t.Fatal(err)
	}
	text := string(config)
	for _, want := range []string{
		"node_id: " + console.nodeID,
		"cert: " + result.CertFile,
		"key: " + result.KeyFile,
		"ca: " + result.CAFile,
		"data_dir: " + dataDir,
		"https_proxy: http://proxy.internal:3128",
		"ssh_known_hosts: " + filepath.Join(dir, "etc", "known_hosts"),
		"agent_listen: :8443",
		"agent_install_console: " + srv.URL,
		"agent_install_insecure: true",
		"agent_advertise_addr: 10.0.0.9:8443",
	} {
		if !strings.Contains(text, want) {
			t.Fatalf("config missing %q:\n%s", want, text)
		}
	}
	if info, err := os.Stat(filepath.Join(dir, "etc", "known_hosts")); err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("known_hosts not initialized: %v", err)
	}
	// 控制台地址写入 gRPC 握手地址（host:port），不含 scheme。
	if !strings.Contains(text, "console: "+strings.TrimPrefix(srv.URL, "http://")) {
		t.Fatalf("config console address unexpected:\n%s", text)
	}
}

func TestRegisterRejectsInvalidToken(t *testing.T) {
	console := newFakeConsole(t, "good-token", "6f1c1a52-0f2a-4c1e-9a0a-2b3c4d5e6f70")
	srv := httptest.NewServer(console.handler(t))
	defer srv.Close()

	dir := t.TempDir()
	_, err := Run(context.Background(), Options{
		Console:            srv.URL,
		Token:              "wrong-token",
		AgentAdvertiseAddr: "agent.example.com:8443",
		Name:               "web-01",
		ConfigPath:         filepath.Join(dir, "node.yaml"),
		DataDir:            filepath.Join(dir, "data"),
	})
	if err == nil {
		t.Fatal("expected error for invalid token")
	}
	if !strings.Contains(err.Error(), "40001") {
		t.Fatalf("error = %v, want business code 40001", err)
	}
	// 失败时不得留下任何证书或配置文件。
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("directory not empty after failed registration: %v", entries)
	}
}

func TestRegisterValidation(t *testing.T) {
	cases := []struct {
		name string
		opts Options
	}{
		{"missing console", Options{Token: "t", Name: "n"}},
		{"missing token", Options{Console: "console:443", Name: "n"}},
		{"missing name", Options{Console: "console:443", Token: "t"}},
		{"name too long", Options{Console: "console:443", Token: "t", Name: strings.Repeat("x", 65)}},
		{"advertise missing port", Options{Console: "console:443", Token: "t", Name: "n", AgentAdvertiseAddr: "10.0.0.9"}},
		{"advertise port zero", Options{Console: "console:443", Token: "t", Name: "n", AgentAdvertiseAddr: "10.0.0.9:0"}},
		{"advertise port out of range", Options{Console: "console:443", Token: "t", Name: "n", AgentAdvertiseAddr: "10.0.0.9:65536"}},
		{"advertise scheme", Options{Console: "console:443", Token: "t", Name: "n", AgentAdvertiseAddr: "https://10.0.0.9:8443"}},
		{"advertise newline injection", Options{Console: "console:443", Token: "t", Name: "n", AgentAdvertiseAddr: "10.0.0.9:8443\nhttps_proxy: http://evil"}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := Run(context.Background(), tc.opts); err == nil {
				t.Fatal("expected validation error")
			}
		})
	}
}

func TestRegistrationAddressPrecedence(t *testing.T) {
	t.Setenv("CMA_NODE_AGENT_ADVERTISE_ADDR", "node.lan:8443")
	if got := (Options{Mode: "collect"}).normalized().AgentAdvertiseAddr; got != "node.lan:8443" {
		t.Fatal(got)
	}
	if got := (Options{AgentAdvertiseAddr: "vip.lan:443"}).normalized().AgentAdvertiseAddr; got != "vip.lan:443" {
		t.Fatal(got)
	}
	if got := (Options{Mode: "migrate"}).normalized().AgentAdvertiseAddr; got != "" {
		t.Fatal(got)
	}
}

func TestMigrationNodeOmitsAgentConfig(t *testing.T) {
	config := renderConfig("node-1", "console:443", "node.crt", "node.key", "ca.crt",
		Options{Mode: "migrate", AgentAdvertiseAddr: "10.0.0.9:8443", AgentInstallInsecure: true})
	if strings.Contains(config, "agent_") {
		t.Fatalf("migration config contains agent settings: %s", config)
	}
}

// TestRegisterAppliesDefaults 未显式指定时补齐配置路径与数据目录，
// 且 GRPCAddr 覆盖由 Console 推导的握手地址。
func TestRegisterAppliesDefaults(t *testing.T) {
	opts := Options{}.normalized()
	if opts.ConfigPath != "/etc/cma/node.yaml" || opts.DataDir != "/var/lib/cma" {
		t.Fatalf("defaults not applied: %+v", opts)
	}
	explicit := Options{ConfigPath: "/tmp/node.yaml", DataDir: "/tmp/data"}.normalized()
	if explicit.ConfigPath != "/tmp/node.yaml" || explicit.DataDir != "/tmp/data" {
		t.Fatalf("explicit values must win: %+v", explicit)
	}

	console := newFakeConsole(t, "good-token", "6f1c1a52-0f2a-4c1e-9a0a-2b3c4d5e6f70")
	srv := httptest.NewServer(console.handler(t))
	defer srv.Close()

	dir := t.TempDir()
	configPath := filepath.Join(dir, "node.yaml")
	knownHosts := filepath.Join(dir, "known_hosts")
	if err := os.WriteFile(knownHosts, []byte("# preserve\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	result, err := Run(context.Background(), Options{
		Console:            srv.URL,
		GRPCAddr:           "grpc.example.com:9443",
		Insecure:           true,
		AgentAdvertiseAddr: "agent.internal:8443",
		Token:              "good-token",
		Name:               "web-01",
		ConfigPath:         configPath,
		DataDir:            filepath.Join(dir, "data"),
		HTTPClient:         srv.Client(),
		Warnf:              func(string, ...any) {},
	})
	if err != nil {
		t.Fatal(err)
	}
	config, err := os.ReadFile(configPath)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(config), "console: grpc.example.com:9443") {
		t.Fatalf("grpc address override missing:\n%s", config)
	}
	if !strings.Contains(string(config), "agent_install_console: "+srv.URL+"\n") || strings.Contains(string(config), "agent_install_insecure: true") {
		t.Fatalf("wrong install origin or inherited registration bypass: %s", config)
	}
	if content, err := os.ReadFile(knownHosts); err != nil || string(content) != "# preserve\n" {
		t.Fatal("existing known_hosts was overwritten")
	}
	_ = result
}

// TestRegisterWarnsOnPlainHTTP 明文 HTTP 提交令牌时必须告警。
func TestRegisterWarnsOnPlainHTTP(t *testing.T) {
	console := newFakeConsole(t, "good-token", "6f1c1a52-0f2a-4c1e-9a0a-2b3c4d5e6f70")
	srv := httptest.NewServer(console.handler(t))
	defer srv.Close()

	dir := t.TempDir()
	var warnings []string
	if _, err := Run(context.Background(), Options{
		AgentAdvertiseAddr: "agent.example.com:8443",
		Console:            srv.URL,
		Token:              "good-token",
		Name:               "web-01",
		ConfigPath:         filepath.Join(dir, "node.yaml"),
		DataDir:            filepath.Join(dir, "data"),
		HTTPClient:         srv.Client(),
		Warnf:              func(format string, args ...any) { warnings = append(warnings, format) },
	}); err != nil {
		t.Fatal(err)
	}
	if len(warnings) == 0 {
		t.Fatal("expected warning for plaintext http registration")
	}
}

func TestConsoleEndpoint(t *testing.T) {
	cases := []struct {
		in       string
		endpoint string
		addr     string
		wantErr  bool
	}{
		{"console.example.com", "https://console.example.com/api/v1/nodes/register", "console.example.com:443", false},
		{"console.example.com:8443", "https://console.example.com:8443/api/v1/nodes/register", "console.example.com:8443", false},
		{"https://console.example.com", "https://console.example.com/api/v1/nodes/register", "console.example.com:443", false},
		{"http://console.example.com", "http://console.example.com/api/v1/nodes/register", "console.example.com:80", false},
		{"ftp://console.example.com", "", "", true},
		{"https://", "", "", true},
	}
	for _, tc := range cases {
		t.Run(tc.in, func(t *testing.T) {
			endpoint, addr, err := consoleEndpoint(tc.in)
			if tc.wantErr {
				if err == nil {
					t.Fatal("expected error")
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if endpoint != tc.endpoint || addr != tc.addr {
				t.Fatalf("endpoint = %q addr = %q, want %q / %q", endpoint, addr, tc.endpoint, tc.addr)
			}
		})
	}
}

func TestNewHTTPClientValidation(t *testing.T) {
	if _, err := newHTTPClient(Options{Proxy: "socks5://127.0.0.1:1080"}); err == nil {
		t.Fatal("expected error for unsupported proxy scheme")
	}
	if _, err := newHTTPClient(Options{Proxy: "://bad"}); err == nil {
		t.Fatal("expected error for malformed proxy url")
	}
	if _, err := newHTTPClient(Options{BootstrapCA: filepath.Join(t.TempDir(), "missing.pem")}); err == nil {
		t.Fatal("expected error for missing bootstrap ca")
	}
	bad := filepath.Join(t.TempDir(), "bad.pem")
	if err := os.WriteFile(bad, []byte("not a certificate"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := newHTTPClient(Options{BootstrapCA: bad}); err == nil {
		t.Fatal("expected error for invalid bootstrap ca")
	}
	if _, err := newHTTPClient(Options{}); err != nil {
		t.Fatalf("default client: %v", err)
	}
}

func pemBlock(t *testing.T, data []byte) []byte {
	t.Helper()
	block, _ := pem.Decode(data)
	if block == nil {
		t.Fatal("no pem block")
	}
	return block.Bytes
}
