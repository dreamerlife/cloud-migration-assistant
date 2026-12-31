package linux

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
	"golang.org/x/crypto/ssh/knownhosts"

	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

type testSSHServer struct {
	listener     net.Listener
	hostKey      ssh.Signer
	username     string
	password     string
	commands     map[string]fixtureResult
	authCount    atomic.Int32
	forwardCount atomic.Int32
	activeConns  atomic.Int32
	wg           sync.WaitGroup
}

func startTestSSHServer(t *testing.T, username, password string, commands map[string]fixtureResult) *testSSHServer {
	t.Helper()
	_, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(priv)
	if err != nil {
		t.Fatal(err)
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	server := &testSSHServer{
		listener: listener, hostKey: signer, username: username, password: password, commands: commands,
	}
	go server.acceptLoop()
	t.Cleanup(func() {
		_ = listener.Close()
		server.wg.Wait()
	})
	return server
}

func (s *testSSHServer) addr() string { return s.listener.Addr().String() }

func (s *testSSHServer) acceptLoop() {
	for {
		conn, err := s.listener.Accept()
		if err != nil {
			return
		}
		s.wg.Add(1)
		go func() {
			defer s.wg.Done()
			s.handleConn(conn)
		}()
	}
}

func (s *testSSHServer) handleConn(conn net.Conn) {
	s.activeConns.Add(1)
	defer func() {
		_ = conn.Close()
		s.activeConns.Add(-1)
	}()
	config := &ssh.ServerConfig{
		PasswordCallback: func(meta ssh.ConnMetadata, password []byte) (*ssh.Permissions, error) {
			if meta.User() == s.username && string(password) == s.password {
				s.authCount.Add(1)
				return nil, nil
			}
			return nil, errors.New("permission denied")
		},
	}
	config.AddHostKey(s.hostKey)
	serverConn, chans, reqs, err := ssh.NewServerConn(conn, config)
	if err != nil {
		return
	}
	defer func() { _ = serverConn.Close() }()
	go ssh.DiscardRequests(reqs)
	for newChannel := range chans {
		switch newChannel.ChannelType() {
		case "session":
			go s.handleSession(newChannel)
		case "direct-tcpip":
			go s.handleDirectTCPIP(newChannel)
		default:
			_ = newChannel.Reject(ssh.UnknownChannelType, "unsupported")
		}
	}
}

func (s *testSSHServer) handleSession(newChannel ssh.NewChannel) {
	channel, requests, err := newChannel.Accept()
	if err != nil {
		return
	}
	defer func() { _ = channel.Close() }()
	for request := range requests {
		if request.Type != "exec" {
			if request.WantReply {
				_ = request.Reply(false, nil)
			}
			continue
		}
		var payload struct{ Command string }
		if err := ssh.Unmarshal(request.Payload, &payload); err != nil {
			_ = request.Reply(false, nil)
			return
		}
		if request.WantReply {
			_ = request.Reply(true, nil)
		}
		command := payload.Command
		key := command
		if strings.HasPrefix(command, "sudo -n ") {
			key = "sudo:" + strings.TrimPrefix(command, "sudo -n ")
		}
		res, ok := s.commands[key]
		if !ok {
			res = fixtureResult{Stderr: "sh: command not found\n", Exit: 127}
		}
		if res.Stdout != "" {
			_, _ = channel.Write([]byte(res.Stdout))
		}
		if res.Stderr != "" {
			_, _ = channel.Stderr().Write([]byte(res.Stderr))
		}
		_, _ = channel.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{uint32(res.Exit)}))
		_ = channel.Close()
		return
	}
}

func (s *testSSHServer) handleDirectTCPIP(newChannel ssh.NewChannel) {
	var payload struct {
		DestAddr   string
		DestPort   uint32
		OriginAddr string
		OriginPort uint32
	}
	if err := ssh.Unmarshal(newChannel.ExtraData(), &payload); err != nil {
		_ = newChannel.Reject(ssh.ConnectionFailed, "bad payload")
		return
	}
	dest := net.JoinHostPort(payload.DestAddr, strconv.Itoa(int(payload.DestPort)))
	target, err := net.DialTimeout("tcp", dest, 2*time.Second)
	if err != nil {
		_ = newChannel.Reject(ssh.ConnectionFailed, err.Error())
		return
	}
	channel, reqs, err := newChannel.Accept()
	if err != nil {
		_ = target.Close()
		return
	}
	go ssh.DiscardRequests(reqs)
	s.forwardCount.Add(1)
	go func() {
		defer func() { _ = target.Close() }()
		defer func() { _ = channel.Close() }()
		_, _ = io.Copy(target, channel)
	}()
	go func() {
		defer func() { _ = channel.Close() }()
		_, _ = io.Copy(channel, target)
	}()
}

func writeKnownHosts(t *testing.T, servers ...*testSSHServer) string {
	t.Helper()
	lines := make([]string, 0, len(servers))
	for _, server := range servers {
		lines = append(lines, knownhosts.Line([]string{knownhosts.Normalize(server.addr())},
			server.hostKey.PublicKey()))
	}
	path := filepath.Join(t.TempDir(), "known_hosts")
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

type mapCredentials struct {
	creds map[string]Credential
	mu    sync.Mutex
	used  []string
}

func (p *mapCredentials) Lookup(alias string) (Credential, error) {
	p.mu.Lock()
	p.used = append(p.used, alias)
	p.mu.Unlock()
	cred, ok := p.creds[alias]
	if !ok {
		return Credential{}, fmt.Errorf("credential %q not found", alias)
	}
	return cred, nil
}

func (p *mapCredentials) aliases() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]string(nil), p.used...)
}

type sessionRunner struct {
	session executor.Session
}

func (r sessionRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check("linux", command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	return r.session.Exec(ctx, command, sudo)
}

func waitFor(t *testing.T, condition func() bool, message string) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if condition() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal(message)
}

func TestCollectThroughTwoLevelJumpHosts(t *testing.T) {
	fixture := loadFixture(t, "centos7")
	target := startTestSSHServer(t, "target-user", "target-secret", fixture.Commands)
	jump2 := startTestSSHServer(t, "jump2-user", "jump2-secret", nil)
	jump1 := startTestSSHServer(t, "jump1-user", "jump1-secret", nil)
	knownHosts := writeKnownHosts(t, jump1, jump2, target)

	provider := &mapCredentials{creds: map[string]Credential{
		"jump1-cred":  {Type: CredentialSSHPassword, Username: "jump1-user", Secret: []byte("jump1-secret")},
		"jump2-cred":  {Type: CredentialSSHPassword, Username: "jump2-user", Secret: []byte("jump2-secret")},
		"target-cred": {Type: CredentialSSHPassword, Username: "target-user", Secret: []byte("target-secret")},
	}}
	var logs strings.Builder
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	collector := New(Options{
		Credentials: provider, KnownHostsPath: knownHosts,
		Now: func() time.Time { return fixed }, Logf: func(format string, args ...any) {
			logs.WriteString(fmt.Sprintf(format, args...) + "\n")
		},
	})
	req := executor.Request{
		TaskID: "task-1", ProjectID: "project-1", Method: "ssh", Target: target.addr(),
		CredentialAlias: "target-cred",
		JumpHosts: []executor.JumpHost{
			{Address: jump1.addr(), CredentialAlias: "jump1-cred"},
			{Address: jump2.addr(), CredentialAlias: "jump2-cred"},
		},
	}
	ctx := context.Background()
	session, err := collector.Open(ctx, req)
	if err != nil {
		t.Fatalf("open through two jumps failed: %v", err)
	}
	if jump1.authCount.Load() != 1 || jump2.authCount.Load() != 1 || target.authCount.Load() != 1 {
		t.Fatalf("expected independent auth per level: jump1=%d jump2=%d target=%d",
			jump1.authCount.Load(), jump2.authCount.Load(), target.authCount.Load())
	}
	if jump1.forwardCount.Load() < 1 || jump2.forwardCount.Load() < 1 {
		t.Fatalf("expected forwarding through both jumps: jump1=%d jump2=%d",
			jump1.forwardCount.Load(), jump2.forwardCount.Load())
	}
	result, err := collector.Collect(ctx, req, session, sessionRunner{session: session})
	if err != nil {
		t.Fatalf("collect through two jumps failed: %v", err)
	}
	if len(result.Hosts) != 1 {
		t.Fatalf("expected 1 host, got %d", len(result.Hosts))
	}
	var payload Payload
	if err := json.Unmarshal(result.Hosts[0].PayloadJSON, &payload); err != nil {
		t.Fatal(err)
	}
	if payload.System.Hostname != "web-01" || payload.System.OSID != "centos" || len(payload.Certificates) == 0 {
		t.Fatalf("unexpected payload through jump: %+v", payload.System)
	}
	if !hasGap(payload, "network_process") {
		t.Fatalf("expected centos7 fixture gap through jump: %+v", payload.Gaps)
	}
	if err := session.Close(); err != nil {
		t.Fatalf("close session: %v", err)
	}
	waitFor(t, func() bool {
		return jump1.activeConns.Load() == 0 && jump2.activeConns.Load() == 0 && target.activeConns.Load() == 0
	}, "connections should be closed after session close")

	used := provider.aliases()
	for _, alias := range []string{"target-cred", "jump1-cred", "jump2-cred"} {
		found := false
		for _, item := range used {
			if item == alias {
				found = true
			}
		}
		if !found {
			t.Fatalf("credential alias %q was not looked up: %v", alias, used)
		}
	}
	for _, secret := range []string{"jump1-secret", "jump2-secret", "target-secret"} {
		if strings.Contains(logs.String(), secret) {
			t.Fatalf("log leaked credential secret: %s", logs.String())
		}
	}
}

func TestJumpHostAuthFailureIsClassifiedWithoutSecrets(t *testing.T) {
	fixture := loadFixture(t, "centos7")
	target := startTestSSHServer(t, "target-user", "target-secret", fixture.Commands)
	jump2 := startTestSSHServer(t, "jump2-user", "jump2-secret", nil)
	jump1 := startTestSSHServer(t, "jump1-user", "jump1-secret", nil)
	knownHosts := writeKnownHosts(t, jump1, jump2, target)

	provider := &mapCredentials{creds: map[string]Credential{
		"jump1-cred":  {Type: CredentialSSHPassword, Username: "jump1-user", Secret: []byte("jump1-secret")},
		"jump2-cred":  {Type: CredentialSSHPassword, Username: "jump2-user", Secret: []byte("wrong-secret-marker")},
		"target-cred": {Type: CredentialSSHPassword, Username: "target-user", Secret: []byte("target-secret")},
	}}
	collector := New(Options{Credentials: provider, KnownHostsPath: knownHosts})
	req := executor.Request{
		Target: target.addr(), CredentialAlias: "target-cred",
		JumpHosts: []executor.JumpHost{
			{Address: jump1.addr(), CredentialAlias: "jump1-cred"},
			{Address: jump2.addr(), CredentialAlias: "jump2-cred"},
		},
	}
	_, err := collector.Open(context.Background(), req)
	if err == nil {
		t.Fatal("expected authentication failure on jump2")
	}
	var reasoned executor.ReasonedError
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonCredentialInvalid {
		t.Fatalf("expected credential_invalid, got %v", err)
	}
	if strings.Contains(err.Error(), "wrong-secret-marker") {
		t.Fatalf("error leaked credential secret: %v", err)
	}
	if jump2.authCount.Load() != 0 || target.authCount.Load() != 0 {
		t.Fatalf("must not authenticate beyond failed jump: jump2=%d target=%d",
			jump2.authCount.Load(), target.authCount.Load())
	}
	waitFor(t, func() bool {
		return jump1.activeConns.Load() == 0 && jump2.activeConns.Load() == 0 && target.activeConns.Load() == 0
	}, "partial chain should be closed after failure")

	// 缺少跳板机凭据别名：直接返回 credential_invalid，不拨号
	badReq := req
	badReq.JumpHosts = []executor.JumpHost{{Address: jump1.addr(), CredentialAlias: ""}}
	if _, err := collector.Open(context.Background(), badReq); !errors.As(err, &reasoned) ||
		reasoned.FailureReason() != executor.ReasonCredentialInvalid {
		t.Fatalf("expected credential_invalid for missing jump alias, got %v", err)
	}
}

func TestHostKeyVerificationSecureDefaultAndConfiguration(t *testing.T) {
	fixture := loadFixture(t, "centos7")
	target := startTestSSHServer(t, "target-user", "target-secret", fixture.Commands)
	provider := &mapCredentials{creds: map[string]Credential{
		"target-cred": {Type: CredentialSSHPassword, Username: "target-user", Secret: []byte("target-secret")},
	}}
	req := executor.Request{Target: target.addr(), CredentialAlias: "target-cred"}

	// 安全默认：未配置 known_hosts 且未显式跳过时拒绝未知主机密钥
	_, err := New(Options{Credentials: provider}).Open(context.Background(), req)
	if err == nil {
		t.Fatal("expected unknown host key rejection by default")
	}
	var reasoned executor.ReasonedError
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonPermissionDenied {
		t.Fatalf("expected permission_denied for unknown host key, got %v", err)
	}
	if target.authCount.Load() != 0 {
		t.Fatal("authentication must not happen when host key is rejected")
	}

	// known_hosts 中的密钥不匹配时拒绝
	other := startTestSSHServer(t, "other", "other", nil)
	wrongKnownHosts := writeKnownHosts(t, other)
	if _, err := New(Options{Credentials: provider, KnownHostsPath: wrongKnownHosts}).
		Open(context.Background(), req); err == nil {
		t.Fatal("expected host key mismatch rejection")
	}

	// 显式配置 known_hosts 后成功
	correct := writeKnownHosts(t, target)
	session, err := New(Options{Credentials: provider, KnownHostsPath: correct}).Open(context.Background(), req)
	if err != nil {
		t.Fatalf("open with known_hosts failed: %v", err)
	}
	if err := session.Close(); err != nil {
		t.Fatal(err)
	}

	// 显式跳过校验（仅测试/临时环境）并输出告警
	var logs strings.Builder
	session, err = New(Options{Credentials: provider, InsecureIgnoreHostKey: true,
		Logf: func(format string, args ...any) { _, _ = fmt.Fprintf(&logs, format, args...) }}).
		Open(context.Background(), req)
	if err != nil {
		t.Fatalf("open with insecure flag failed: %v", err)
	}
	if !strings.Contains(logs.String(), "host key verification disabled") {
		t.Fatalf("expected insecure warning log, got %q", logs.String())
	}
	_ = session.Close()

	// known_hosts 文件不存在时返回初始化错误
	if _, err := New(Options{Credentials: provider, KnownHostsPath: filepath.Join(t.TempDir(), "missing")}).
		Open(context.Background(), req); err == nil {
		t.Fatal("expected error for missing known_hosts")
	}
	waitFor(t, func() bool { return target.activeConns.Load() == 0 }, "connections should be closed")
}

func TestTrustSSHHostTakesEffectWithoutRestart(t *testing.T) {
	target := startTestSSHServer(t, "user", "pass", nil)
	path := writeKnownHosts(t)
	provider := &mapCredentials{creds: map[string]Credential{
		"cred": {Type: CredentialSSHPassword, Username: "user", Secret: []byte("pass")},
	}}
	c := New(Options{KnownHostsPath: path, Credentials: provider})
	req := executor.Request{Target: target.addr(), CredentialAlias: "cred"}
	if _, err := c.Open(context.Background(), req); !errors.Is(err, executor.ErrSSHHostUnknown) {
		t.Fatalf("unknown host = %v", err)
	}
	key := target.hostKey.PublicKey()
	fp := ssh.FingerprintSHA256(key)
	other := startTestSSHServer(t, "user", "pass", nil)
	otherKey := other.hostKey.PublicKey()
	badFP := ssh.FingerprintSHA256(otherKey)
	if err := TrustSSHHost(path, target.addr(), badFP, ""); err == nil {
		t.Fatal("incorrect fingerprint accepted")
	}
	for range 2 {
		if err := TrustSSHHost(path, target.addr(), fp, ""); err != nil {
			t.Fatal(err)
		}
	}
	if target.authCount.Load() != 0 {
		t.Fatal("unexpected authentication during verification")
	}
	if data, err := os.ReadFile(path); err != nil || strings.Count(string(data), knownhosts.Normalize(target.addr())) != 1 {
		t.Fatalf("unexpected known_hosts %q: %v", data, err)
	}
	session, err := c.Open(context.Background(), req)
	if err != nil {
		t.Fatal(err)
	}
	_ = session.Close()
	pub := filepath.Join(t.TempDir(), "host.pub")
	if err := os.WriteFile(pub, ssh.MarshalAuthorizedKey(otherKey), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := TrustSSHHost(path, target.addr(), badFP, pub); !errors.Is(err, executor.ErrSSHHostChanged) {
		t.Fatalf("conflicting key = %v", err)
	}
	if err := TrustSSHHost(path, "*.internal", badFP, pub); err == nil {
		t.Fatal("wildcard accepted")
	}
	if err := TrustSSHHost(path, "jump.internal", badFP, pub); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(knownhosts.Line([]string{target.addr()}, otherKey)+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Open(context.Background(), req); !errors.Is(err, executor.ErrSSHHostChanged) {
		t.Fatalf("changed key = %v", err)
	}
}
