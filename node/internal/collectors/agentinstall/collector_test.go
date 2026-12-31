package agentinstall

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"cma/node/internal/buffer"
	"cma/node/internal/executor"
)

type fakeSession struct {
	osName  string
	exec    func(ctx context.Context, command string, sudo bool) (executor.CommandResult, error)
	execLog []string
	input   string
}

func (f *fakeSession) OS() string { return f.osName }

func (f *fakeSession) Exec(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	f.execLog = append(f.execLog, command)
	if f.exec != nil {
		return f.exec(ctx, command, sudo)
	}
	return executor.CommandResult{}, nil
}

func (f *fakeSession) ExecWithInput(ctx context.Context, command, input string) (executor.CommandResult, error) {
	f.input = input
	return f.Exec(ctx, command, false)
}

func (f *fakeSession) Close() error { return nil }

type fakeRunner struct {
	responses map[string]executor.CommandResult
}

func (f fakeRunner) Run(_ context.Context, command string, _ bool) (executor.CommandResult, error) {
	if res, ok := f.responses[command]; ok {
		return res, nil
	}
	return executor.CommandResult{ExitCode: 127, Stderr: []byte("not found")}, nil
}

func newTestCollector() *Collector {
	return New(Options{
		ConsoleURL: "https://console.example.com",
		ServerAddr: "10.0.0.5:8443",
		Now:        func() time.Time { return time.Unix(1700000000, 0) },
		Logf:       func(string, ...any) {},
	})
}

func TestCollectLinuxSkipsUnsupportedCentOS6(t *testing.T) {
	runner := fakeRunner{responses: map[string]executor.CommandResult{
		"uname -a":                {Stdout: []byte("Linux old-host 3.10.0-1160.el7.x86_64 #1 SMP x86_64 GNU/Linux\n")},
		"cat /etc/os-release":     {ExitCode: 127, Stderr: []byte("not found")},
		"cat /etc/redhat-release": {Stdout: []byte("CentOS release 6.10 (Final)\n")},
	}}
	session := &fakeSession{osName: "linux"}
	c := newTestCollector()
	res, err := c.Collect(context.Background(), executor.Request{
		TaskID: "task-1", Target: "10.0.1.1", InstallToken: "abcdefghijklmnop1234",
	}, session, runner)
	if err != nil {
		t.Fatalf("Collect: %v", err)
	}
	if len(session.execLog) != 0 {
		t.Fatalf("unsupported host must not execute install: %v", session.execLog)
	}
	if len(res.AgentInstalls) != 1 {
		t.Fatalf("reports = %+v", res.AgentInstalls)
	}
	report := res.AgentInstalls[0]
	if report.Action != InstallActionSkippedAgentless || report.OSName != "CentOS" ||
		report.OSVersion != "6.10" || !strings.Contains(report.Reason, "不支持") {
		t.Fatalf("unexpected report: %+v", report)
	}
}

func TestCollectLinuxInstallsAndReportsCapabilitiesFallback(t *testing.T) {
	runner := fakeRunner{responses: map[string]executor.CommandResult{
		"uname -a":            {Stdout: []byte("Linux host 3.10.0-1160.el7.x86_64 #1 SMP x86_64 GNU/Linux\n")},
		"cat /etc/os-release": {Stdout: []byte("NAME=\"CentOS Linux\"\nVERSION_ID=\"7\"\n")},
	}}
	const token = "AbCdEfGhIjKlMnOpQrStUvWx"
	session := &fakeSession{
		osName: "linux",
		exec: func(_ context.Context, command string, _ bool) (executor.CommandResult, error) {
			if strings.Contains(command, "install.sh") {
				if !strings.Contains(command, token) {
					t.Fatalf("install command missing token: %s", command)
				}
				return executor.CommandResult{ExitCode: 0}, nil
			}
			if strings.HasSuffix(command, " --capabilities") {
				return executor.CommandResult{ExitCode: 0, Stdout: []byte(
					`{"mode":"poll","fallback":true,"kernel_release":"3.10.0","fallback_reason":"kernel 3.10.0 < 4.18"}`)}, nil
			}
			return executor.CommandResult{ExitCode: 1, Stderr: []byte("unexpected command")}, nil
		},
	}
	res, err := newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-2", Target: "10.0.1.3", Operator: "user-1", InstallToken: token,
	}, session, runner)
	if err != nil {
		t.Fatalf("Collect: %v", err)
	}
	if len(res.AgentInstalls) != 1 {
		t.Fatalf("reports = %+v", res.AgentInstalls)
	}
	report := res.AgentInstalls[0]
	if report.Action != InstallActionInstalled || report.OSName != "CentOS Linux" || report.OSVersion != "7" ||
		report.Mode != "poll" || !report.Fallback || report.FallbackReason == "" {
		t.Fatalf("unexpected report: %+v", report)
	}
	if len(res.Audits) != 2 {
		t.Fatalf("audits = %d, want 2", len(res.Audits))
	}
	for _, entry := range res.Audits {
		if entry.Operator != "user-1" || entry.Host != "10.0.1.3" || entry.Result != "ok" {
			t.Fatalf("unexpected audit entry: %+v", entry)
		}
		if strings.Contains(entry.Command, token) {
			t.Fatalf("audit command leaks install token: %s", entry.Command)
		}
	}
	if !strings.Contains(res.Audits[0].Command, "--token '***'") {
		t.Fatalf("audit command should mask token: %s", res.Audits[0].Command)
	}
}

func TestCollectLinuxInstallFailureReturnsAudit(t *testing.T) {
	runner := fakeRunner{responses: map[string]executor.CommandResult{
		"uname -a":            {Stdout: []byte("Linux host 5.15.0 #1 SMP x86_64 GNU/Linux\n")},
		"cat /etc/os-release": {Stdout: []byte("NAME=\"Ubuntu\"\nVERSION_ID=\"22.04\"\n")},
	}}
	session := &fakeSession{
		osName: "linux",
		exec: func(context.Context, string, bool) (executor.CommandResult, error) {
			return executor.CommandResult{ExitCode: 1, Stderr: []byte("curl: (7) Failed to connect")}, nil
		},
	}
	res, err := newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-3", Target: "10.0.1.4", InstallToken: "abcdefghijklmnop1234",
	}, session, runner)
	if err == nil || !strings.Contains(err.Error(), "Agent 安装失败") {
		t.Fatalf("expected install failure, got %v", err)
	}
	if len(res.Audits) != 1 || res.Audits[0].Result != executor.AuditResultError {
		t.Fatalf("audits = %+v", res.Audits)
	}
}

func TestCollectLinuxRejectsInvalidTokenWithoutExec(t *testing.T) {
	runner := fakeRunner{responses: map[string]executor.CommandResult{
		"uname -a":            {Stdout: []byte("Linux host 5.15.0 #1 SMP x86_64 GNU/Linux\n")},
		"cat /etc/os-release": {Stdout: []byte("NAME=\"Ubuntu\"\nVERSION_ID=\"22.04\"\n")},
	}}
	session := &fakeSession{osName: "linux"}
	_, err := newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-4", Target: "10.0.1.4", InstallToken: "bad token; rm -rf /",
	}, session, runner)
	if err == nil {
		t.Fatal("expected invalid token error")
	}
	if len(session.execLog) != 0 {
		t.Fatalf("invalid token must not execute commands: %v", session.execLog)
	}
}

func TestCollectWindowsSkipsUnsupportedAndInstallsSupported(t *testing.T) {
	runner := fakeRunner{responses: map[string]executor.CommandResult{
		windowsOSCommand: {Stdout: []byte(
			`{"Caption":"Windows Server 2008 R2 Datacenter","Version":"6.1","BuildNumber":"7601","OSArchitecture":"64-bit","CSName":"WIN-OLD"}`)},
	}}
	// Windows Server 2008 R2：仍跳过并回退无代理采集。
	res, err := newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-5", Target: "10.0.1.2", InstallToken: "abcdefghijklmnop1234",
	}, &fakeSession{osName: "windows"}, runner)
	if err != nil {
		t.Fatalf("Collect: %v", err)
	}
	if len(res.AgentInstalls) != 1 {
		t.Fatalf("reports = %+v", res.AgentInstalls)
	}
	report := res.AgentInstalls[0]
	if report.Action != InstallActionSkippedAgentless || !strings.Contains(report.Reason, "不支持") ||
		report.Arch != "x86_64" {
		t.Fatalf("unexpected 2008R2 report: %+v", report)
	}

	// 32 位系统：跳过并计数。
	runner.responses[windowsOSCommand] = executor.CommandResult{Stdout: []byte(
		`{"Caption":"Microsoft Windows Server 2012 R2 Standard","Version":"6.3","BuildNumber":"9600","OSArchitecture":"32 位","CSName":"WIN-32"}`)}
	res, err = newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-5b", Target: "10.0.1.2", InstallToken: "abcdefghijklmnop1234",
	}, &fakeSession{osName: "windows"}, runner)
	if err != nil {
		t.Fatalf("Collect 32-bit: %v", err)
	}
	if r := res.AgentInstalls[0]; r.Action != InstallActionSkippedAgentless || r.Arch != "i686" {
		t.Fatalf("unexpected 32-bit report: %+v", r)
	}

	// Windows Server 2012 R2 x64：经 WinRM 执行 install.ps1 并探测能力。
	const token = "AbCdEfGhIjKlMnOpQrStUvWx"
	runner.responses[windowsOSCommand] = executor.CommandResult{Stdout: []byte(
		`{"Caption":"Microsoft Windows Server 2012 R2 Standard","Version":"6.3","BuildNumber":"9600","OSArchitecture":"64-bit","CSName":"WIN-NEW"}`)}
	var commands []string
	session := &fakeSession{
		osName: "windows",
		exec: func(_ context.Context, command string, _ bool) (executor.CommandResult, error) {
			commands = append(commands, command)
			switch {
			case strings.Contains(command, "install.ps1"):
				if strings.Contains(command, token) || !strings.Contains(command, "[Console]::ReadLine()") || !strings.Contains(command, "-HostIP '10.0.1.6'") ||
					!strings.Contains(command, "-Server '10.0.0.5:8443'") ||
					!strings.Contains(command, "-Console 'https://console.example.com'") {
					t.Fatalf("unexpected windows install command: %s", command)
				}
				return executor.CommandResult{ExitCode: 0}, nil
			case strings.HasSuffix(command, " --capabilities"):
				return executor.CommandResult{ExitCode: 0, Stdout: []byte(
					`{"os":"windows","arch":"x86_64","mode":"poll","fallback":true,"fallback_reason":"windows_no_ebpf"}`)}, nil
			default:
				return executor.CommandResult{ExitCode: 1, Stderr: []byte("unexpected command")}, nil
			}
		},
	}
	res, err = newTestCollector().Collect(context.Background(), executor.Request{
		TaskID: "task-6", Target: "10.0.1.6", Operator: "user-1", InstallToken: token,
	}, session, runner)
	if err != nil {
		t.Fatalf("Collect supported: %v", err)
	}
	if len(commands) != 2 {
		t.Fatalf("windows exec commands = %v, want 2", commands)
	}
	report = res.AgentInstalls[0]
	if report.Action != InstallActionInstalled || report.OSVersion != "6.3" || report.Arch != "x86_64" ||
		report.Mode != "poll" || !report.Fallback || report.FallbackReason != "windows_no_ebpf" {
		t.Fatalf("unexpected 2012R2 install report: %+v", report)
	}
	if len(res.Audits) != 2 {
		t.Fatalf("audits = %d, want 2", len(res.Audits))
	}
	for _, entry := range res.Audits {
		if strings.Contains(entry.Command, token) {
			t.Fatalf("audit command leaks install token: %s", entry.Command)
		}
		if entry.Operator != "user-1" || entry.Host != "10.0.1.6" || entry.Result != executor.AuditResultOK {
			t.Fatalf("unexpected audit entry: %+v", entry)
		}
	}
	if strings.TrimSpace(session.input) != token || !strings.Contains(res.Audits[0].Command, "[Console]::ReadLine()") {
		t.Fatalf("audit command should mask token: %s", res.Audits[0].Command)
	}
	if !strings.Contains(res.Audits[1].Command, `C:\Program Files\CmaAgent\cma-agent.exe`) ||
		!strings.HasSuffix(res.Audits[1].Command, " --capabilities") {
		t.Fatalf("unexpected capabilities audit command: %s", res.Audits[1].Command)
	}
}

func TestBuildWindowsInstallCommandValidation(t *testing.T) {
	c := newTestCollector()
	cmd, err := c.buildWindowsInstallCommand("abcdefghijklmnop1234", "10.0.1.7")
	if err != nil {
		t.Fatalf("buildWindowsInstallCommand: %v", err)
	}
	if !strings.Contains(cmd, "/api/v1/public/agents/install.ps1") ||
		!strings.Contains(cmd, "X-Content-SHA256") || !strings.Contains(cmd, "$h -is [array]") ||
		!strings.Contains(cmd, "Get-FileHash -Algorithm SHA256 -LiteralPath $f") ||
		!strings.Contains(cmd, "Remove-Item -LiteralPath $f") ||
		!strings.Contains(cmd, "[Console]::ReadLine()") ||
		!strings.Contains(cmd, "Tls12") ||
		!strings.Contains(cmd, "-Server '10.0.0.5:8443'") ||
		!strings.Contains(cmd, "-Console 'https://console.example.com'") ||
		!strings.Contains(cmd, "-HostIP '10.0.1.7'") ||
		strings.Contains(cmd, "-InputStream") ||
		strings.Contains(cmd, "ServerCertificateValidationCallback") || strings.Contains(cmd, "-Insecure") {
		t.Fatalf("unexpected command: %s", cmd)
	}
	hostnameCmd, err := c.buildWindowsInstallCommand("abcdefghijklmnop1234", "win-01.example.com")
	if err != nil {
		t.Fatalf("buildWindowsInstallCommand hostname target: %v", err)
	}
	if strings.Contains(hostnameCmd, "-HostIP") {
		t.Fatalf("hostname target should rely on install script auto-detection: %s", hostnameCmd)
	}
	insecure := New(Options{
		ConsoleURL: "https://console.example.com",
		ServerAddr: "10.0.0.5:8443",
		Insecure:   true,
	})
	insecureCmd, err := insecure.buildWindowsInstallCommand("abcdefghijklmnop1234", "10.0.1.7")
	if err != nil {
		t.Fatalf("buildWindowsInstallCommand insecure: %v", err)
	}
	if insecureCmd != cmd {
		t.Fatal("Windows command bypassed certificate verification")
	}
	c.opts.ConsoleURL = "http://console"
	if _, err := c.buildWindowsInstallCommand("abcdefghijklmnop1234", "192.0.2.1"); err == nil {
		t.Fatal("HTTP accepted")
	}
	bad := New(Options{ConsoleURL: "https://console.example.com/x'; calc", ServerAddr: "10.0.0.5:8443"})
	if _, err := bad.buildWindowsInstallCommand("abcdefghijklmnop1234", "10.0.1.7"); err == nil {
		t.Fatal("expected console quote rejection")
	}
}

func TestBuildInstallCommandValidation(t *testing.T) {
	c := newTestCollector()
	cmd, err := c.buildInstallCommand("abcdefghijklmnop1234", "10.0.1.7")
	if err != nil {
		t.Fatalf("buildInstallCommand: %v", err)
	}
	if !strings.Contains(cmd, "'https://console.example.com/api/v1/public/agents/install.sh'") ||
		!strings.Contains(cmd, "--server '10.0.0.5:8443'") || !strings.Contains(cmd, "--console 'https://console.example.com'") ||
		!strings.Contains(cmd, "--host-ip '10.0.1.7'") {
		t.Fatalf("unexpected command: %s", cmd)
	}
	hostnameCmd, err := c.buildInstallCommand("abcdefghijklmnop1234", "web-01.example.com")
	if err != nil {
		t.Fatalf("buildInstallCommand hostname target: %v", err)
	}
	if strings.Contains(hostnameCmd, "--host-ip") {
		t.Fatalf("hostname target should rely on install script auto-detection: %s", hostnameCmd)
	}
	bad := New(Options{ConsoleURL: "ftp://bad", ServerAddr: "10.0.0.5:8443"})
	if _, err := bad.buildInstallCommand("abcdefghijklmnop1234", "10.0.1.7"); err == nil {
		t.Fatal("expected invalid console url error")
	}
	bad = New(Options{ConsoleURL: "https://console", ServerAddr: "bad host; rm"})
	if _, err := bad.buildInstallCommand("abcdefghijklmnop1234", "10.0.1.7"); err == nil {
		t.Fatal("expected invalid server address error")
	}
	insecure := New(Options{
		ConsoleURL: "https://console.example.com",
		ServerAddr: "10.0.0.5:8443",
		Insecure:   true,
	})
	insecureCmd, err := insecure.buildInstallCommand("abcdefghijklmnop1234", "10.0.1.7")
	if err != nil {
		t.Fatalf("buildInstallCommand insecure: %v", err)
	}
	if !strings.HasPrefix(insecureCmd, "curl -fsSL -k ") || !strings.Contains(insecureCmd, " --insecure") {
		t.Fatalf("expected insecure curl and install flag: %s", insecureCmd)
	}
}

func TestOpenUsesInjectedSession(t *testing.T) {
	want := &fakeSession{osName: "linux"}
	c := New(Options{OpenSession: func(context.Context, executor.Request) (executor.Session, error) {
		return want, nil
	}})
	got, err := c.Open(context.Background(), executor.Request{CredentialAlias: "alias"})
	if err != nil || got != want {
		t.Fatalf("Open = %v, %v", got, err)
	}
	if _, err := New(Options{}).Open(context.Background(), executor.Request{}); err != executor.ErrAgentAddressMissing {
		t.Fatalf("missing address: %v", err)
	}
	noCred := New(Options{ServerAddr: "agent.internal:8443"})
	if _, err := noCred.Open(context.Background(), executor.Request{}); err == nil {
		t.Fatal("expected credential provider error")
	}
}

func TestParseHelpers(t *testing.T) {
	name, version := parseOSRelease("NAME=\"Rocky Linux\"\nVERSION_ID=\"8.9\"\n")
	if name != "Rocky Linux" || version != "8.9" {
		t.Fatalf("parseOSRelease = %q %q", name, version)
	}
	name, version = parseRedHatRelease("Red Hat Enterprise Linux Server release 6.9 (Santiago)")
	if name != "Red Hat Enterprise Linux Server" || version != "6.9" {
		t.Fatalf("parseRedHatRelease = %q %q", name, version)
	}
	_, arch := parseUnameOutput("Linux host 5.15.0 #1 SMP aarch64 GNU/Linux")
	if arch != "aarch64" {
		t.Fatalf("arch = %q", arch)
	}
	if windowsArch("32 位") != "i686" || windowsArch("64 位") != "x86_64" || windowsArch("32-bit") != "i686" || windowsArch("64-bit") != "x86_64" {
		t.Fatal("unexpected windowsArch mapping")
	}
	if maskToken("curl --token 'secret' x", "secret") != "curl --token '***' x" {
		t.Fatal("maskToken failed")
	}
	if shellQuote("a'b") != `'a'\''b'` {
		t.Fatal("shellQuote failed")
	}
	_ = errors.New
}

func TestInstallFailureQueueRedactsTokenAndPreservesTerminalStatus(t *testing.T) {
	const marker = "REVIEW_ONLY_FAKE_VALUE"
	for _, remoteError := range []string{"simulated -Token '" + marker + "'", "a" + strings.Repeat("测", 80)} {
		session := &fakeSession{osName: "windows", exec: func(ctx context.Context, cmd string, sudo bool) (executor.CommandResult, error) {
			if cmd == windowsOSCommand {
				return executor.CommandResult{Stdout: []byte(`{"Caption":"Microsoft Windows Server 2019","Version":"10.0","BuildNumber":"17763","OSArchitecture":"64-bit"}`)}, nil
			}
			return executor.CommandResult{ExitCode: 1, Stderr: []byte(remoteError)}, nil
		}}
		c := newTestCollector()
		c.opts.OpenSession = func(context.Context, executor.Request) (executor.Session, error) { return session, nil }
		dir := t.TempDir()
		q, err := buffer.Open(dir, buffer.Options{})
		if err != nil {
			t.Fatal(err)
		}
		summary := executor.New(c, q, executor.Options{}).Run(context.Background(), executor.Task{TaskID: "case-review", Method: "agent", Targets: []string{"192.0.2.20"}, InstallToken: marker})
		if err := q.Close(); err != nil {
			t.Fatal(err)
		}
		q, err = buffer.Open(dir, buffer.Options{})
		if err != nil {
			t.Fatal(err)
		}
		items, err := q.Pending(100)
		if err != nil {
			t.Fatal(err)
		}
		var auditLeak, eventLeak bool
		eventStatus := ""
		for _, item := range items {
			m := item.Body
			if m.GetTaskEvent() != nil {
				eventStatus = m.GetTaskEvent().GetStatus()
			}
			for _, a := range m.GetAuditBatch().GetItems() {
				auditLeak = auditLeak || strings.Contains(a.GetCommand(), marker)
			}
			for _, f := range m.GetTaskEvent().GetFailures() {
				eventLeak = eventLeak || strings.Contains(f.GetDetail(), marker)
			}
		}
		if summary.Status != executor.StatusFailed || eventStatus != summary.Status || auditLeak || eventLeak {
			t.Errorf("stderr_len=%d internal_status=%s last_persisted_status=%s marker_in_persisted_audit=%t marker_in_persisted_failure=%t", len(remoteError), summary.Status, eventStatus, auditLeak, eventLeak)
		}
		if err := q.Close(); err != nil {
			t.Fatal(err)
		}
	}
}

func TestWindowsRejectsIncompleteOrContradictoryProbe(t *testing.T) {
	r := fakeRunner{responses: map[string]executor.CommandResult{windowsOSCommand: {Stdout: []byte(`{"Caption":"Windows Server 2019","Version":"10.0","OSArchitecture":"64 位"}`)}}}
	for _, out := range []string{"{}", "null", `{"mode":"ebpf+poll","os":"windows","arch":"x86_64"}`, `{"mode":"poll","fallback":true,"os":"linux"}`} {
		s := &fakeSession{osName: "windows", exec: func(context.Context, string, bool) (executor.CommandResult, error) {
			return executor.CommandResult{Stdout: []byte(out)}, nil
		}}
		res, err := newTestCollector().Collect(context.Background(), executor.Request{InstallToken: "testonly1234567890"}, s, r)
		if err == nil || len(res.AgentInstalls) > 0 || len(res.Audits) != 2 || res.Audits[1].Result != executor.AuditResultError {
			t.Errorf("invalid probe accepted: %s", out)
		}
	}
}
