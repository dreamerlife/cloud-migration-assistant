package config

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func writeConfig(t *testing.T, content string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "node.yaml")
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestAgentAdvertiseAddrFromFileEnvFallbackAndPrecedence(t *testing.T) {
	t.Setenv("CMA_NODE_AGENT_ADVERTISE_ADDR", "198.51.100.10:8443")

	cfg, err := Load(writeConfig(t, "node_id: n-1\nconsole: console.example.com:443\n"))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.AgentAdvertiseAddr != "198.51.100.10:8443" {
		t.Fatalf("env fallback = %q", cfg.AgentAdvertiseAddr)
	}

	cfg, err = Load(writeConfig(t, "node_id: n-1\nagent_advertise_addr: 10.0.0.9:8443\n"))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.AgentAdvertiseAddr != "10.0.0.9:8443" {
		t.Fatalf("file value should override env: %q", cfg.AgentAdvertiseAddr)
	}
}

func TestAgentAdvertiseAddrEmptyWhenUnset(t *testing.T) {
	t.Setenv("CMA_NODE_AGENT_ADVERTISE_ADDR", "")
	cfg, err := Load(writeConfig(t, "node_id: n-1\n"))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.AgentAdvertiseAddr != "" {
		t.Fatalf("expected empty advertise addr, got %q", cfg.AgentAdvertiseAddr)
	}
}

func TestSelectAgentAddress(t *testing.T) {
	ip := net.ParseIP("192.168.1.21")
	other := net.ParseIP("10.10.2.5")
	ignored := []net.IP{net.IPv4zero, net.ParseIP("127.0.0.1"), net.ParseIP("169.254.1.2"), net.ParseIP("2001:db8::2")}
	if got := selectAgentAddress(ip, []net.IP{other, ip}); got != "192.168.1.21:8443" {
		t.Fatalf("route address = %q", got)
	}
	if got := selectAgentAddress(net.IPv4zero, append(ignored, other)); got != "10.10.2.5:8443" {
		t.Fatalf("single valid address = %q", got)
	}
	for _, ips := range [][]net.IP{ignored, {ip, other}} {
		if got := selectAgentAddress(net.ParseIP("127.0.0.1"), ips); got != "" {
			t.Fatalf("unexpected ambiguous address %q", got)
		}
	}
}

func TestLegacyAgentAddressMigration(t *testing.T) {
	t.Setenv("CMA_NODE_AGENT_ADVERTISE_ADDR", "")
	for _, extras := range []string{"", "agent_advertise_addr: node.lan:8443\n", "agent_advertise_addr: \n"} {
		path := writeConfig(t, "# keep\nagent_server_addr: node.lan:8443\n"+extras+"agent_install_console: https://web:7443\n")
		for range 2 {
			cfg, err := Load(path)
			if err != nil || cfg.AgentAdvertiseAddr != "node.lan:8443" || cfg.AgentInstallConsole != "https://web:7443" {
				t.Fatalf("migration failed: %v", err)
			}
			data, err := os.ReadFile(path)
			if err != nil || strings.Contains(string(data), "agent_server_addr:") || strings.Count(string(data), "agent_advertise_addr:") != 1 || !strings.Contains(string(data), "# keep") {
				t.Fatalf("migrated config: %q, %v", data, err)
			}
		}
	}
}

func TestLegacyAgentConflictPreservesOriginal(t *testing.T) {
	for _, tc := range []struct{ file, env string }{
		{"agent_advertise_addr: other:8443", ""},
		{"", "other:8443"},
		{"agent_server_addr: other:9443", ""},
		{"agent_advertise_addr: bad:99999", ""},
	} {
		t.Setenv("CMA_NODE_AGENT_ADVERTISE_ADDR", tc.env)
		content := "agent_server_addr: node.lan:8443\n" + tc.file
		path := writeConfig(t, content)
		if _, err := Load(path); err == nil {
			t.Fatal("conflict accepted")
		}
		if data, err := os.ReadFile(path); err != nil || string(data) != content {
			t.Fatal("conflicting config was modified")
		}
	}
}

func TestPrepareAgentAddressUsesOldListenerAndRespectsOff(t *testing.T) {
	cfg := Config{ConsoleAddr: "console:9090", AgentListen: "10.0.0.7:8555"}
	cfg.PrepareAgentAddress(context.Background())
	if cfg.AgentAdvertiseAddr != "10.0.0.7:8555" {
		t.Fatal(cfg.AgentAdvertiseAddr)
	}
	cfg.AgentListen = "off"
	cfg.PrepareAgentAddress(context.Background())
	if cfg.AgentAdvertiseAddr != "" {
		t.Fatal("disabled listener was advertised")
	}
}
