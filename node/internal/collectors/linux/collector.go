package linux

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"log"
	"net"
	"os"
	"strings"
	"syscall"
	"time"

	"golang.org/x/crypto/ssh"
	"golang.org/x/crypto/ssh/knownhosts"

	"cma/node/internal/executor"
)

const (
	CredentialSSHPassword = "ssh_password"
	CredentialSSHKey      = "ssh_key"
	defaultDialTimeout    = 10 * time.Second
)

// Credential 是节点 vault 解密后的 SSH 凭据（仅在内存中使用）。
type Credential struct {
	Type       string
	Username   string
	Secret     []byte
	Passphrase string
}

// CredentialProvider 按别名读取节点 vault 中的凭据。
type CredentialProvider interface {
	Lookup(alias string) (Credential, error)
}

// Options 采集器参数；零值使用默认值。
type Options struct {
	Credentials CredentialProvider
	// HostKeyCallback 显式指定主机密钥校验（测试用）；优先级最高。
	HostKeyCallback ssh.HostKeyCallback
	// KnownHostsPath 主机密钥校验使用的 known_hosts 文件路径（跳板机与目标主机共用）。
	KnownHostsPath string
	// InsecureIgnoreHostKey 显式跳过主机密钥校验；仅用于测试/临时环境，默认关闭（安全默认拒绝未知主机密钥）。
	InsecureIgnoreHostKey bool
	DialTimeout           time.Duration
	Now                   func() time.Time
	Logf                  func(format string, args ...any)
	// Source 写入 payload 与 HostRecord 的来源标识；空值默认 "ssh"（本机 Agent 采集传 "agent"）。
	Source string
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
	return o
}

// Collector Linux SSH 采集器，实现 executor.Collector。
type Collector struct {
	opts    Options
	hostKey ssh.HostKeyCallback
}

func New(opts Options) *Collector {
	opts = opts.normalized()
	c := &Collector{opts: opts}
	switch {
	case opts.HostKeyCallback != nil:
		c.hostKey = opts.HostKeyCallback
	case opts.InsecureIgnoreHostKey:
		c.hostKey = ssh.InsecureIgnoreHostKey()
		opts.Logf("linux: WARNING ssh host key verification disabled (ssh_insecure_ignore_host_key=true)")
	case opts.KnownHostsPath != "":
		// 每次握手读取当前信任记录，跳板机、常规采集和批量安装共享同一规则。
		c.hostKey = func(hostname string, remote net.Addr, key ssh.PublicKey) error {
			check, err := knownhosts.New(opts.KnownHostsPath)
			if err != nil {
				return fmt.Errorf("linux: load known_hosts %q: %w", opts.KnownHostsPath, err)
			}
			err = check(hostname, remote, key)
			var mismatch *knownhosts.KeyError
			if errors.As(err, &mismatch) {
				cause := executor.ErrSSHHostUnknown
				if len(mismatch.Want) > 0 {
					cause = executor.ErrSSHHostChanged
				}
				return fmt.Errorf("%w (%s %s): %w", cause, hostname, ssh.FingerprintSHA256(key), err)
			}
			return err
		}
	default:
		// 安全默认：未配置 known_hosts 且未显式跳过时拒绝未知主机密钥（跳板机与目标主机均适用）。
		c.hostKey = func(hostname string, _ net.Addr, _ ssh.PublicKey) error {
			return &hostKeyError{hostname: hostname}
		}
	}
	return c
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

// Open 按 CollectTask.jump_hosts 顺序建立多级 SSH 隧道（ProxyJump）：每级从 vault 读取独立凭据，
// 再经最后一跳连接目标主机；任一步失败按原因码分类并关闭已建立的全部连接。
func (c *Collector) Open(ctx context.Context, req executor.Request) (executor.Session, error) {
	if c.opts.Credentials == nil {
		return nil, credentialError("linux: credential provider not configured")
	}
	if req.CredentialAlias == "" {
		return nil, credentialError("linux: credential alias is required")
	}
	targetCred, err := c.opts.Credentials.Lookup(req.CredentialAlias)
	if err != nil {
		return nil, credentialError("linux: load credential %q: %v", req.CredentialAlias, err)
	}
	targetAuth, err := authMethods(targetCred)
	if err != nil {
		return nil, err
	}

	type hop struct {
		address string
		cred    Credential
		auth    []ssh.AuthMethod
	}
	hops := make([]hop, 0, len(req.JumpHosts))
	for i, jump := range req.JumpHosts {
		if strings.TrimSpace(jump.Address) == "" || strings.TrimSpace(jump.CredentialAlias) == "" {
			return nil, credentialError("linux: jump host %d requires address and credential alias", i+1)
		}
		cred, err := c.opts.Credentials.Lookup(jump.CredentialAlias)
		if err != nil {
			return nil, credentialError("linux: load jump host %d credential %q: %v", i+1, jump.CredentialAlias, err)
		}
		auth, err := authMethods(cred)
		if err != nil {
			return nil, err
		}
		hops = append(hops, hop{address: normalizeAddr(jump.Address), cred: cred, auth: auth})
	}

	chain := make([]*ssh.Client, 0, len(hops)+1)
	closeChain := func() {
		for i := len(chain) - 1; i >= 0; i-- {
			_ = chain[i].Close()
		}
	}
	var current *ssh.Client
	for i, h := range hops {
		conn, err := dialConn(ctx, current, h.address, c.opts)
		if err != nil {
			closeChain()
			return nil, withStage(fmt.Sprintf("jump host %d (%s)", i+1, h.address), err)
		}
		client, err := handshake(ctx, conn, h.address, h.cred.Username, h.auth, c.hostKey, c.opts)
		if err != nil {
			closeChain()
			return nil, withStage(fmt.Sprintf("jump host %d (%s)", i+1, h.address), err)
		}
		chain = append(chain, client)
		current = client
	}

	targetAddr := normalizeAddr(req.Target)
	conn, err := dialConn(ctx, current, targetAddr, c.opts)
	if err != nil {
		closeChain()
		return nil, withStage(fmt.Sprintf("target (%s)", targetAddr), err)
	}
	targetClient, err := handshake(ctx, conn, targetAddr, targetCred.Username, targetAuth, c.hostKey, c.opts)
	if err != nil {
		closeChain()
		return nil, withStage(fmt.Sprintf("target (%s)", targetAddr), err)
	}
	chain = append(chain, targetClient)
	return &sshSession{client: targetClient, chain: chain}, nil
}

func normalizeAddr(address string) string {
	address = strings.TrimSpace(address)
	if _, _, err := net.SplitHostPort(address); err != nil {
		return net.JoinHostPort(address, "22")
	}
	return address
}

func dialConn(ctx context.Context, via *ssh.Client, addr string, opts Options) (net.Conn, error) {
	if via != nil {
		conn, err := via.DialContext(ctx, "tcp", addr)
		if err != nil {
			return nil, classifyDialError(ctx, err)
		}
		return conn, nil
	}
	dialer := &net.Dialer{Timeout: opts.DialTimeout}
	conn, err := dialer.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, classifyDialError(ctx, err)
	}
	return conn, nil
}

func handshake(ctx context.Context, conn net.Conn, addr, username string, auth []ssh.AuthMethod,
	hostKey ssh.HostKeyCallback, opts Options) (*ssh.Client, error) {
	_ = conn.SetDeadline(time.Now().Add(opts.DialTimeout))
	config := &ssh.ClientConfig{
		User:            username,
		Auth:            auth,
		HostKeyCallback: hostKey,
		Timeout:         opts.DialTimeout,
	}
	type result struct {
		conn  ssh.Conn
		chans <-chan ssh.NewChannel
		reqs  <-chan *ssh.Request
		err   error
	}
	done := make(chan result, 1)
	go func() {
		sshConn, chans, reqs, err := ssh.NewClientConn(conn, addr, config)
		done <- result{conn: sshConn, chans: chans, reqs: reqs, err: err}
	}()
	select {
	case <-ctx.Done():
		_ = conn.Close()
		return nil, ctx.Err()
	case r := <-done:
		if r.err != nil {
			_ = conn.Close()
			return nil, classifyDialError(ctx, r.err)
		}
		_ = conn.SetDeadline(time.Time{})
		return ssh.NewClient(r.conn, r.chans, r.reqs), nil
	}
}

func authMethods(cred Credential) ([]ssh.AuthMethod, error) {
	if cred.Username == "" {
		return nil, credentialError("linux: credential username is required")
	}
	switch cred.Type {
	case CredentialSSHPassword:
		if len(cred.Secret) == 0 {
			return nil, credentialError("linux: empty ssh password")
		}
		return []ssh.AuthMethod{ssh.Password(string(cred.Secret))}, nil
	case CredentialSSHKey:
		if len(cred.Secret) == 0 {
			return nil, credentialError("linux: empty ssh private key")
		}
		var (
			signer ssh.Signer
			err    error
		)
		if cred.Passphrase != "" {
			signer, err = ssh.ParsePrivateKeyWithPassphrase(cred.Secret, []byte(cred.Passphrase))
		} else {
			signer, err = ssh.ParsePrivateKey(cred.Secret)
		}
		if err != nil {
			return nil, credentialError("linux: parse ssh private key: %v", err)
		}
		return []ssh.AuthMethod{ssh.PublicKeys(signer)}, nil
	default:
		return nil, credentialError("linux: unsupported ssh credential type %q", cred.Type)
	}
}

type hostKeyError struct {
	hostname string
}

func (e *hostKeyError) Error() string {
	return fmt.Sprintf("linux: unknown host key for %s (configure ssh_known_hosts or ssh_insecure_ignore_host_key)",
		e.hostname)
}

func classifyDialError(ctx context.Context, err error) error {
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded) {
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	}
	if errors.Is(err, context.Canceled) || errors.Is(ctx.Err(), context.Canceled) {
		return &collectorError{reason: executor.ReasonCancelled, err: err}
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	}
	var keyErr *knownhosts.KeyError
	if errors.As(err, &keyErr) {
		return &collectorError{reason: executor.ReasonPermissionDenied, err: err}
	}
	var unknownKey *hostKeyError
	if errors.As(err, &unknownKey) {
		return &collectorError{reason: executor.ReasonPermissionDenied, err: err}
	}
	if errors.Is(err, os.ErrPermission) || errors.Is(err, syscall.EACCES) || errors.Is(err, syscall.EPERM) {
		return &collectorError{reason: executor.ReasonPermissionDenied, err: err}
	}
	if errors.Is(err, syscall.ENETUNREACH) || errors.Is(err, syscall.EHOSTUNREACH) ||
		errors.Is(err, syscall.ECONNREFUSED) || errors.Is(err, syscall.ECONNRESET) {
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
	// x/crypto/ssh 未导出认证失败类型，仅在此传输边界映射一次为结构化原因码。
	msg := strings.ToLower(err.Error())
	if strings.Contains(msg, "unable to authenticate") || strings.Contains(msg, "no supported methods remain") ||
		strings.Contains(msg, "handshake failed") {
		return &collectorError{reason: executor.ReasonCredentialInvalid, err: err}
	}
	return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
}

func withStage(stage string, err error) error {
	reason := executor.ReasonUnknown
	var reasoned executor.ReasonedError
	if errors.As(err, &reasoned) {
		reason = reasoned.FailureReason()
	}
	return &collectorError{reason: reason, err: fmt.Errorf("linux: %s: %w", stage, err)}
}

type sshSession struct {
	client *ssh.Client
	chain  []*ssh.Client
}

func (s *sshSession) OS() string { return "linux" }

// Close 关闭目标连接与全部跳板机连接（按建立顺序逆序关闭），释放资源。
func (s *sshSession) Close() error {
	if len(s.chain) == 0 {
		if s.client == nil {
			return nil
		}
		return s.client.Close()
	}
	var errs []error
	for i := len(s.chain) - 1; i >= 0; i-- {
		if err := s.chain[i].Close(); err != nil {
			errs = append(errs, err)
		}
	}
	return errors.Join(errs...)
}

// Exec 通过 SSH 会话执行单条已通过白名单校验的命令；sudo 使用 sudo -n 非交互执行。
func (s *sshSession) Exec(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	full := command
	if sudo {
		full = "sudo -n " + command
	}
	session, err := s.client.NewSession()
	if err != nil {
		return executor.CommandResult{}, err
	}
	var stdout, stderr bytes.Buffer
	session.Stdout = &stdout
	session.Stderr = &stderr
	done := make(chan struct{}, 1)
	var runErr error
	go func() {
		runErr = session.Run(full)
		done <- struct{}{}
	}()
	select {
	case <-ctx.Done():
		_ = session.Close()
		<-done
		return executor.CommandResult{}, ctx.Err()
	case <-done:
		err := runErr
		_ = session.Close()
		result := executor.CommandResult{Stdout: stdout.Bytes(), Stderr: stderr.Bytes()}
		if err != nil {
			var exitErr *ssh.ExitError
			if errors.As(err, &exitErr) {
				result.ExitCode = exitErr.ExitStatus()
				return result, nil
			}
			return result, err
		}
		return result, nil
	}
}
