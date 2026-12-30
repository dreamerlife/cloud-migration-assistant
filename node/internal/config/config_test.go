package config

import (
	"os"
	"path/filepath"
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
