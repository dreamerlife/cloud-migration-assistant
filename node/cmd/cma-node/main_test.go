package main

import (
	"testing"
	"time"

	"cma/node/internal/buffer"
	"cma/node/internal/config"
	"cma/node/internal/perfsampler"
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

func TestQueuePerfJobStoreRoundTrip(t *testing.T) {
	queue, err := buffer.Open(t.TempDir(), buffer.Options{})
	if err != nil {
		t.Fatalf("open queue: %v", err)
	}
	defer func() { _ = queue.Close() }()
	store := queuePerfJobStore{queue: queue}
	updated := time.Unix(1700000000, 0).UTC()
	if err := store.SaveJob(perfsampler.StoredJob{
		SamplingID: "sampling-1", Payload: []byte(`{"sampling_id":"sampling-1"}`), UpdatedAt: updated,
	}); err != nil {
		t.Fatalf("save job: %v", err)
	}
	loaded, err := store.LoadJobs()
	if err != nil {
		t.Fatalf("load jobs: %v", err)
	}
	if len(loaded) != 1 || loaded[0].SamplingID != "sampling-1" ||
		string(loaded[0].Payload) != `{"sampling_id":"sampling-1"}` || !loaded[0].UpdatedAt.Equal(updated) {
		t.Fatalf("unexpected loaded jobs: %+v", loaded)
	}
	if err := store.DeleteJob("sampling-1"); err != nil {
		t.Fatalf("delete job: %v", err)
	}
	loaded, err = store.LoadJobs()
	if err != nil || len(loaded) != 0 {
		t.Fatalf("jobs after delete = %+v err=%v", loaded, err)
	}
}
