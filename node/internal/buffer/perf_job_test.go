package buffer

import (
	"bytes"
	"testing"
	"time"
)

func TestPerfSamplerJobPersistence(t *testing.T) {
	dir := t.TempDir()
	fixed := time.Unix(1700000000, 0).UTC()
	queue, err := Open(dir, Options{Now: func() time.Time { return fixed }})
	if err != nil {
		t.Fatalf("open queue: %v", err)
	}
	if err := queue.SavePerfSamplerJob("sampling-1", []byte(`{"status":"running"}`), fixed); err != nil {
		t.Fatalf("save job: %v", err)
	}
	if err := queue.SavePerfSamplerJob("sampling-2", []byte(`{"status":"stopped"}`), fixed.Add(time.Second)); err != nil {
		t.Fatalf("save second job: %v", err)
	}
	if err := queue.SavePerfSamplerJob("sampling-1", []byte(`{"status":"degraded"}`), fixed.Add(2*time.Second)); err != nil {
		t.Fatalf("update job: %v", err)
	}
	if err := queue.Close(); err != nil {
		t.Fatalf("close queue: %v", err)
	}

	reopened, err := Open(dir, Options{})
	if err != nil {
		t.Fatalf("reopen queue: %v", err)
	}
	defer func() { _ = reopened.Close() }()
	records, err := reopened.LoadPerfSamplerJobs()
	if err != nil {
		t.Fatalf("load jobs: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("loaded %d jobs, want 2", len(records))
	}
	if records[0].SamplingID != "sampling-2" || records[1].SamplingID != "sampling-1" {
		t.Fatalf("unexpected order: %+v", records)
	}
	if !bytes.Equal(records[1].Payload, []byte(`{"status":"degraded"}`)) {
		t.Fatalf("updated payload = %s", records[1].Payload)
	}
	if !records[1].UpdatedAt.Equal(fixed.Add(2 * time.Second)) {
		t.Fatalf("updated_at = %s", records[1].UpdatedAt)
	}
	if err := reopened.DeletePerfSamplerJob("sampling-2"); err != nil {
		t.Fatalf("delete job: %v", err)
	}
	records, err = reopened.LoadPerfSamplerJobs()
	if err != nil {
		t.Fatalf("load after delete: %v", err)
	}
	if len(records) != 1 || records[0].SamplingID != "sampling-1" {
		t.Fatalf("unexpected jobs after delete: %+v", records)
	}
	if err := reopened.SavePerfSamplerJob("", []byte("x"), fixed); err == nil {
		t.Fatal("expected error for empty sampling_id")
	}
	if err := reopened.SavePerfSamplerJob("sampling-3", nil, fixed); err == nil {
		t.Fatal("expected error for empty payload")
	}
}
