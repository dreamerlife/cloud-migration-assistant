package main

import (
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

func TestStripServiceFlags(t *testing.T) {
	in := []string{
		"--collector", "node:8443",
		"--install-service",
		"--install-service=true",
		"-install-service",
		"--uninstall-service",
		"--work-dir", `C:\cma\work`,
	}
	want := []string{"--collector", "node:8443", "--work-dir", `C:\cma\work`}
	if got := stripServiceFlags(in); !reflect.DeepEqual(got, want) {
		t.Fatalf("stripServiceFlags() = %#v, want %#v", got, want)
	}
}

func TestIsVirtualInterfaceName(t *testing.T) {
	for _, name := range []string{"Loopback Pseudo-Interface 1", "isatap.example.com", "Teredo Tunneling Pseudo-Interface"} {
		if !isVirtualInterfaceName(name) {
			t.Fatalf("isVirtualInterfaceName(%q) = false, want true", name)
		}
	}
	for _, name := range []string{"Ethernet", "Ethernet0", "eth0", "ens192", "Wi-Fi"} {
		if isVirtualInterfaceName(name) {
			t.Fatalf("isVirtualInterfaceName(%q) = true, want false", name)
		}
	}
}

func TestLoadOrCreateInstanceIDPersistsAndRotatesOnReinstall(t *testing.T) {
	workDir := t.TempDir()
	first := loadOrCreateInstanceID(workDir)
	if !validInstanceID(first) {
		t.Fatalf("generated instance id invalid: %q", first)
	}
	if again := loadOrCreateInstanceID(workDir); again != first {
		t.Fatalf("instance id not persisted: %q != %q", again, first)
	}
	// 模拟卸载后重新安装：工作目录清空后生成新的实例标识，旧控制指令不会作用于新实例。
	if err := os.Remove(filepath.Join(workDir, instanceFileName)); err != nil {
		t.Fatal(err)
	}
	second := loadOrCreateInstanceID(workDir)
	if second == first || !validInstanceID(second) {
		t.Fatalf("reinstall did not rotate instance id: first=%q second=%q", first, second)
	}
	// 损坏的实例文件被替换为合法标识。
	if err := os.WriteFile(filepath.Join(workDir, instanceFileName), []byte("broken"), 0o600); err != nil {
		t.Fatal(err)
	}
	if third := loadOrCreateInstanceID(workDir); !validInstanceID(third) || third == second {
		t.Fatalf("corrupt instance file not rotated: %q", third)
	}
	// 无工作目录时为进程内临时标识。
	if ephemeral := loadOrCreateInstanceID(""); !validInstanceID(ephemeral) {
		t.Fatalf("ephemeral instance id invalid: %q", ephemeral)
	}
}
