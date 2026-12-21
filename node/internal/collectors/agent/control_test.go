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
	configDir := filepath.Join(dir, "config")
	for _, path := range []string{workDir, configDir} {
		if err := os.MkdirAll(path, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	unit := filepath.Join(dir, "cma-agent.service")
	if err := os.WriteFile(unit, []byte("[Unit]\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	stopped := 0
	reloaded := 0
	var systemctlCalls []string
	h := &ControlHandler{
		WorkDir:     workDir,
		ConfigDir:   configDir,
		ServiceUnit: unit,
		OnStop:      func() { stopped++ },
		ReloadService: func() error {
			reloaded++
			return nil
		},
		Systemctl: func(args ...string) error {
			systemctlCalls = append(systemctlCalls, args...)
			return nil
		},
	}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatalf("uninstall: %v", err)
	}
	if stopped != 1 || reloaded != 1 {
		t.Fatalf("stopped=%d reloaded=%d, want 1/1", stopped, reloaded)
	}
	for _, path := range []string{workDir, configDir, unit} {
		if _, err := os.Stat(path); !os.IsNotExist(err) {
			t.Fatalf("%s still exists after uninstall", path)
		}
	}
	if len(systemctlCalls) == 0 || systemctlCalls[0] != "disable" {
		t.Fatalf("expected systemctl disable on uninstall, got %v", systemctlCalls)
	}
}

func TestControlHandlerStopDisablesSystemdService(t *testing.T) {
	stopped := 0
	var calls [][]string
	h := &ControlHandler{
		ServiceUnit: "/etc/systemd/system/cma-agent.service",
		OnStop:      func() { stopped++ },
		Systemctl: func(args ...string) error {
			calls = append(calls, append([]string(nil), args...))
			return nil
		},
	}
	if err := h.Handle(ControlActionStop); err != nil {
		t.Fatalf("stop: %v", err)
	}
	if stopped != 1 || len(calls) < 2 || calls[0][0] != "disable" || calls[1][0] != "stop" {
		t.Fatalf("unexpected stop behavior: stopped=%d calls=%v", stopped, calls)
	}
}
