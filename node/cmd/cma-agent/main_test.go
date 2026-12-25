package main

import (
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
