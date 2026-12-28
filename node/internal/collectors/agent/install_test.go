package agent

import "testing"

func TestCheckOSSupport(t *testing.T) {
	cases := []struct {
		name      string
		osName    string
		osVersion string
		arch      string
		want      bool
	}{
		{"centos 6 unsupported", "CentOS", "6.10", "x86_64", false},
		{"centos 6 inline unsupported", "CentOS Linux 6", "", "x86_64", false},
		{"centos 7 supported", "CentOS", "7.9", "x86_64", true},
		{"rhel 6 unsupported", "Red Hat Enterprise Linux", "6.9", "x86_64", false},
		{"rhel 8 supported", "RHEL", "8.8", "x86_64", true},
		{"win 2008 r2 unsupported", "Windows Server 2008 R2", "6.1", "x86_64", false},
		{"win 2008 unsupported", "Windows Server", "2008", "x86_64", false},
		{"win 2012 unsupported", "Windows Server 2012", "6.2.9200", "x86_64", false},
		{"win arm64 unsupported", "Windows Server 2022", "10.0", "arm64", false},
		{"win 2012 r2 supported", "Windows Server 2012 R2", "6.3", "x86_64", true},
		{"win 2022 supported", "Windows Server 2022", "10.0", "x86_64", true},
		{"32bit i686 unsupported", "Ubuntu", "22.04", "i686", false},
		{"32bit x86 unsupported", "Debian", "11", "x86", false},
		{"ubuntu 22.04 arm64 supported", "Ubuntu", "22.04", "arm64", true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := CheckOSSupport(tc.osName, tc.osVersion, tc.arch)
			if got.Supported != tc.want {
				t.Fatalf("CheckOSSupport(%q, %q, %q) = %+v, want supported=%v", tc.osName, tc.osVersion, tc.arch, got, tc.want)
			}
		})
	}
}

func TestParseCapabilitiesAndPlanInstall(t *testing.T) {
	fallbackJSON := []byte(`{"mode":"poll","fallback":true,"kernel_release":"3.10.0","fallback_reason":"kernel < 4.18"}`)
	caps, err := ParseCapabilitiesJSON(fallbackJSON)
	if err != nil {
		t.Fatalf("ParseCapabilitiesJSON failed: %v", err)
	}
	if caps.Mode != ModePoll || !caps.Fallback {
		t.Fatalf("unexpected caps: %+v", caps)
	}
	dec := PlanInstall("CentOS", "7.9", "x86_64", &caps)
	if dec.Action != InstallActionInstall || !dec.Fallback || dec.Flag != FlagIncompleteDependency {
		t.Fatalf("unexpected fallback decision: %+v", dec)
	}

	skip := PlanInstall("CentOS", "6.10", "x86_64", &caps)
	if skip.Action != InstallActionSkipAgentless || skip.Supported {
		t.Fatalf("expected skip_agentless for CentOS 6, got %+v", skip)
	}

	ebpfJSON := []byte(`{"mode":"ebpf+poll","fallback":false,"kernel_release":"5.15.0"}`)
	ebpfCaps, err := ParseCapabilitiesJSON(ebpfJSON)
	if err != nil {
		t.Fatalf("ParseCapabilitiesJSON ebpf failed: %v", err)
	}
	okDec := PlanInstall("Ubuntu", "22.04", "x86_64", &ebpfCaps)
	if okDec.Action != InstallActionInstall || okDec.Fallback || okDec.Flag != "" {
		t.Fatalf("unexpected ok decision: %+v", okDec)
	}
}
