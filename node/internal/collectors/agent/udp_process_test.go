//go:build linux || darwin

package agent

import (
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func TestParseProcNetUDP(t *testing.T) {
	raw := "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops\n" +
		"   0: 0100007F:0035 00000000:0000 07 00000000:00000000 00:00000000 00000000   101        0 12345 2 00000000 0\n"
	conns, err := ParseProcNetUDP(strings.NewReader(raw), "udp")
	if err != nil {
		t.Fatalf("ParseProcNetUDP: %v", err)
	}
	if len(conns) != 1 {
		t.Fatalf("len = %d, want 1", len(conns))
	}
	if conns[0].LocalAddr != "127.0.0.1" || conns[0].LocalPort != 53 || conns[0].UID != 101 || conns[0].Inode != 12345 {
		t.Fatalf("unexpected conn: %+v", conns[0])
	}
}

func TestParseProcNetUDPConnectedAndUnconnected(t *testing.T) {
	raw := "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops\n" +
		"   0: 0100007F:9C40 0100007F:0035 01 00000000:00000000 00:00000000 00000000  1000        0 20001 2 00000000 0\n" +
		"   1: 0100007F:0035 00000000:0000 07 00000000:00000000 00:00000000 00000000     0        0 20002 2 00000000 0\n"
	conns, err := ParseProcNetUDP(strings.NewReader(raw), "udp")
	if err != nil {
		t.Fatalf("ParseProcNetUDP: %v", err)
	}
	if len(conns) != 2 {
		t.Fatalf("len = %d, want 2", len(conns))
	}
	if !conns[0].Trackable() || !conns[0].reportable() {
		t.Fatalf("connected udp should be trackable/reportable: %+v", conns[0])
	}
	if conns[1].Trackable() || conns[1].reportable() {
		t.Fatalf("unconnected udp should not be tracked: %+v", conns[1])
	}
	if _, err := ParseProcNetUDP(strings.NewReader(""), "tcp"); err == nil {
		t.Fatal("expected unsupported proto error")
	}
}

func TestCollectorPollIncludesUDP(t *testing.T) {
	dir := makeProcDir(t, testProcHeader+testProcEst, testProcHeader)
	writeFile(t, filepath.Join(dir, "udp"),
		"  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops\n"+
			"   0: 0100007F:9C41 0100007F:0035 01 00000000:00000000 00:00000000 00000000  1000        0 30001 2 00000000 0\n"+
			"   1: 0100007F:0035 00000000:0000 07 00000000:00000000 00:00000000 00000000     0        0 30002 2 00000000 0\n")
	cfg := DefaultConfig()
	cfg.ProcNetDir = dir
	cfg.DisableSockDiag = true
	c := NewCollector(cfg)
	conns, success, errs := c.pollOnce()
	if len(errs) != 0 {
		t.Fatalf("unexpected errors: %v", errs)
	}
	if success != 3 {
		t.Fatalf("success = %d, want 3 (tcp + tcp6 + udp)", success)
	}
	foundUDP := false
	for _, cn := range conns {
		if cn.Proto == "udp" {
			foundUDP = true
			if cn.RemotePort != 53 || cn.LocalPort != 40001 {
				t.Fatalf("unexpected udp conn: %+v", cn)
			}
		}
	}
	if !foundUDP {
		t.Fatalf("udp connection not collected: %+v", conns)
	}
}

func TestReadProcessArgs(t *testing.T) {
	dir := t.TempDir()
	pidDir := filepath.Join(dir, "4242")
	if err := os.MkdirAll(pidDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(pidDir, "cmdline"), []byte("/usr/bin/java\x00-Xmx512m\x00app.jar\x00"), 0o644); err != nil {
		t.Fatal(err)
	}
	args, err := ReadProcessArgs(dir, 4242)
	if err != nil {
		t.Fatalf("ReadProcessArgs: %v", err)
	}
	want := []string{"/usr/bin/java", "-Xmx512m", "app.jar"}
	if !reflect.DeepEqual(args, want) {
		t.Fatalf("args = %v, want %v", args, want)
	}
}
