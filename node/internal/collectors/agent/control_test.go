package agent

import (
	"os"
	"path/filepath"
	"testing"
)

func TestBoundedQueue(t *testing.T) {
	q := NewBoundedQueue[int](3)
	q.Push(1)
	q.Push(2)
	q.Push(3)
	q.Push(4)
	if q.Dropped() != 1 {
		t.Fatalf("dropped = %d, want 1", q.Dropped())
	}
	if q.Len() != 3 {
		t.Fatalf("len = %d, want 3", q.Len())
	}
	items := q.Drain()
	if len(items) != 3 || items[0] != 2 || items[1] != 3 || items[2] != 4 {
		t.Fatalf("drained = %v, want [2 3 4]", items)
	}
}

func TestControlHandler(t *testing.T) {
	dir := t.TempDir()
	workDir := filepath.Join(dir, "agent-work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	stopped := 0
	h := &ControlHandler{
		WorkDir: workDir,
		OnStop:  func() { stopped++ },
	}
	if err := h.Handle(ControlActionStop); err != nil {
		t.Fatalf("stop: %v", err)
	}
	if stopped != 1 {
		t.Fatalf("stopped = %d, want 1", stopped)
	}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatalf("uninstall: %v", err)
	}
	if stopped != 2 {
		t.Fatalf("stopped = %d, want 2", stopped)
	}
	if _, err := os.Stat(workDir); !os.IsNotExist(err) {
		t.Fatalf("workDir still exists after uninstall")
	}
	if err := h.Handle("unknown"); err == nil {
		t.Fatalf("expected error for unknown action")
	}
}

func TestControlHandlerUninstallRemovesServiceUnit(t *testing.T) {
	dir := t.TempDir()
	workDir := filepath.Join(dir, "work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	unit := filepath.Join(dir, "cma-agent.service")
	if err := os.WriteFile(unit, []byte("[Unit]\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	stopped := 0
	reloaded := 0
	h := &ControlHandler{
		WorkDir:     workDir,
		ServiceUnit: unit,
		OnStop:      func() { stopped++ },
		ReloadService: func() error {
			reloaded++
			return nil
		},
	}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatalf("uninstall: %v", err)
	}
	if stopped != 1 || reloaded != 1 {
		t.Fatalf("stopped=%d reloaded=%d, want 1/1", stopped, reloaded)
	}
	if _, err := os.Stat(workDir); !os.IsNotExist(err) {
		t.Fatalf("workDir still exists")
	}
	if _, err := os.Stat(unit); !os.IsNotExist(err) {
		t.Fatalf("service unit still exists")
	}
}
