package agent

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// Go 1.26 在 Server 2012 R2 上使用相对目录句柄递归清理时可能返回
// openfdat: invalid parameter。先按实际路径移除本测试创建的夹具，再交由 testing 清理空父目录。
func agentTestDir(t *testing.T) string {
	t.Helper()
	dir := t.TempDir()
	t.Cleanup(func() {
		var paths []string
		err := filepath.WalkDir(dir, func(path string, _ os.DirEntry, err error) error {
			if err != nil {
				return err
			}
			paths = append(paths, path)
			return nil
		})
		if errors.Is(err, os.ErrNotExist) {
			return
		}
		if err != nil {
			t.Fatal(err)
		}
		for i := len(paths) - 1; i >= 0; i-- {
			if err := os.Remove(paths[i]); err != nil {
				t.Fatal(err)
			}
		}
	})
	return dir
}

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
	dir := agentTestDir(t)
	workDir := filepath.Join(dir, "agent-work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(workDir, ".cma-agent"), []byte("work"), 0600); err != nil {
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
	dir := agentTestDir(t)
	workDir := filepath.Join(dir, "work")
	configDir := filepath.Join(dir, "config")
	for _, path := range []string{workDir, configDir} {
		if err := os.MkdirAll(path, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	for name, kind := range map[string]string{workDir: "work", configDir: "config"} {
		if err := os.WriteFile(filepath.Join(name, ".cma-agent"), []byte(kind), 0600); err != nil {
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

func TestUninstallRejectsUnownedDirectoryBeforeAnyChange(t *testing.T) {
	dir := agentTestDir(t)
	shared := filepath.Join(dir, "shared")
	if err := os.Mkdir(shared, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(shared, "token"), []byte("unrelated"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, unsafe := range []string{shared, filepath.Dir(dir), filepath.VolumeName(dir) + string(os.PathSeparator), "."} {
		called := false
		h := ControlHandler{ConfigDir: unsafe, RemoveFunc: func(string) error { called = true; return nil }}
		if err := h.Handle(ControlActionUninstall); err == nil || called {
			t.Fatal("unsafe path accepted")
		}
	}
}

func TestUninstallOnlyAgentFiles(t *testing.T) {
	dir := agentTestDir(t)
	for _, name := range []string{".cma-agent", "token", "agent.crt", "agent.key", "ca.crt", "business.data"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte("config"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	h := ControlHandler{ConfigDir: dir}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 2 {
		t.Fatalf("expected business file and ownership marker kept, got %v err=%v", entries, err)
	}
	names := map[string]bool{}
	for _, entry := range entries {
		names[entry.Name()] = true
	}
	if !names["business.data"] || !names[".cma-agent"] {
		t.Fatalf("unexpected remaining entries: %v", names)
	}
	// 归属标记保留后目录仍可被安装器识别，可直接重装。
	if err := checkAgentDir(dir, "config"); err != nil {
		t.Fatalf("owned directory marker lost: %v", err)
	}
}

func makeOwnedDir(t *testing.T, kind string, files ...string) string {
	t.Helper()
	dir := filepath.Join(agentTestDir(t), kind)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, ".cma-agent"), []byte(kind), 0600); err != nil {
		t.Fatal(err)
	}
	for _, name := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte("x"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

// 卸载必须清理配置/工作/程序目录中的 Agent 文件；目录为空时同时移除标记与目录，重复卸载保持成功。
func TestUninstallCleansAllAgentDirectoriesAndIsIdempotent(t *testing.T) {
	configDir := makeOwnedDir(t, "config", "token", "agent.crt", "agent.key", "ca.crt")
	workDir := filepath.Join(configDir, "work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(workDir, ".cma-agent"), []byte("work"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(workDir, "online"), []byte("123"), 0600); err != nil {
		t.Fatal(err)
	}
	binDir := makeOwnedDir(t, "bin", "cma-agent.exe")

	h := ControlHandler{WorkDir: workDir, ConfigDir: configDir, BinDir: binDir}
	for i := 0; i < 2; i++ {
		if err := h.Handle(ControlActionUninstall); err != nil {
			t.Fatalf("uninstall #%d: %v", i+1, err)
		}
	}
	for _, path := range []string{configDir, workDir, binDir} {
		if _, err := os.Stat(path); !os.IsNotExist(err) {
			t.Fatalf("%s still exists after uninstall: %v", path, err)
		}
	}
}

// install-* 回滚备份（含证书/私钥/令牌）必须清理；名称不匹配或非目录项不动。
func TestUninstallCleansInstallBackupsOnly(t *testing.T) {
	configDir := makeOwnedDir(t, "config", "token")
	backup := filepath.Join(configDir, "install-0123456789abcdef0123456789abcdef")
	if err := os.MkdirAll(filepath.Join(backup, "previous"), 0o755); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"previous/agent.key", "previous/token", "previous/agent.crt", "cma-agent.exe"} {
		if err := os.WriteFile(filepath.Join(backup, name), []byte("secret"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	// 非 installer 命名的目录与文件必须保留（可能是客户内容）。
	for _, name := range []string{"install-customer", "install-0123456789abcdef0123456789abcde"} {
		if err := os.MkdirAll(filepath.Join(configDir, name), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(configDir, "install-note.txt"), []byte("note"), 0o600); err != nil {
		t.Fatal(err)
	}
	h := ControlHandler{ConfigDir: configDir}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(backup); !os.IsNotExist(err) {
		t.Fatalf("install backup not removed: %v", err)
	}
	for _, name := range []string{"install-customer", "install-0123456789abcdef0123456789abcde", "install-note.txt"} {
		if _, err := os.Stat(filepath.Join(configDir, name)); err != nil {
			t.Fatalf("non-agent entry %s removed: %v", name, err)
		}
	}
}

func TestInstallBackupPreservesUnrelatedFiles(t *testing.T) {
	config := makeOwnedDir(t, "config")
	dir := filepath.Join(config, "install-0123456789abcdef0123456789abcdef", "previous")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"agent.key", "token", "client.dat"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte("fixture"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	h := ControlHandler{ConfigDir: config}
	if err := h.Execute(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	if err := checkAgentDir(config, "config"); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"agent.key", "token"} {
		if _, err := os.Stat(filepath.Join(dir, name)); !os.IsNotExist(err) {
			t.Fatal("sensitive backup retained")
		}
	}
	if _, err := os.Stat(filepath.Join(dir, "client.dat")); err != nil {
		t.Fatal("unrelated file removed")
	}
}

// 正在运行的 EXE 无法当场删除时交由退出后清理，归属标记与目录在清理完成前保留。
func TestUninstallProgramDirDefersInUseExecutable(t *testing.T) {
	binDir := makeOwnedDir(t, "bin", "cma-agent.exe")
	inUse := errors.New("sharing violation")
	remove := func(path string) error {
		if filepath.Base(path) == "cma-agent.exe" {
			return inUse
		}
		return os.Remove(path)
	}
	var deferredDir string
	var deferredNames []string
	h := ControlHandler{
		BinDir:      binDir,
		RemoveFunc:  remove,
		DeferRemove: func(dir string, names []string) error { deferredDir, deferredNames = dir, names; return nil },
	}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	if deferredDir != binDir || len(deferredNames) != 1 || deferredNames[0] != "cma-agent.exe" {
		t.Fatalf("unexpected deferred cleanup: dir=%s names=%v", deferredDir, deferredNames)
	}
	if _, err := os.Stat(filepath.Join(binDir, ".cma-agent")); err != nil {
		t.Fatalf("marker removed before deferred executable cleanup: %v", err)
	}
	if err := checkAgentDir(binDir, "bin"); err != nil {
		t.Fatalf("directory ownership lost before deferred cleanup: %v", err)
	}
}

// 程序目录含客户文件时 EXE 删除后保留目录与归属标记，便于重装且不误删。
func TestUninstallProgramDirKeepsOwnershipWithCustomerFiles(t *testing.T) {
	binDir := makeOwnedDir(t, "bin", "cma-agent.exe", "customer-tool.exe")
	h := ControlHandler{BinDir: binDir}
	if err := h.Handle(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(binDir, "cma-agent.exe")); !os.IsNotExist(err) {
		t.Fatalf("agent executable kept: %v", err)
	}
	if _, err := os.Stat(filepath.Join(binDir, "customer-tool.exe")); err != nil {
		t.Fatalf("customer file removed: %v", err)
	}
	if err := checkAgentDir(binDir, "bin"); err != nil {
		t.Fatalf("ownership marker should remain for customer files: %v", err)
	}
}

func TestUninstallRejectsUnownedProgramDir(t *testing.T) {
	dir := agentTestDir(t)
	unowned := filepath.Join(dir, "program")
	if err := os.MkdirAll(unowned, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(unowned, "cma-agent.exe"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	called := false
	h := ControlHandler{
		BinDir:      unowned,
		RemoveFunc:  func(path string) error { called = true; return nil },
		DeferRemove: func(string, []string) error { called = true; return nil },
	}
	if err := h.Handle(ControlActionUninstall); err == nil || called {
		t.Fatal("unowned program directory accepted")
	}
}

// Execute 仅登记延迟清理，不启动清理进程；需在发送回执后调用 RunDeferredCleanup 才真正执行。
func TestExecuteSchedulesDeferredCleanupUntilReceiptIsSent(t *testing.T) {
	binDir := makeOwnedDir(t, "bin", "cma-agent.exe")
	remove := func(path string) error {
		if filepath.Base(path) == "cma-agent.exe" {
			return errors.New("sharing violation")
		}
		return os.Remove(path)
	}
	called := false
	h := ControlHandler{
		BinDir:     binDir,
		RemoveFunc: remove,
		DeferRemove: func(string, []string) error {
			called = true
			return nil
		},
	}
	if err := h.Execute(ControlActionUninstall); err != nil {
		t.Fatal(err)
	}
	if called {
		t.Fatal("deferred cleanup must not start before control result is sent")
	}
	if err := h.RunDeferredCleanup(); err != nil {
		t.Fatal(err)
	}
	if !called {
		t.Fatal("deferred cleanup should start after receipt")
	}
	if err := h.RunDeferredCleanup(); err != nil || !called {
		t.Fatal("deferred cleanup should be idempotent")
	}
}

func TestBuildWindowsCleanupScriptEscapesPath(t *testing.T) {
	script := buildWindowsCleanupScript(4321, `C:\It's\CmaAgent`, []string{"cma-agent.exe"})
	for _, want := range []string{"$p=4321;", `C:\It''s\CmaAgent`, "'cma-agent.exe'", ".cma-agent"} {
		if !strings.Contains(script, want) {
			t.Fatalf("cleanup script missing %q: %s", want, script)
		}
	}
	if strings.Contains(script, "Remove-Item -Recurse") {
		t.Fatalf("cleanup helper must never recursively delete the program directory: %s", script)
	}
}

// 延迟清理脚本需要等待父进程退出后重试删除，并且仅在无其他文件时才移除归属标记与目录（保护客户文件）。
func TestBuildWindowsCleanupScriptRetriesAndProtectsCustomerFiles(t *testing.T) {
	script := buildWindowsCleanupScript(4321, `C:\Program Files\CmaAgent`, []string{"cma-agent.exe", ".cma-agent"})
	for _, want := range []string{
		"for($r=0;$r -lt 60;$r++){",
		"Start-Sleep -Milliseconds 500",
		"Test-Path -LiteralPath $f",
		"Where-Object { $_.Name -ne '.cma-agent' }",
		".Count -eq 0",
		"Remove-Item -LiteralPath (Join-Path $d '.cma-agent')",
		"Remove-Item -LiteralPath $d -Force",
	} {
		if !strings.Contains(script, want) {
			t.Fatalf("cleanup script missing %q: %s", want, script)
		}
	}
	if strings.Contains(script, "Remove-Item -Recurse") {
		t.Fatalf("cleanup helper must never recursively delete the program directory: %s", script)
	}
}
