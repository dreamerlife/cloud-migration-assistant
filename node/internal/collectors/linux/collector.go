package linux

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"log"
	"net"
	"strings"
	"time"

	"golang.org/x/crypto/ssh"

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
	Credentials     CredentialProvider
	HostKeyCallback ssh.HostKeyCallback
	DialTimeout     time.Duration
	Now             func() time.Time
	Logf            func(format string, args ...any)
}

func (o Options) normalized() Options {
	if o.HostKeyCallback == nil {
		// 目标主机密钥校验策略由 T2-04 统一配置；当前默认跳过（测试环境主机密钥动态生成）。
		o.HostKeyCallback = ssh.InsecureIgnoreHostKey()
	}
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

// Open 使用请求中的凭据别名从 vault 读取凭据并建立 SSH 连接。
func (c *Collector) Open(ctx context.Context, req executor.Request) (executor.Session, error) {
	if c.opts.Credentials == nil {
		return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
			err: errors.New("linux: credential provider not configured")}
	}
	if req.CredentialAlias == "" {
		return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
			err: errors.New("linux: credential alias is required")}
	}
	cred, err := c.opts.Credentials.Lookup(req.CredentialAlias)
	if err != nil {
		return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
			err: fmt.Errorf("linux: load credential %q: %w", req.CredentialAlias, err)}
	}
	auth, err := authMethods(cred)
	if err != nil {
		return nil, err
	}
	addr := req.Target
	if _, _, splitErr := net.SplitHostPort(addr); splitErr != nil {
		addr = net.JoinHostPort(addr, "22")
	}
	client, err := dial(ctx, addr, cred.Username, auth, c.opts)
	if err != nil {
		return nil, err
	}
	return &sshSession{client: client}, nil
}

func authMethods(cred Credential) ([]ssh.AuthMethod, error) {
	if cred.Username == "" {
		return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
			err: errors.New("linux: credential username is required")}
	}
	switch cred.Type {
	case CredentialSSHPassword:
		if len(cred.Secret) == 0 {
			return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
				err: errors.New("linux: empty ssh password")}
		}
		return []ssh.AuthMethod{ssh.Password(string(cred.Secret))}, nil
	case CredentialSSHKey:
		if len(cred.Secret) == 0 {
			return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
				err: errors.New("linux: empty ssh private key")}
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
			return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
				err: fmt.Errorf("linux: parse ssh private key: %w", err)}
		}
		return []ssh.AuthMethod{ssh.PublicKeys(signer)}, nil
	default:
		return nil, &collectorError{reason: executor.ReasonCredentialInvalid,
			err: fmt.Errorf("linux: unsupported ssh credential type %q", cred.Type)}
	}
}

func dial(ctx context.Context, addr, username string, auth []ssh.AuthMethod, opts Options) (*ssh.Client, error) {
	dialer := &net.Dialer{Timeout: opts.DialTimeout}
	conn, err := dialer.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, classifyDialError(ctx, err)
	}
	_ = conn.SetDeadline(time.Now().Add(opts.DialTimeout))
	config := &ssh.ClientConfig{
		User:            username,
		Auth:            auth,
		HostKeyCallback: opts.HostKeyCallback,
		Timeout:         opts.DialTimeout,
	}
	sshConn, chans, reqs, err := ssh.NewClientConn(conn, addr, config)
	if err != nil {
		_ = conn.Close()
		return nil, classifyDialError(ctx, err)
	}
	_ = conn.SetDeadline(time.Time{})
	return ssh.NewClient(sshConn, chans, reqs), nil
}

func classifyDialError(ctx context.Context, err error) error {
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded) {
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	}
	var netErr net.Error
	if errors.As(err, &netErr) && netErr.Timeout() {
		return &collectorError{reason: executor.ReasonConnectTimeout, err: err}
	}
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "unable to authenticate"), strings.Contains(msg, "no supported methods remain"),
		strings.Contains(msg, "handshake failed"):
		return &collectorError{reason: executor.ReasonCredentialInvalid, err: err}
	default:
		return &collectorError{reason: executor.ReasonNetworkUnreachable, err: err}
	}
}

type sshSession struct {
	client *ssh.Client
}

func (s *sshSession) OS() string { return "linux" }

func (s *sshSession) Close() error {
	if s.client == nil {
		return nil
	}
	return s.client.Close()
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
	done := make(chan error, 1)
	go func() {
		done <- session.Run(full)
	}()
	select {
	case <-ctx.Done():
		_ = session.Close()
		<-done
		return executor.CommandResult{}, ctx.Err()
	case err := <-done:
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
