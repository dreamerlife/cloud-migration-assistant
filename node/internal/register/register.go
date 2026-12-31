// Package register 实现节点注册（T1-09，架构 7.3）：节点在本地生成密钥对与 CSR，
// 用控制台签发的注册令牌调用 POST /api/v1/nodes/register 换取 mTLS 证书，
// 再把证书、私钥、CA 与节点配置写入本地。私钥始终不离开节点。
package register

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"cma/node/internal/certkit"
	"cma/node/internal/config"
)

// DefaultTimeout 注册请求超时。
const DefaultTimeout = 30 * time.Second

// Options 注册参数。
type Options struct {
	// Console 控制台地址，接受 host、host:port 或 https://host[:port]。
	Console string
	// GRPCAddr 写入配置的 gRPC 握手地址（host:port）；为空时由 Console 推导。
	// 控制台 REST 与 gRPC 端口不同的部署（如本地 8080 / 9090）须显式指定。
	GRPCAddr string
	// Token 控制台生成的注册令牌（24 小时有效、单次使用）。
	Token string
	// Name 节点名称，最长 64 字符。
	Name string
	// Mode 用于注册前准备；最终模式以控制台签发结果为准。
	Mode string
	// AgentAdvertiseAddr 供 Agent 接入的可达地址 host:port。
	AgentAdvertiseAddr string
	// AgentInstallInsecure 仅用于 Linux Agent 下载，独立于节点注册校验。
	AgentInstallInsecure bool
	// ConfigPath 节点配置文件路径（默认 /etc/cma/node.yaml）。
	ConfigPath string
	// DataDir 证书与数据目录（默认 /var/lib/cma）。
	DataDir string
	// Proxy 出网 HTTP CONNECT 代理；为空时回退读取 HTTPS_PROXY / https_proxy。
	Proxy string
	// BootstrapCA 校验控制台服务端证书的 CA（PEM 文件路径）；为空时使用系统根证书。
	BootstrapCA string
	// Insecure 跳过控制台服务端证书校验，仅用于自签证书的私有化部署。
	Insecure bool
	// Timeout 请求超时，零值取 DefaultTimeout。
	Timeout time.Duration
	// Warnf 输出告警；为 nil 时使用 log.Printf。
	Warnf func(format string, args ...any)
	// HTTPClient 覆盖默认客户端，仅供测试使用。
	HTTPClient *http.Client
}

// Result 注册结果。
type Result struct {
	AgentAdvertiseAddr string
	NodeID             string
	Mode               string
	CertFile           string
	KeyFile            string
	CAFile             string
	Config             string
	ExpiresAt          time.Time
}

type registerRequest struct {
	Token  string `json:"token"`
	Name   string `json:"name"`
	CsrPem string `json:"csrPem"`
}

type registerResponse struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
	Data    struct {
		NodeID           string `json:"nodeId"`
		Mode             string `json:"mode"`
		CertificatePem   string `json:"certificatePem"`
		CaCertificatePem string `json:"caCertificatePem"`
		ExpiresAt        string `json:"expiresAt"`
	} `json:"data"`
}

// Run 执行注册：生成密钥对与 CSR → 调用控制台注册接口 → 写入证书、私钥、CA 与配置文件。
func Run(ctx context.Context, opts Options) (*Result, error) {
	opts = opts.normalized()
	if err := opts.validate(); err != nil {
		return nil, err
	}
	endpoint, consoleAddr, err := consoleEndpoint(opts.Console)
	if err != nil {
		return nil, err
	}
	if opts.GRPCAddr != "" {
		consoleAddr = opts.GRPCAddr
	}
	if opts.Mode != "migrate" && opts.AgentAdvertiseAddr == "" {
		opts.AgentAdvertiseAddr = config.DetectAgentAddress(ctx, consoleAddr, opts.Proxy)
		if opts.AgentAdvertiseAddr == "" {
			return nil, errors.New("无法确定 Agent 接入地址，请指定 --agent-advertise-addr host:port 后重试")
		}
	}
	if strings.HasPrefix(endpoint, "http://") {
		opts.warn("注册令牌将经明文 HTTP 提交，生产环境应通过 HTTPS 访问控制台")
	}

	key, err := certkit.GenerateKey()
	if err != nil {
		return nil, err
	}
	csr, err := certkit.CreateCSR(key, opts.Name)
	if err != nil {
		return nil, err
	}

	client := opts.HTTPClient
	if client == nil {
		client, err = newHTTPClient(opts)
		if err != nil {
			return nil, err
		}
	}

	body, err := json.Marshal(registerRequest{Token: opts.Token, Name: opts.Name, CsrPem: csr})
	if err != nil {
		return nil, fmt.Errorf("encode register request: %w", err)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return nil, fmt.Errorf("build register request: %w", err)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")

	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("call register endpoint: %w", err)
	}
	defer func() { _ = resp.Body.Close() }()

	payload, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return nil, fmt.Errorf("read register response: %w", err)
	}
	var parsed registerResponse
	if err := json.Unmarshal(payload, &parsed); err != nil {
		return nil, fmt.Errorf("decode register response (http %d): %w", resp.StatusCode, err)
	}
	if parsed.Code != 0 {
		// 令牌无效、已使用或已过期统一返回 40001，控制台不区分具体原因。
		return nil, fmt.Errorf("register rejected (code %d): %s", parsed.Code, parsed.Message)
	}
	if parsed.Data.NodeID == "" || parsed.Data.CertificatePem == "" || parsed.Data.CaCertificatePem == "" {
		return nil, errors.New("register response is missing node id or certificate material")
	}

	expiresAt, err := time.Parse(time.RFC3339, parsed.Data.ExpiresAt)
	if err != nil {
		return nil, fmt.Errorf("parse certificate expiry %q: %w", parsed.Data.ExpiresAt, err)
	}

	if opts.Mode != "" && parsed.Data.Mode != opts.Mode {
		return nil, errors.New("节点模式与注册令牌不匹配，请使用对应模式的注册命令")
	}
	opts.Mode = parsed.Data.Mode
	if opts.Mode != "collect" {
		opts.AgentAdvertiseAddr = ""
	}
	certPEM := []byte(parsed.Data.CertificatePem)
	keyPEM, err := certkit.EncodeKey(key)
	if err != nil {
		return nil, err
	}
	// 控制台按 CSR 中的公钥签发，签发结果必须与本地私钥配对，否则后续握手必然失败。
	if _, err := tls.X509KeyPair(certPEM, keyPEM); err != nil {
		return nil, fmt.Errorf("issued certificate does not match generated key: %w", err)
	}

	if err := os.MkdirAll(opts.DataDir, 0o700); err != nil {
		return nil, fmt.Errorf("create data dir %s: %w", opts.DataDir, err)
	}
	certFile := filepath.Join(opts.DataDir, "node.crt")
	keyFile := filepath.Join(opts.DataDir, "node.key")
	caFile := filepath.Join(opts.DataDir, "ca.crt")
	if err := certkit.WriteFileAtomic(certFile, certPEM, 0o600); err != nil {
		return nil, err
	}
	if err := certkit.WriteFileAtomic(keyFile, keyPEM, 0o600); err != nil {
		return nil, err
	}
	if err := certkit.WriteFileAtomic(caFile, []byte(parsed.Data.CaCertificatePem), 0o600); err != nil {
		return nil, err
	}

	opts.Console = req.URL.Scheme + "://" + req.URL.Host
	content := renderConfig(parsed.Data.NodeID, consoleAddr, certFile, keyFile, caFile, opts)
	if err := writeConfig(opts.ConfigPath, content, opts.Mode); err != nil {
		return nil, err
	}

	return &Result{
		AgentAdvertiseAddr: opts.AgentAdvertiseAddr,
		NodeID:             parsed.Data.NodeID,
		Mode:               parsed.Data.Mode,
		CertFile:           certFile,
		KeyFile:            keyFile,
		CAFile:             caFile,
		Config:             opts.ConfigPath,
		ExpiresAt:          expiresAt,
	}, nil
}

// normalized 返回补齐默认值后的副本。
func (o Options) normalized() Options {
	o.AgentAdvertiseAddr = strings.TrimSpace(o.AgentAdvertiseAddr)
	if o.Mode != "migrate" && o.AgentAdvertiseAddr == "" {
		o.AgentAdvertiseAddr = strings.TrimSpace(os.Getenv("CMA_NODE_AGENT_ADVERTISE_ADDR"))
	}
	if o.ConfigPath == "" {
		o.ConfigPath = "/etc/cma/node.yaml"
	}
	if o.DataDir == "" {
		o.DataDir = "/var/lib/cma"
	}
	return o
}

func (o Options) warn(format string, args ...any) {
	if o.Warnf != nil {
		o.Warnf(format, args...)
		return
	}
	log.Printf(format, args...)
}

func (o Options) validate() error {
	if o.Mode != "" && o.Mode != "collect" && o.Mode != "migrate" {
		return errors.New("节点模式必须为 collect 或 migrate")
	}
	for _, v := range []string{o.GRPCAddr, o.DataDir, o.ConfigPath, o.Proxy} {
		if strings.ContainsAny(v, "\r\n") {
			return errors.New("节点配置参数不能包含换行")
		}
	}
	if strings.TrimSpace(o.Console) == "" {
		return errors.New("console address is required")
	}
	if strings.TrimSpace(o.Token) == "" {
		return errors.New("registration token is required")
	}
	name := strings.TrimSpace(o.Name)
	if name == "" {
		return errors.New("node name is required")
	}
	if len([]rune(name)) > 64 {
		return errors.New("node name must not exceed 64 characters")
	}
	if addr := strings.TrimSpace(o.AgentAdvertiseAddr); addr != "" && !config.ValidAgentAdvertiseAddr(addr) {
		return errors.New("agent advertise address must be host:port")
	}
	return nil
}

// consoleEndpoint 由控制台地址推导注册接口 URL 与 gRPC 握手地址（host:port）。
func consoleEndpoint(console string) (endpoint string, addr string, err error) {
	raw := strings.TrimSpace(console)
	if !strings.Contains(raw, "://") {
		raw = "https://" + raw
	}
	parsed, err := url.Parse(raw)
	if err != nil {
		return "", "", fmt.Errorf("invalid console address %q: %w", console, err)
	}
	if parsed.Host == "" {
		return "", "", fmt.Errorf("invalid console address %q: missing host", console)
	}
	if parsed.Scheme != "https" && parsed.Scheme != "http" {
		return "", "", fmt.Errorf("unsupported console scheme %q: only http and https are supported", parsed.Scheme)
	}
	host := parsed.Hostname()
	port := parsed.Port()
	if port == "" {
		if parsed.Scheme == "https" {
			port = "443"
		} else {
			port = "80"
		}
	}
	return parsed.Scheme + "://" + parsed.Host + "/api/v1/nodes/register",
		host + ":" + port, nil
}

func newHTTPClient(opts Options) (*http.Client, error) {
	tlsCfg := &tls.Config{MinVersion: tls.VersionTLS12}
	if opts.Insecure {
		tlsCfg.InsecureSkipVerify = true //nolint:gosec // 私有化自签证书场景由调用方显式开启
	} else if opts.BootstrapCA != "" {
		caPEM, err := os.ReadFile(opts.BootstrapCA)
		if err != nil {
			return nil, fmt.Errorf("read bootstrap ca: %w", err)
		}
		pool := x509.NewCertPool()
		if !pool.AppendCertsFromPEM(caPEM) {
			return nil, errors.New("bootstrap ca file contains no valid certificate")
		}
		tlsCfg.RootCAs = pool
	}

	transport := &http.Transport{TLSClientConfig: tlsCfg}
	proxy := opts.Proxy
	if proxy == "" {
		proxy = os.Getenv("HTTPS_PROXY")
	}
	if proxy == "" {
		proxy = os.Getenv("https_proxy")
	}
	if proxy != "" {
		proxyURL, err := url.Parse(proxy)
		if err != nil {
			return nil, fmt.Errorf("invalid proxy url: %w", err)
		}
		if proxyURL.Scheme != "http" {
			return nil, fmt.Errorf("unsupported proxy scheme %q: only http CONNECT proxy is supported", proxyURL.Scheme)
		}
		transport.Proxy = http.ProxyURL(proxyURL)
	}

	timeout := opts.Timeout
	if timeout <= 0 {
		timeout = DefaultTimeout
	}
	return &http.Client{Timeout: timeout, Transport: transport}, nil
}

func renderConfig(nodeID, consoleAddr, certFile, keyFile, caFile string, opts Options) string {
	var b strings.Builder
	b.WriteString("# 由 cma-node register 生成，请勿手工修改证书路径\n")
	fmt.Fprintf(&b, "node_id: %s\n", nodeID)
	fmt.Fprintf(&b, "console: %s\n", consoleAddr)
	fmt.Fprintf(&b, "cert: %s\n", certFile)
	fmt.Fprintf(&b, "key: %s\n", keyFile)
	fmt.Fprintf(&b, "ca: %s\n", caFile)
	fmt.Fprintf(&b, "data_dir: %s\n", opts.DataDir)
	if opts.Mode == "collect" {
		fmt.Fprintf(&b, "ssh_known_hosts: %s\n", config.DefaultKnownHosts(opts.ConfigPath))
		b.WriteString("agent_listen: :8443\n")
		fmt.Fprintf(&b, "agent_advertise_addr: %s\n", opts.AgentAdvertiseAddr)
		fmt.Fprintf(&b, "agent_install_console: %s\n", opts.Console)
		if opts.AgentInstallInsecure {
			b.WriteString("agent_install_insecure: true\n")
		}
	}
	if proxy := strings.TrimSpace(opts.Proxy); proxy != "" {
		fmt.Fprintf(&b, "https_proxy: %s\n", proxy)
	}
	return b.String()
}

func writeConfig(path, content, mode string) error {
	if dir := filepath.Dir(path); dir != "" && dir != "." {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return fmt.Errorf("create config dir %s: %w", dir, err)
		}
	}
	if mode == "collect" {
		if err := config.EnsureKnownHosts(config.DefaultKnownHosts(path)); err != nil {
			return fmt.Errorf("初始化 SSH 主机信任文件失败: %w", err)
		}
	}
	if err := certkit.WriteFileAtomic(path, []byte(content), 0o600); err != nil {
		return fmt.Errorf("write node config: %w", err)
	}
	return nil
}
