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
