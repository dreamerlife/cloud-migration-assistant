package main

import (
	"testing"
	"time"

	"cma/node/internal/buffer"
	"cma/node/internal/collectors/agent"
	"cma/node/internal/config"
	nodev1 "cma/node/internal/pb/nodev1"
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

// 控制指令被节点拒单（无活跃实例/参数无效等）时必须直接入队 ok=false 的回执，不得静默丢弃。
func TestRejectedControlEnqueuesExplicitFailureResult(t *testing.T) {
	queue, err := buffer.Open(t.TempDir(), buffer.Options{})
	if err != nil {
		t.Fatalf("open queue: %v", err)
	}
	defer func() { _ = queue.Close() }()
	now := time.Unix(1_800_000_000, 0)
	control := &nodev1.AgentControlRequest{HostIp: "10.0.0.5", Action: "uninstall",
		ControlId: "ctl-reject", IssuedAt: now.Unix(), ExpiresAt: now.Add(time.Minute).Unix()}

	handleAgentControlRequest(queue, nil, control)
	handleAgentControlRequest(queue, agent.NewAgentServer(agent.AgentServerOptions{Now: func() time.Time { return now }}), control)

	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("pending: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("queued records = %d, want 2 explicit rejection results", len(records))
	}
	if cr := records[0].Body.GetAgentControlResult(); cr == nil || cr.GetOk() ||
		cr.GetError() != "当前采集节点未启用 Agent 服务" || cr.GetControlId() != "ctl-reject" {
		t.Fatalf("unexpected rejection result for disabled server: %+v", cr)
	}
	if cr := records[1].Body.GetAgentControlResult(); cr == nil || cr.GetOk() ||
		cr.GetError() != "目标主机没有在线的 Agent 实例" || cr.GetHostIp() != "10.0.0.5" {
		t.Fatalf("unexpected rejection result for no active instance: %+v", cr)
	}
}
