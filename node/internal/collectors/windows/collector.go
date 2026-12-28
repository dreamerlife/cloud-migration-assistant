package windows

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/masterzen/winrm"

	"cma/node/internal/executor"
)

const (
	CredentialWinRMPassword = "winrm_password"
	defaultDialTimeout      = 10 * time.Second
	defaultWinRMPort        = 5985
	httpsWinRMPort          = 5986
)

// Credential 是节点 vault 解密后的 WinRM 凭据（仅在内存中使用）。
type Credential struct {
	Type     string
	Username string
	Secret   []byte
}

// CredentialProvider 按别名读取节点 vault 中的凭据。
type CredentialProvider interface {
	Lookup(alias string) (Credential, error)
}

// Options 采集器参数；零值使用默认值。
type Options struct {
	Credentials CredentialProvider
	// TLSConfig 用于 5986 HTTPS 连接的服务端证书校验；默认使用系统根证书。
	TLSConfig   *tls.Config
	DialTimeout time.Duration
	Now         func() time.Time
	Logf        func(format string, args ...any)
	// Source 写入 payload 与 HostRecord 的来源标识；空值默认 "winrm"（本机 Agent 采集传 "agent"）。
	Source string
	// UDPRemoteMissing 仅由本机 Agent 在当前窗口没有可核对的 UDP 远端时设置。
	UDPRemoteMissing bool
}

func (o Options) normalized() Options {
	if o.DialTimeout <= 0 {
		o.DialTimeout = defaultDialTimeout
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	if o.Logf == nil {
		o.Logf = log.Printf
	}
	if o.Source == "" {
		o.Source = "winrm"
	}
	return o
}

// Collector Windows WinRM 采集器，实现 executor.Collector。
type Collector struct {
	opts Options
}

func New(opts Options) *Collector {
	return &Collector{opts: opts.normalized()}
}

type collectorError struct {
	reason executor.FailureReason
	err    error
}

func (e *collectorError) Error() string { return e.err.Error() }
func (e *collectorError) Unwrap() error { return e.err }
func (e *collectorError) FailureReason() executor.FailureReason {
	return e.reason
}

func credentialError(format string, args ...any) error {
	return &collectorError{reason: executor.ReasonCredentialInvalid, err: fmt.Errorf(format, args...)}
}

type psRunner interface {
	RunPSWithContextWithString(ctx context.Context, command string, stdin string) (string, string, int, error)
}

// winrmSession 支持 5985/5986 自动尝试：显式端口时只尝试该端口；未指定端口时先 5985 HTTP，
// 连接失败再尝试 5986 HTTPS（TLS 证书校验由 Options.TLSConfig 控制）。
type winrmSession struct {
	mu      sync.Mutex
	runners []psRunner
	active  int
}

func (s *winrmSession) OS() string   { return "windows" }
func (s *winrmSession) Close() error { return nil }

func (s *winrmSession) Exec(ctx context.Context, command string, _ bool) (executor.CommandResult, error) {
	return s.ExecWithInput(ctx, command, "")
}

// ExecWithInput 将安装令牌通过标准输入送入目标进程，避免出现在命令行和进程快照。
func (s *winrmSession) ExecWithInput(ctx context.Context, command, input string) (executor.CommandResult, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	order := make([]int, 0, len(s.runners))
	if s.active >= 0 && s.active < len(s.runners) {
		order = append(order, s.active)
	}
	for i := range s.runners {
		if i != s.active {
			order = append(order, i)
		}
	}
	var lastErr error
	for pos, idx := range order {
		stdout, stderr, code, err := s.runners[idx].RunPSWithContextWithString(ctx, command, input)
		if err != nil {
			classified := classifyWinRMError(ctx, err)
			lastErr = classified
			if reasonOf(classified) == executor.ReasonWinRMDisabled && pos < len(order)-1 {
				continue
			}
			return executor.CommandResult{}, classified
		}
		s.active = idx
		return executor.CommandResult{Stdout: []byte(stdout), Stderr: []byte(stderr), ExitCode: code}, nil
	}
	if lastErr == nil {
		lastErr = &collectorError{reason: executor.ReasonWinRMDisabled, err: errors.New("windows: no winrm endpoint")}
	}
	return executor.CommandResult{}, lastErr
}

func reasonOf(err error) executor.FailureReason {
	var reasoned executor.ReasonedError
	if errors.As(err, &reasoned) {
		return reasoned.FailureReason()
	}
	return executor.ReasonUnknown
}

type winrmEndpoint struct {
	host  string
	port  int
	https bool
}

func endpointsForTarget(target string) []winrmEndpoint {
	target = strings.TrimSpace(target)
	if host, portText, err := net.SplitHostPort(target); err == nil {
		port := defaultWinRMPort
		if parsed, convErr := parseInt(portText); convErr == nil {
			port = parsed
		}
		return []winrmEndpoint{{host: host, port: port, https: port == httpsWinRMPort}}
	}
	return []winrmEndpoint{
		{host: target, port: defaultWinRMPort, https: false},
		{host: target, port: httpsWinRMPort, https: true},
	}
}

func parseInt(value string) (int, error) {
	value = strings.TrimSpace(value)
	if value == "" {
		return 0, errors.New("empty")
	}
	n := 0
	for _, r := range value {
		if r < '0' || r > '9' {
			return 0, errors.New("not a number")
		}
		n = n*10 + int(r-'0')
	}
	return n, nil
}

// Open 校验凭据并构造 WinRM 客户端（NTLM 认证）；实际连接在首次命令执行时建立。
func (c *Collector) Open(_ context.Context, req executor.Request) (executor.Session, error) {
	if c.opts.Credentials == nil {
		return nil, credentialError("windows: credential provider not configured")
	}
	if req.CredentialAlias == "" {
		return nil, credentialError("windows: credential alias is required")
	}
	cred, err := c.opts.Credentials.Lookup(req.CredentialAlias)
	if err != nil {
		return nil, credentialError("windows: load credential %q: %v", req.CredentialAlias, err)
	}
	if cred.Type != CredentialWinRMPassword {
		return nil, credentialError("windows: unsupported winrm credential type %q", cred.Type)
	}
	if cred.Username == "" || len(cred.Secret) == 0 {
		return nil, credentialError("windows: winrm username and password are required")
	}
	endpoints := endpointsForTarget(req.Target)
	runners := make([]psRunner, 0, len(endpoints))
	for _, ep := range endpoints {
		params := *winrm.DefaultParameters
		// WinRM 在客户网络内直连目标，不能把 NTLM 会话交给控制台出向代理。
		params.TransportDecorator = func() winrm.Transporter {
			return winrm.NewClientNTLMWithProxyFunc(func(*http.Request) (*url.URL, error) { return nil, nil })
		}
		endpoint := &winrm.Endpoint{
			Host: ep.host, Port: ep.port, HTTPS: ep.https,
			TLSConfig: c.opts.TLSConfig, Timeout: c.opts.DialTimeout,
		}
		client, err := winrm.NewClientWithParameters(endpoint, cred.Username, string(cred.Secret), &params)
		if err != nil {
			return nil, &collectorError{reason: executor.ReasonUnknown,
				err: fmt.Errorf("windows: create winrm client: %w", err)}
		}
		runners = append(runners, client)
	}
	return &winrmSession{runners: runners, active: -1}, nil
}

func classifyWinRMError(ctx context.Context, err error) error {
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded) {
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	}
	if errors.Is(err, context.Canceled) || errors.Is(ctx.Err(), context.Canceled) {
		return &collectorError{reason: executor.ReasonCancelled, err: err}
	}
	var reasoned executor.ReasonedError
	if errors.As(err, &reasoned) {
		return err
	}
	if errors.Is(err, os.ErrPermission) || errors.Is(err, syscall.EACCES) || errors.Is(err, syscall.EPERM) {
		return &collectorError{reason: executor.ReasonPermissionDenied, err: err}
	}
	if errors.Is(err, syscall.ECONNREFUSED) {
		// Windows 目标 5985/5986 拒绝连接归类为「WinRM 未开启」（PRD D-06/D-08）
		return &collectorError{reason: executor.ReasonWinRMDisabled, err: err}
	}
	if errors.Is(err, syscall.ENETUNREACH) || errors.Is(err, syscall.EHOSTUNREACH) ||
		errors.Is(err, syscall.ECONNRESET) {
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
	// url.Error 本身实现 net.Error，先取出被包装的 WinRM 协商错误。
	var requestErr *url.Error
	if errors.As(err, &requestErr) && requestErr.Err != nil {
		return classifyWinRMError(ctx, requestErr.Err)
	}
	var netErr net.Error
	if errors.As(err, &netErr) {
		if netErr.Timeout() {
			return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
		}
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
	// masterzen/winrm 对 HTTP 状态码只返回字符串错误；仅在此传输边界映射一次为结构化原因码。
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "connection refused"), strings.Contains(msg, "actively refused"),
		strings.Contains(msg, "no connection could be made"), strings.Contains(msg, "invalid content type"),
		strings.Contains(msg, "http error 404"):
		return &collectorError{reason: executor.ReasonWinRMDisabled, err: err}
	case strings.Contains(msg, "timeout"), strings.Contains(msg, "i/o timeout"):
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	case strings.Contains(msg, "401"), strings.Contains(msg, "403"), strings.Contains(msg, "unauthorized"),
		strings.Contains(msg, "access is denied"), strings.Contains(msg, "invalid credentials"),
		strings.Contains(msg, "logon failure"):
		return &collectorError{reason: executor.ReasonCredentialInvalid, err: err}
	default:
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
}
