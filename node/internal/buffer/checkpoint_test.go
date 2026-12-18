package buffer

import (
	"reflect"
	"testing"
	"time"

	"cma/node/internal/executor"
)

func TestCheckpointPersistenceAcrossReopen(t *testing.T) {
	dir := t.TempDir()
	fixed := time.Date(2026, 12, 17, 4, 0, 0, 0, time.UTC)
	queue, err := Open(dir, Options{Now: func() time.Time { return fixed }})
	if err != nil {
		t.Fatal(err)
	}
	checkpoint := executor.Checkpoint{
		TaskID: "task-1", Completed: []string{"10.0.0.1", "10.0.0.2"}, UpdatedAt: fixed,
	}
	if err := queue.SaveCheckpoint(checkpoint); err != nil {
		t.Fatal(err)
	}
	loaded, found, err := queue.LoadCheckpoint("task-1")
	if err != nil || !found || !reflect.DeepEqual(loaded.Completed, checkpoint.Completed) {
		t.Fatalf("load checkpoint: %+v found=%v err=%v", loaded, found, err)
	}
	if _, found, err := queue.LoadCheckpoint("missing"); err != nil || found {
		t.Fatalf("missing checkpoint: found=%v err=%v", found, err)
	}
	if err := queue.Close(); err != nil {
		t.Fatal(err)
	}

	reopened, err := Open(dir, Options{Now: func() time.Time { return fixed }})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = reopened.Close() }()
	loaded, found, err = reopened.LoadCheckpoint("task-1")
	if err != nil || !found || !reflect.DeepEqual(loaded.Completed, checkpoint.Completed) {
		t.Fatalf("load checkpoint after reopen: %+v found=%v err=%v", loaded, found, err)
	}
	if err := reopened.DeleteCheckpoint("task-1"); err != nil {
		t.Fatal(err)
	}
	if _, found, err := reopened.LoadCheckpoint("task-1"); err != nil || found {
		t.Fatalf("checkpoint should be deleted: found=%v err=%v", found, err)
	}
}
