package whitelist

import (
	"errors"
	"testing"
)

func TestLinuxExactMatch(t *testing.T) {
	allowed := []string{
		"hostname",
		"uname -a",
		"cat /proc/meminfo",
		"ps -eo pid,user,comm,args",
		"systemctl list-units --type=service --no-pager",
	}
	for _, cmd := range allowed {
		if err := Check(OSLinux, cmd, false); err != nil {
			t.Fatalf("expected allowed %q, got %v", cmd, err)
		}
		if !Allowed(OSLinux, cmd, false) {
			t.Fatalf("Allowed wrapper mismatch for %q", cmd)
		}
	}
}

func TestLinuxRejectsPrefixExtraShellAndWrites(t *testing.T) {
	denied := []string{
		"rm -rf /",
		"cat /etc/passwd",
		"cat /proc/meminfo extra",
		"cat /proc/meminfo; rm -rf /",
		"hostname && id",
		"hostname | cat",
		"hostname > /tmp/x",
		"sh -c 'hostname'",
		"bash -c id",
		"cat /proc/1/cmdline",
		"echo $(hostname)",
		"hostname\nrm -rf /",
		"",
		"   ",
	}
	for _, cmd := range denied {
		err := Check(OSLinux, cmd, false)
		if !errors.Is(err, ErrDenied) {
			t.Fatalf("expected ErrDenied for %q, got %v", cmd, err)
		}
	}
}

func TestSudoOnlyPrdFourCommands(t *testing.T) {
	allowed := []string{
		"ss -tunap",
		"netstat -tunap",
		"lsof -i -n -P",
		"cat /proc/1234/cmdline",
	}
	for _, cmd := range allowed {
		if err := Check(OSLinux, cmd, true); err != nil {
			t.Fatalf("expected sudo allowed %q, got %v", cmd, err)
		}
	}
	denied := []string{
		"rm -rf /",
		"cat /proc/meminfo",
		"cat /proc/../cmdline",
		"cat /proc/abc/cmdline",
		"cat /proc/1/environ",
		"cat /proc/1/cmdline; id",
		"cat /proc/1/cmdline extra",
		"sudo ss -tunap",
		"ss -tunap -p",
	}
	for _, cmd := range denied {
		if err := Check(OSLinux, cmd, true); !errors.Is(err, ErrDenied) {
			t.Fatalf("expected sudo denied %q, got %v", cmd, err)
		}
	}
	if err := Check(OSWindows, "ss -tunap", true); !errors.Is(err, ErrDenied) {
		t.Fatalf("sudo on windows must be denied, got %v", err)
	}
}

func TestWindowsExactMatchAndRejections(t *testing.T) {
	allowed := []string{
		"Get-CimInstance Win32_OperatingSystem",
		`Get-Counter '\Processor(_Total)\% Processor Time'`,
		`Get-ItemProperty HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*`,
	}
	for _, cmd := range allowed {
		if err := Check(OSWindows, cmd, false); err != nil {
			t.Fatalf("expected windows allowed %q, got %v", cmd, err)
		}
	}
	denied := []string{
		"Get-Process | Stop-Process",
		"Get-Process; Remove-Item C:\\x",
		"Remove-Item C:\\x",
		"Get-CimInstance Win32_OperatingSystem extra",
		"powershell -Command Get-Process",
		"hostname",
	}
	for _, cmd := range denied {
		if err := Check(OSWindows, cmd, false); !errors.Is(err, ErrDenied) {
			t.Fatalf("expected windows denied %q, got %v", cmd, err)
		}
	}
}

func TestUnknownOSAndUnclosedQuoteDenied(t *testing.T) {
	if err := Check("darwin", "hostname", false); !errors.Is(err, ErrDenied) {
		t.Fatalf("unknown os must be denied, got %v", err)
	}
	if err := Check(OSLinux, "cat '/etc/os-release", false); !errors.Is(err, ErrDenied) {
		t.Fatalf("unterminated quote must be denied, got %v", err)
	}
}
