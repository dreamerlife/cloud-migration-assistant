package main

import (
	"testing"

	"cma/node/internal/config"
)

func TestAgentInstallConsoleURLUsesConsoleHostWithoutGRPCPort(t *testing.T) {
	cfg := &config.Config{ConsoleAddr: "ec2-13-211-236-233.ap-southeast-2.compute.amazonaws.com:9090"}
	if got := agentInstallConsoleURL(cfg); got != "https://ec2-13-211-236-233.ap-southeast-2.compute.amazonaws.com" {
		t.Fatalf("agentInstallConsoleURL = %q", got)
	}
	cfg.AgentInstallConsole = "http://console.internal:8080/"
	if got := agentInstallConsoleURL(cfg); got != "http://console.internal:8080" {
		t.Fatalf("agentInstallConsoleURL explicit = %q", got)
	}
	if got := agentInstallConsoleURL(&config.Config{}); got != "" {
		t.Fatalf("agentInstallConsoleURL empty = %q", got)
	}
}

func TestAgentInstallServerAddrPrefersExplicitConfig(t *testing.T) {
	cfg := &config.Config{ConsoleAddr: "console.example.com:9090", AgentServerAddr: "172.31.39.182:8443"}
	if got := agentInstallServerAddr(cfg); got != "172.31.39.182:8443" {
		t.Fatalf("agentInstallServerAddr explicit = %q", got)
	}
	if got := agentInstallServerAddr(&config.Config{ConsoleAddr: "console.example.com:9090"}); got != "console.example.com:8443" {
		t.Fatalf("agentInstallServerAddr fallback = %q", got)
	}
}
