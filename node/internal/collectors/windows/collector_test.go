package windows

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

var updateSnapshots = flag.Bool("update", false, "update testdata snapshot files")

type fixtureResult struct {
	Stdout string `json:"stdout"`
	Stderr string `json:"stderr"`
	Exit   int    `json:"exit"`
}

type fixtureFile struct {
	Distro   string                   `json:"distro"`
	Commands map[string]fixtureResult `json:"commands"`
}

type fixtureRunner struct {
	commands map[string]fixtureResult
	executed []string
}

func (f *fixtureRunner) Run(_ context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check("windows", command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	f.executed = append(f.executed, command)
	res, ok := f.commands[command]
	if !ok {
		return executor.CommandResult{Stderr: []byte("The term is not recognized as a cmdlet\n"), ExitCode: 1}, nil
	}
	return executor.CommandResult{Stdout: []byte(res.Stdout), Stderr: []byte(res.Stderr), ExitCode: res.Exit}, nil
}

func loadFixture(t *testing.T, distro string) fixtureFile {
	t.Helper()
	data, err := os.ReadFile(filepath.Join("testdata", distro+".json"))
	if err != nil {
		t.Fatal(err)
	}
	var file fixtureFile
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("parse fixture %s: %v", distro, err)
	}
	return file
}

func TestSnapshotsFourWindowsVersions(t *testing.T) {
	versions := []string{"windows2012r2", "windows2016", "windows2019", "windows2022"}
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	for _, version := range versions {
		t.Run(version, func(t *testing.T) {
			file := loadFixture(t, version)
			runner := &fixtureRunner{commands: file.Commands}
			collector := New(Options{Now: func() time.Time { return fixed }})
			result, err := collector.Collect(context.Background(),
				executor.Request{Target: "10.0.0.20", TaskID: "t1", Operator: "user-1"}, nil, runner)
			if err != nil {
				t.Fatalf("collect failed: %v", err)
			}
			if len(result.Hosts) != 1 || len(result.Connections) != 1 {
				t.Fatalf("unexpected result: hosts=%d connections=%d", len(result.Hosts), len(result.Connections))
			}
			host := result.Hosts[0]
			if host.IP != "10.0.0.20" || host.Source != "winrm" || host.Hostname != "WIN-WEB-01" {
				t.Fatalf("unexpected host record: %+v", host)
			}
			var payload Payload
			if err := json.Unmarshal(host.PayloadJSON, &payload); err != nil {
				t.Fatal(err)
			}
			assertPayloadComplete(t, version, payload)

			actual, err := json.MarshalIndent(payload, "", "  ")
			if err != nil {
				t.Fatal(err)
			}
			actual = append(actual, '\n')
			expectedPath := filepath.Join("testdata", version+".expected.json")
			if *updateSnapshots {
				if err := os.WriteFile(expectedPath, actual, 0o644); err != nil {
					t.Fatal(err)
				}
				return
			}
			expected, err := os.ReadFile(expectedPath)
			if err != nil {
				t.Fatalf("read expected snapshot (run go test -update): %v", err)
			}
			if !bytes.Equal(actual, bytes.ReplaceAll(expected, []byte("\r\n"), []byte("\n"))) {
				t.Fatalf("snapshot mismatch for %s\nactual:\n%s\nexpected:\n%s", version, actual, expected)
			}
		})
	}
}

func assertPayloadComplete(t *testing.T, version string, p Payload) {
	t.Helper()
	if p.SchemaVersion != SchemaVersion || p.Source != "winrm" {
		t.Fatalf("unexpected header: %+v", p)
	}
	if p.System.Hostname != "WIN-WEB-01" || p.System.OSID != "windows" || p.System.Arch != "amd64" ||
		p.System.CPUModel == "" || p.System.Timezone != "China Standard Time" ||
		len(p.System.NTPServers) != 2 || p.System.NTPServers[0] != "time.windows.com" {
		t.Fatalf("system incomplete: %+v", p.System)
	}
	if p.Resources.VCPU != 4 || p.Resources.MemBytes != 8589934592 || len(p.Resources.Disks) != 1 ||
		len(p.Resources.Partitions) != 1 || p.Resources.Partitions[0].Device != "C:" {
		t.Fatalf("resources incomplete: %+v", p.Resources)
	}
	if len(p.Network.Interfaces) != 1 || p.Network.Interfaces[0].MAC != "00-15-5D-01-02-03" ||
		len(p.Network.Routes) != 1 || p.Network.Routes[0].Device != "Ethernet0" ||
		len(p.Network.DNSServers) != 2 || len(p.Network.ListeningPorts) != 3 ||
		len(p.Network.Connections) != 1 || p.Network.Connections[0].Process != "w3wp.exe" {
		t.Fatalf("network incomplete: %+v", p.Network)
	}
	if len(p.Software.Processes) != 4 || len(p.Software.Services) != 3 || len(p.Software.Autostart) != 2 ||
		len(p.Software.ScheduledTasks) != 1 || len(p.Software.Packages) < 2 {
		t.Fatalf("software incomplete: %+v", p.Software)
	}
	if len(p.Storage.Mounts) != 1 || p.Storage.Mounts[0].Source != `\\10.0.0.40\share` {
		t.Fatalf("storage incomplete: %+v", p.Storage)
	}
	if len(p.Web) != 1 || p.Web[0].Type != "iis" {
		t.Fatalf("web incomplete: %+v", p.Web)
	}
	if version == "windows2019" {
		if p.Web[0].Available {
			t.Fatalf("windows2019 fixture should have IIS unavailable: %+v", p.Web[0])
		}
		if len(p.Certificates) != 1 || p.Certificates[0].Source != "iis" {
			t.Fatalf("expected certificate store fallback on windows2019: %+v", p.Certificates)
		}
	} else {
		if !p.Web[0].Available || len(p.Web[0].ServerNames) != 1 || len(p.Web[0].Listen) != 1 ||
			len(p.Web[0].Certificates) != 1 {
			t.Fatalf("IIS config incomplete: %+v", p.Web[0])
		}
		if len(p.Certificates) != 1 || len(p.Certificates[0].Domains) < 2 ||
			p.Certificates[0].NotAfter != "2027-06-01T12:00:00Z" {
			t.Fatalf("certificate incomplete: %+v", p.Certificates)
		}
	}
	switch version {
	case "windows2012r2":
		if p.System.OSVersionID != "9600" || p.System.OSVersion != "6.3" {
			t.Fatalf("2012R2 version mismatch: %+v", p.System)
		}
	case "windows2016":
		if p.System.OSVersionID != "14393" {
			t.Fatalf("2016 build mismatch: %+v", p.System)
		}
	case "windows2019":
		if p.System.OSVersionID != "17763" {
			t.Fatalf("2019 build mismatch: %+v", p.System)
		}
	case "windows2022":
		if p.System.OSVersionID != "20348" {
			t.Fatalf("2022 build mismatch: %+v", p.System)
		}
	}
}

type fakeProvider struct {
	cred Credential
	err  error
}

func (f fakeProvider) Lookup(string) (Credential, error) {
	if f.err != nil {
		return Credential{}, f.err
	}
	return f.cred, nil
}

func TestOpenCredentialValidation(t *testing.T) {
	req := executor.Request{Target: "10.0.0.20", CredentialAlias: "win-cred"}
	cases := []struct {
		name string
		opts Options
		req  executor.Request
	}{
		{"no provider", Options{}, req},
		{"empty alias", Options{Credentials: fakeProvider{}}, executor.Request{Target: "10.0.0.20"}},
		{"lookup error", Options{Credentials: fakeProvider{err: errors.New("missing")}}, req},
		{"unsupported type", Options{Credentials: fakeProvider{cred: Credential{Type: "ssh_password", Username: "u",
			Secret: []byte("s")}}}, req},
		{"empty username", Options{Credentials: fakeProvider{cred: Credential{Type: CredentialWinRMPassword,
			Secret: []byte("s")}}}, req},
		{"empty password", Options{Credentials: fakeProvider{cred: Credential{Type: CredentialWinRMPassword,
			Username: "u"}}}, req},
	}
	for _, tc := range cases {
		_, err := New(tc.opts).Open(context.Background(), tc.req)
		if err == nil {
			t.Fatalf("%s: expected error", tc.name)
		}
		var reasoned executor.ReasonedError
		if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonCredentialInvalid {
			t.Fatalf("%s: expected credential_invalid, got %v", tc.name, err)
		}
	}
}

func TestEndpointsForTarget(t *testing.T) {
	bare := endpointsForTarget("10.0.0.20")
	if len(bare) != 2 || bare[0].port != 5985 || bare[0].https || bare[1].port != 5986 || !bare[1].https {
		t.Fatalf("unexpected bare endpoints: %+v", bare)
	}
	httpsOnly := endpointsForTarget("10.0.0.20:5986")
	if len(httpsOnly) != 1 || !httpsOnly[0].https || httpsOnly[0].host != "10.0.0.20" {
		t.Fatalf("unexpected https endpoint: %+v", httpsOnly)
	}
	custom := endpointsForTarget("10.0.0.20:6000")
	if len(custom) != 1 || custom[0].port != 6000 || custom[0].https {
		t.Fatalf("unexpected custom endpoint: %+v", custom)
	}
}

type fakePSRunner struct {
	fn    func(ctx context.Context, command string) (string, string, int, error)
	calls int
}

func (f *fakePSRunner) RunPSWithContextWithString(ctx context.Context, command string, _ string) (string, string, int, error) {
	f.calls++
	return f.fn(ctx, command)
}

func TestWinRMSessionFallbackAndErrorClassification(t *testing.T) {
	ctx := context.Background()
	refused := errors.New("unknown error Post \"http://10.0.0.20:5985/wsman\": dial tcp 10.0.0.20:5985: connect: connection refused")
	first := &fakePSRunner{fn: func(context.Context, string) (string, string, int, error) {
		return "", "", 1, refused
	}}
	second := &fakePSRunner{fn: func(context.Context, string) (string, string, int, error) {
		return "ok-output", "", 0, nil
	}}
	session := &winrmSession{runners: []psRunner{first, second}, active: -1}
	result, err := session.Exec(ctx, "Get-Process", false)
	if err != nil || string(result.Stdout) != "ok-output" {
		t.Fatalf("expected fallback success, got %q %v", result.Stdout, err)
	}
	if session.active != 1 {
		t.Fatalf("expected active endpoint 1, got %d", session.active)
	}
	before := first.calls
	if _, err := session.Exec(ctx, "Get-Process", false); err != nil || first.calls != before {
		t.Fatalf("expected sticky active endpoint, first calls=%d err=%v", first.calls, err)
	}

	bothRefused := &winrmSession{runners: []psRunner{
		&fakePSRunner{fn: func(context.Context, string) (string, string, int, error) { return "", "", 1, refused }},
		&fakePSRunner{fn: func(context.Context, string) (string, string, int, error) { return "", "", 1, refused }},
	}, active: -1}
	_, err = bothRefused.Exec(ctx, "Get-Process", false)
	var reasoned executor.ReasonedError
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonWinRMDisabled {
		t.Fatalf("expected winrm_disabled, got %v", err)
	}

	authRunner := &fakePSRunner{fn: func(context.Context, string) (string, string, int, error) {
		return "", "", 1, errors.New("http error 401: Unauthorized")
	}}
	authSession := &winrmSession{runners: []psRunner{authRunner, second}, active: -1}
	_, err = authSession.Exec(ctx, "Get-Process", false)
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonCredentialInvalid {
		t.Fatalf("expected credential_invalid, got %v", err)
	}
	if authRunner.calls != 1 || second.calls != 2 {
		t.Fatalf("auth failure must not fallback to https: calls=%d/%d", authRunner.calls, second.calls)
	}

	timeoutSession := &winrmSession{runners: []psRunner{
		&fakePSRunner{fn: func(context.Context, string) (string, string, int, error) {
			return "", "", 1, context.DeadlineExceeded
		}},
	}, active: -1}
	_, err = timeoutSession.Exec(ctx, "Get-Process", false)
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonConnectTimeout {
		t.Fatalf("expected connect_timeout, got %v", err)
	}
}

func TestWrappedWinRMAuthenticationFailure(t *testing.T) {
	err := &url.Error{Op: "Post", URL: "http://host:5985/wsman", Err: errors.New("ntlm: negotiation returned HTTP 401")}
	if got := reasonOf(classifyWinRMError(context.Background(), err)); got != executor.ReasonCredentialInvalid {
		t.Fatalf("authentication classified as %v", got)
	}
}

func TestWinRMClassificationPermissionDenied(t *testing.T) {
	runner := &fakePSRunner{fn: func(context.Context, string) (string, string, int, error) {
		return "", "", 1, os.ErrPermission
	}}
	session := &winrmSession{runners: []psRunner{runner}, active: -1}
	_, err := session.Exec(context.Background(), "Get-Process", false)
	var reasoned executor.ReasonedError
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonPermissionDenied {
		t.Fatalf("expected permission_denied, got %v", err)
	}
}

func TestParseHelpers(t *testing.T) {
	servers := parseWindowsNTP("time.windows.com,0x9 10.0.0.2,0x9")
	if len(servers) != 2 || servers[0] != "time.windows.com" || servers[1] != "10.0.0.2" {
		t.Fatalf("parseWindowsNTP = %v", servers)
	}
	if got := normalizeArch("64-bit"); got != "amd64" {
		t.Fatalf("normalizeArch = %q", got)
	}
	if got := parseWindowsDate(json.RawMessage(`"/Date(1811851200000)/"`)); got != "2027-06-01T12:00:00Z" {
		t.Fatalf("parseWindowsDate = %q", got)
	}
	if got := parseWindowsDate(json.RawMessage(`"2027-06-01T12:00:00"`)); got != "2027-06-01T12:00:00Z" {
		t.Fatalf("parseWindowsDate iso = %q", got)
	}
	domains := parseDnsNames(json.RawMessage(`[{"Unicode":"a.example.com"},{"Unicode":"b.example.com"}]`))
	if len(domains) != 2 || !strings.EqualFold(domains[0], "a.example.com") {
		t.Fatalf("parseDnsNames = %v", domains)
	}
}

// batchFixtureRunner 模拟本机 Agent 的 BatchCommandRunner：所有配置命令一次批量执行。
type batchFixtureRunner struct {
	fixture         *fixtureRunner
	batchCalls      int
	individualCalls int
	failBatch       bool
}

func (b *batchFixtureRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	b.individualCalls++
	return b.fixture.Run(ctx, command, sudo)
}

func (b *batchFixtureRunner) RunBatch(_ context.Context, commands []string) (map[string]executor.CommandResult, error) {
	b.batchCalls++
	if b.failBatch {
		return nil, errors.New("batch unavailable")
	}
	out := make(map[string]executor.CommandResult, len(commands))
	for _, command := range commands {
		if err := whitelist.Check("windows", command, false); err != nil {
			return nil, err
		}
		res, ok := b.fixture.commands[command]
		if !ok {
			out[command] = executor.CommandResult{Stderr: []byte("The term is not recognized as a cmdlet\n"), ExitCode: 1}
			continue
		}
		out[command] = executor.CommandResult{Stdout: []byte(res.Stdout), Stderr: []byte(res.Stderr), ExitCode: res.Exit}
	}
	return out, nil
}

// 支持批量执行器时一轮配置采集只调用一次 RunBatch，且 payload 与逐条执行逐字节一致；
// 批量失败时自动回退逐条执行，不丢采集项。
func TestCollectUsesBatchRunnerAndMatchesIndividualResult(t *testing.T) {
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	for _, version := range []string{"windows2012r2", "windows2016", "windows2019", "windows2022"} {
		t.Run(version, func(t *testing.T) {
			file := loadFixture(t, version)
			individual := &fixtureRunner{commands: file.Commands}
			batch := &batchFixtureRunner{fixture: individual}
			collector := New(Options{Now: func() time.Time { return fixed }})
			req := executor.Request{Target: "10.0.0.20", TaskID: "t1", Operator: "user-1"}

			want, err := collector.Collect(context.Background(), req, nil, individual)
			if err != nil {
				t.Fatalf("individual collect: %v", err)
			}
			got, err := collector.Collect(context.Background(), req, nil, batch)
			if err != nil {
				t.Fatalf("batch collect: %v", err)
			}
			if batch.batchCalls != 1 || batch.individualCalls != 0 {
				t.Fatalf("batchCalls=%d individualCalls=%d, want 1/0", batch.batchCalls, batch.individualCalls)
			}
			if string(got.Hosts[0].PayloadJSON) != string(want.Hosts[0].PayloadJSON) {
				t.Fatalf("batch payload differs from individual payload")
			}
			if len(got.Connections) != len(want.Connections) {
				t.Fatalf("connections differ: batch=%d individual=%d", len(got.Connections), len(want.Connections))
			}

			// 批量失败：回退逐条执行，仍得到完整 payload。
			failing := &batchFixtureRunner{fixture: individual, failBatch: true}
			fallback, err := collector.Collect(context.Background(), req, nil, failing)
			if err != nil {
				t.Fatalf("fallback collect: %v", err)
			}
			if failing.batchCalls != 1 || failing.individualCalls == 0 {
				t.Fatalf("fallback did not run individual commands: batch=%d individual=%d",
					failing.batchCalls, failing.individualCalls)
			}
			if string(fallback.Hosts[0].PayloadJSON) != string(want.Hosts[0].PayloadJSON) {
				t.Fatalf("fallback payload differs from individual payload")
			}
		})
	}
}

func TestAgentRetainsProcessAndNumericTCPWhenOSQueryFails(t *testing.T) {
	file := loadFixture(t, "windows2019")
	file.Commands[CmdOS] = fixtureResult{Exit: 1}
	file.Commands[CmdTCP] = fixtureResult{Stdout: `[{"State":2,"LocalPort":443,"OwningProcess":1000},
		{"State":5,"RemotePort":8443,"OwningProcess":1000}]`}
	runner := &batchFixtureRunner{fixture: &fixtureRunner{commands: file.Commands}}
	result, err := New(Options{Source: "agent"}).Collect(context.Background(),
		executor.Request{Target: "10.0.0.20"}, nil, runner)
	if err != nil || len(result.Hosts) != 1 || runner.individualCalls != 0 {
		t.Fatalf("partial batch failed: hosts=%d retries=%d err=%v", len(result.Hosts), runner.individualCalls, err)
	}
	var payload Payload
	if err := json.Unmarshal(result.Hosts[0].PayloadJSON, &payload); err != nil {
		t.Fatal(err)
	}
	if len(payload.Software.Processes) == 0 || len(payload.Network.ListeningPorts) == 0 ||
		payload.Network.ListeningPorts[0].Port != 443 || len(payload.Network.Connections) != 1 ||
		payload.Network.Connections[0].State != "established" {
		t.Fatal("missing processes, numeric TCP listener or established connection")
	}
}
