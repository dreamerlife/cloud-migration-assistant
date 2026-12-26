package windows

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"cma/node/internal/executor"
)

func TestCollectUsesConfiguredSource(t *testing.T) {
	file := loadFixture(t, "windows2022")
	runner := &fixtureRunner{commands: file.Commands}
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	c := New(Options{Source: "agent", Now: func() time.Time { return fixed }})
	result, err := c.Collect(context.Background(), executor.Request{Target: "10.0.0.20"}, nil, runner)
	if err != nil {
		t.Fatalf("collect failed: %v", err)
	}
	if len(result.Hosts) != 1 {
		t.Fatalf("hosts = %d, want 1", len(result.Hosts))
	}
	host := result.Hosts[0]
	if host.Source != "agent" {
		t.Fatalf("host source = %q, want agent", host.Source)
	}
	var payload Payload
	if err := json.Unmarshal(host.PayloadJSON, &payload); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	if payload.Source != "agent" {
		t.Fatalf("payload source = %q, want agent", payload.Source)
	}
}

func TestProcessOwnerAndPermissionGap(t *testing.T) {
	file := loadFixture(t, "windows2012r2")
	file.Commands[CmdProcess] = fixtureResult{Stdout: `[{"ProcessId":1,"Name":"svc","User":"DOMAIN\\alice"},{"ProcessId":2,"Name":"other","User":null}]`}
	result, err := New(Options{Source: "agent"}).Collect(context.Background(), executor.Request{}, nil, &fixtureRunner{commands: file.Commands})
	if err != nil {
		t.Fatal(err)
	}
	var p Payload
	if err := json.Unmarshal(result.Hosts[0].PayloadJSON, &p); err != nil {
		t.Fatal(err)
	}
	if p.Software.Processes[0].User != `DOMAIN\alice` || p.Software.Processes[1].User != "" {
		t.Fatal("owner mismatch")
	}
	for _, gap := range p.Gaps {
		if gap.Item == "process_owner" {
			return
		}
	}
	t.Fatal("missing process_owner gap")
}

func TestAgentUDPGap(t *testing.T) {
	file := loadFixture(t, "windows2022")
	result, err := New(Options{Source: "agent", UDPRemoteMissing: true}).Collect(context.Background(), executor.Request{}, nil, &fixtureRunner{commands: file.Commands})
	if err != nil {
		t.Fatal(err)
	}
	var payload Payload
	if err := json.Unmarshal(result.Hosts[0].PayloadJSON, &payload); err != nil {
		t.Fatal(err)
	}
	for _, gap := range payload.Gaps {
		if gap.Item == "udp_remote" && gap.Reason != "" {
			return
		}
	}
	t.Fatal("missing UDP gap")
}
