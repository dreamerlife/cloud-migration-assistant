package linux

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"net"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"syscall"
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
	if err := whitelist.Check("linux", command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	key := command
	if sudo {
		if _, ok := f.commands["sudo:"+command]; ok {
			key = "sudo:" + command
		}
	}
	f.executed = append(f.executed, key)
	res, ok := f.commands[key]
	if !ok {
		return executor.CommandResult{Stderr: []byte("sh: command not found\n"), ExitCode: 127}, nil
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

func TestSnapshotsFourDistros(t *testing.T) {
	distros := []string{"centos7", "rhel8", "ubuntu2204", "openeuler2203"}
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	for _, distro := range distros {
		t.Run(distro, func(t *testing.T) {
			file := loadFixture(t, distro)
			runner := &fixtureRunner{commands: file.Commands}
			collector := New(Options{Now: func() time.Time { return fixed }})
			result, err := collector.Collect(context.Background(),
				executor.Request{Target: "10.0.0.5", TaskID: "t1", Operator: "user-1"}, nil, runner)
			if err != nil {
				t.Fatalf("collect failed: %v", err)
			}
			if len(result.Hosts) != 1 {
				t.Fatalf("expected 1 host, got %d", len(result.Hosts))
			}
			host := result.Hosts[0]
			if host.IP != "10.0.0.5" || host.Source != "ssh" || host.Hostname != "web-01" {
				t.Fatalf("unexpected host record: %+v", host)
			}
			if !host.CollectedAt.Equal(fixed) {
				t.Fatalf("collected_at = %s", host.CollectedAt)
			}
			if len(result.Connections) == 0 {
				t.Fatal("expected connections in collect result")
			}

			var payload Payload
			if err := json.Unmarshal(host.PayloadJSON, &payload); err != nil {
				t.Fatalf("unmarshal payload: %v", err)
			}
			assertPayloadComplete(t, distro, payload)

			actual, err := json.MarshalIndent(payload, "", "  ")
			if err != nil {
				t.Fatal(err)
			}
			actual = append(actual, '\n')
			expectedPath := filepath.Join("testdata", distro+".expected.json")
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
			if !bytes.Equal(actual, expected) {
				t.Fatalf("snapshot mismatch for %s\nactual:\n%s\nexpected:\n%s", distro, actual, expected)
			}
		})
	}
}

func assertPayloadComplete(t *testing.T, distro string, p Payload) {
	t.Helper()
	if p.SchemaVersion != SchemaVersion || p.Source != "ssh" {
		t.Fatalf("unexpected header: %+v", p)
	}
	if p.System.Hostname != "web-01" || p.System.OSName == "" || p.System.Kernel == "" ||
		p.System.Arch == "" || p.System.CPUModel == "" || p.System.Timezone != "Asia/Shanghai" ||
		len(p.System.NTPServers) == 0 {
		t.Fatalf("system incomplete: %+v", p.System)
	}
	if p.Resources.VCPU != 2 || p.Resources.MemBytes != 16316408*1024 ||
		len(p.Resources.Disks) < 3 || len(p.Resources.Partitions) < 2 {
		t.Fatalf("resources incomplete: %+v", p.Resources)
	}
	if len(p.Network.Interfaces) < 2 || len(p.Network.Routes) < 1 || len(p.Network.DNSServers) != 2 ||
		len(p.Network.ListeningPorts) == 0 || len(p.Network.Connections) == 0 {
		t.Fatalf("network incomplete: %+v", p.Network)
	}
	if len(p.Software.Packages) < 3 || len(p.Software.Processes) < 4 || len(p.Software.Services) != 3 ||
		len(p.Software.Autostart) != 3 || len(p.Software.ScheduledTasks) < 3 {
		t.Fatalf("software incomplete: %+v", p.Software)
	}
	if len(p.Storage.Mounts) != 2 || len(p.Web) != 2 || len(p.Certificates) == 0 {
		t.Fatalf("storage/web/certificates incomplete: %+v %+v %+v", p.Storage, p.Web, p.Certificates)
	}
	cert := p.Certificates[0]
	if len(cert.Domains) == 0 || cert.NotAfter != "2027-06-01T12:00:00Z" || cert.Subject == "" {
		t.Fatalf("certificate incomplete: %+v", cert)
	}
	if distro != "centos7" && len(cert.Domains) < 2 {
		t.Fatalf("expected SAN domains on %s: %+v", distro, cert)
	}
	if p.Web[0].Type != "nginx" || !p.Web[0].Available || len(p.Web[0].ServerNames) == 0 ||
		len(p.Web[0].Listen) == 0 || len(p.Web[0].Certificates) == 0 {
		t.Fatalf("nginx web config incomplete: %+v", p.Web[0])
	}
	switch distro {
	case "centos7":
		if p.System.OSID != "centos" || p.Software.Packages[0].Source != "rpm" {
			t.Fatalf("centos7 metadata mismatch: %+v %+v", p.System, p.Software.Packages[0])
		}
		if !hasGap(p, "network_process") {
			t.Fatalf("centos7 should record network_process gap: %+v", p.Gaps)
		}
		if p.Network.Interfaces[0].Name != "lo" || len(p.Network.Interfaces[1].Addresses) == 0 {
			t.Fatalf("centos7 ip text fallback failed: %+v", p.Network.Interfaces)
		}
	case "rhel8":
		if p.System.OSID != "rhel" || hasGap(p, "network_process") {
			t.Fatalf("rhel8 unexpected gaps/os: %+v %+v", p.System, p.Gaps)
		}
		if p.Network.Connections[0].Process != "sshd" {
			t.Fatalf("rhel8 sudo ss should provide process: %+v", p.Network.Connections)
		}
		if p.Web[1].Available {
			t.Fatalf("rhel8 httpd should be unavailable: %+v", p.Web[1])
		}
	case "ubuntu2204":
		if p.System.OSID != "ubuntu" || p.Software.Packages[0].Source != "dpkg" {
			t.Fatalf("ubuntu metadata mismatch: %+v %+v", p.System, p.Software.Packages[0])
		}
		if !p.Web[1].Available {
			t.Fatalf("ubuntu httpd should be available: %+v", p.Web[1])
		}
	case "openeuler2203":
		if strings.ToLower(p.System.OSID) != "openeuler" || p.Software.Packages[0].Source != "rpm" {
			t.Fatalf("openeuler metadata mismatch: %+v", p.System)
		}
	}
}

func hasGap(p Payload, item string) bool {
	for _, gap := range p.Gaps {
		if gap.Item == item {
			return true
		}
	}
	return false
}

type fakeProvider struct {
	cred Credential
	err  error
}

func (f fakeProvider) Lookup(alias string) (Credential, error) {
	if f.err != nil {
		return Credential{}, f.err
	}
	return f.cred, nil
}

func TestOpenCredentialValidation(t *testing.T) {
	ctx := context.Background()
	req := executor.Request{Target: "10.0.0.5", CredentialAlias: "prod-ssh"}

	cases := []struct {
		name string
		opts Options
		req  executor.Request
	}{
		{"no provider", Options{}, req},
		{"empty alias", Options{Credentials: fakeProvider{}}, executor.Request{Target: "10.0.0.5"}},
		{"lookup error", Options{Credentials: fakeProvider{err: errors.New("missing")}}, req},
		{"unsupported type", Options{Credentials: fakeProvider{cred: Credential{Type: "winrm_password", Username: "u",
			Secret: []byte("s")}}}, req},
		{"empty username", Options{Credentials: fakeProvider{cred: Credential{Type: CredentialSSHPassword,
			Secret: []byte("s")}}}, req},
		{"empty password", Options{Credentials: fakeProvider{cred: Credential{Type: CredentialSSHPassword,
			Username: "u"}}}, req},
		{"bad key", Options{Credentials: fakeProvider{cred: Credential{Type: CredentialSSHKey, Username: "u",
			Secret: []byte("not-a-key")}}}, req},
	}
	for _, tc := range cases {
		_, err := New(tc.opts).Open(ctx, tc.req)
		if err == nil {
			t.Fatalf("%s: expected error", tc.name)
		}
		var reasoned executor.ReasonedError
		if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonCredentialInvalid {
			t.Fatalf("%s: expected credential_invalid, got %v", tc.name, err)
		}
	}
}

func TestClassifyDialError(t *testing.T) {
	ctx := context.Background()
	if got := classifyDialError(ctx, context.DeadlineExceeded); !strings.Contains(got.Error(), "deadline") {
		t.Fatalf("unexpected timeout error: %v", got)
	}
	var reasoned executor.ReasonedError
	if errors.As(classifyDialError(ctx, errors.New("ssh: unable to authenticate, attempted methods")), &reasoned) {
		if reasoned.FailureReason() != executor.ReasonCredentialInvalid {
			t.Fatalf("auth classification = %s", reasoned.FailureReason())
		}
	} else {
		t.Fatal("expected reasoned auth error")
	}
	if errors.As(classifyDialError(ctx, errors.New("dial tcp: connection refused")), &reasoned) {
		if reasoned.FailureReason() != executor.ReasonNetworkUnreachable {
			t.Fatalf("network classification = %s", reasoned.FailureReason())
		}
	} else {
		t.Fatal("expected reasoned network error")
	}
}

func TestClassifyDialErrorStructured(t *testing.T) {
	ctx := context.Background()
	cases := []struct {
		name string
		err  error
		want executor.FailureReason
	}{
		{"network unreachable", &net.OpError{Op: "dial", Net: "tcp", Err: syscall.ENETUNREACH},
			executor.ReasonNetworkUnreachable},
		{"connection refused", &net.OpError{Op: "dial", Net: "tcp", Err: syscall.ECONNREFUSED},
			executor.ReasonNetworkUnreachable},
		{"unknown host key", &hostKeyError{hostname: "10.0.0.5"}, executor.ReasonPermissionDenied},
		{"permission", os.ErrPermission, executor.ReasonPermissionDenied},
		{"auth", errors.New("ssh: unable to authenticate, attempted methods"), executor.ReasonCredentialInvalid},
		{"timeout", context.DeadlineExceeded, executor.ReasonConnectTimeout},
	}
	for _, tc := range cases {
		err := classifyDialError(ctx, tc.err)
		var reasoned executor.ReasonedError
		if !errors.As(err, &reasoned) || reasoned.FailureReason() != tc.want {
			t.Fatalf("%s: got %v, want %s", tc.name, err, tc.want)
		}
	}
}

type commandFunc func(ctx context.Context, command string, sudo bool) (executor.CommandResult, error)

func (f commandFunc) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	return f(ctx, command, sudo)
}

func TestCollectUnsupportedOS(t *testing.T) {
	collector := New(Options{Now: time.Now})
	runner := commandFunc(func(_ context.Context, command string, _ bool) (executor.CommandResult, error) {
		if command == "uname -a" {
			return executor.CommandResult{Stdout: []byte("MINGW64_NT-10.0 host 3.4.10 x86_64 Msys")}, nil
		}
		return executor.CommandResult{}, errors.New("unexpected command")
	})
	_, err := collector.Collect(context.Background(), executor.Request{Target: "10.0.0.5"}, nil, runner)
	var reasoned executor.ReasonedError
	if !errors.As(err, &reasoned) || reasoned.FailureReason() != executor.ReasonOSUnsupported {
		t.Fatalf("expected os_unsupported, got %v", err)
	}
}

func TestParseHelpers(t *testing.T) {
	kernel, arch := parseUname("Linux web-01 5.15.0 x86_64 GNU/Linux")
	if kernel != "5.15.0" || arch != "x86_64" {
		t.Fatalf("parseUname = %q %q", kernel, arch)
	}
	servers, synced := parseChronyc("MS Name\n^* 10.0.0.2 2 6 377\n^+ 10.0.0.3 2 6 377\n")
	if !synced || !reflect.DeepEqual(servers, []string{"10.0.0.2", "10.0.0.3"}) {
		t.Fatalf("parseChronyc = %v %v", servers, synced)
	}
	subject, notAfter, domains := parseOpenSSL("subject=C = CN, CN = example.com\nnotAfter=Jun  1 12:00:00 2027 GMT\n")
	if subject == "" || notAfter != "2027-06-01T12:00:00Z" || !reflect.DeepEqual(domains, []string{"example.com"}) {
		t.Fatalf("parseOpenSSL = %q %q %v", subject, notAfter, domains)
	}
}
