package windows

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

type liveWindowsHost struct {
	name, ip, version, port, user, password string
}

func loadLiveWindowsHosts(t *testing.T) []liveWindowsHost {
	t.Helper()
	path := filepath.Join("..", "..", "..", "..", "deploy", "testlab", "state", "windows-hosts.tsv")
	file, err := os.Open(path)
	if err != nil {
		t.Fatalf("open windows hosts: %v", err)
	}
	defer func() { _ = file.Close() }()

	var hosts []liveWindowsHost
	scanner := bufio.NewScanner(file)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		cols := strings.Split(scanner.Text(), "\t")
		if len(cols) < 9 {
			t.Fatalf("invalid windows hosts line: %q", line)
		}
		hosts = append(hosts, liveWindowsHost{name: cols[0], ip: cols[1], version: cols[2], port: cols[3],
			user: cols[7], password: cols[8]})
	}
	if len(hosts) != 4 {
		t.Fatalf("expected 4 Windows hosts, got %d", len(hosts))
	}
	return hosts
}

// TestLiveWindowsHosts 在显式设置 CMA_WINDOWS_LIVE=1 时，对 deploy/testlab/state/windows-hosts.tsv
// 中填写的真实 Windows 主机执行 WinRM 采集验证（不进入默认 CI；输出不包含密码）。
func TestLiveWindowsHosts(t *testing.T) {
	if os.Getenv("CMA_WINDOWS_LIVE") != "1" {
		t.Skip("set CMA_WINDOWS_LIVE=1 to verify real Windows hosts")
	}
	hosts := loadLiveWindowsHosts(t)

	for _, host := range hosts {
		host := host
		t.Run(host.name, func(t *testing.T) {
			cred := Credential{Type: CredentialWinRMPassword, Username: host.user, Secret: []byte(host.password)}
			provider := staticProvider{cred: cred}
			collector := New(Options{Credentials: provider, DialTimeout: 60 * time.Second})
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
			defer cancel()
			req := executor.Request{
				TaskID: "live-" + host.name, ProjectID: "live", Method: "winrm",
				Target: host.ip + ":" + host.port, CredentialAlias: host.name, Operator: "live-verify",
			}
			session, err := collector.Open(ctx, req)
			if err != nil {
				t.Fatalf("open failed: %v", err)
			}
			defer func() { _ = session.Close() }()
			runner := &guardedRunner{session: session}
			result, err := collector.Collect(ctx, req, session, runner)
			if err != nil {
				t.Fatalf("collect failed: %v", err)
			}
			if len(result.Hosts) != 1 {
				t.Fatalf("expected 1 host, got %d", len(result.Hosts))
			}
			var payload Payload
			if err := json.Unmarshal(result.Hosts[0].PayloadJSON, &payload); err != nil {
				t.Fatalf("decode payload: %v", err)
			}
			if !strings.Contains(payload.System.OSName, host.version) {
				t.Errorf("OS mismatch: expected %q in %q", host.version, payload.System.OSName)
			}
			if payload.System.Hostname == "" || payload.Resources.VCPU == 0 || payload.Resources.MemBytes == 0 ||
				len(payload.Resources.Disks) == 0 || len(payload.Resources.Partitions) == 0 ||
				len(payload.Network.Interfaces) == 0 || len(payload.Software.Processes) == 0 ||
				len(payload.Software.Services) == 0 || len(payload.Software.Packages) == 0 {
				t.Errorf("payload incomplete: system=%+v resources=%+v network=%+v software=%+v",
					payload.System, payload.Resources, payload.Network, payload.Software)
			}
			t.Logf("PASS %s ip=%s os=%q build=%s hostname=%q vcpu=%d mem=%d disks=%d parts=%d ifaces=%d "+
				"listen=%d conns=%d procs=%d svcs=%d pkgs=%d certs=%d web=%d gaps=%v commands=%d",
				host.name, host.ip, payload.System.OSName, payload.System.OSVersionID, payload.System.Hostname,
				payload.Resources.VCPU, payload.Resources.MemBytes, len(payload.Resources.Disks),
				len(payload.Resources.Partitions), len(payload.Network.Interfaces),
				len(payload.Network.ListeningPorts), len(payload.Network.Connections),
				len(payload.Software.Processes), len(payload.Software.Services), len(payload.Software.Packages),
				len(payload.Certificates), len(payload.Web), payload.Gaps, runner.count)
		})
	}
}

type staticProvider struct{ cred Credential }

func (p staticProvider) Lookup(string) (Credential, error) { return p.cred, nil }

type guardedRunner struct {
	session executor.Session
	count   int
}

func (r *guardedRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check(r.session.OS(), command, sudo); err != nil {
		return executor.CommandResult{}, fmt.Errorf("whitelist denied: %w", err)
	}
	r.count++
	return r.session.Exec(ctx, command, sudo)
}
