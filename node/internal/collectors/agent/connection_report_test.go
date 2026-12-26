package agent

import (
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func TestResolveInodePIDsAndToProtoConnections(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("Unix procfs 和命令夹具，Windows 见原生采集测试")
	}
	procRoot := t.TempDir()
	makeProc := func(pid, comm string, inode int, args ...string) {
		dir := filepath.Join(procRoot, pid)
		if err := os.MkdirAll(filepath.Join(dir, "fd"), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "comm"), []byte(comm+"\n"), 0o644); err != nil {
			t.Fatal(err)
		}
		var cmdline []byte
		for _, a := range args {
			cmdline = append(cmdline, []byte(a+"\x00")...)
		}
		if err := os.WriteFile(filepath.Join(dir, "cmdline"), cmdline, 0o644); err != nil {
			t.Fatal(err)
		}
		if inode > 0 {
			link := filepath.Join(dir, "fd", "3")
			if err := os.Symlink("socket:["+itoa(inode)+"]", link); err != nil {
				t.Fatal(err)
			}
		}
	}
	makeProc("4242", "java", 777, "/usr/bin/java", "-Xmx512m", "app.jar")
	makeProc("5555", "curl", 0, "/usr/bin/curl", "https://example.com")
	// 非 socket 的 fd 与非法目录名应被忽略。
	if err := os.Symlink("/dev/null", filepath.Join(procRoot, "4242", "fd", "4")); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Join(procRoot, "self"), 0o755); err != nil {
		t.Fatal(err)
	}

	pids := ResolveInodePIDs(procRoot)
	if pids[777] != 4242 {
		t.Fatalf("inode 777 -> pid %d, want 4242", pids[777])
	}

	first := time.Unix(1000, 0)
	last := time.Unix(1010, 0)
	records := []Record{
		{Key: "tcp|10.0.0.5:50000|10.0.0.9:443", Conn: Conn{
			Proto: "tcp", LocalAddr: "10.0.0.5", LocalPort: 50000,
			RemoteAddr: "10.0.0.9", RemotePort: 443, Inode: 777,
		}, FirstSeen: first, LastSeen: last},
		{Key: "tcp|10.0.0.5:50001|10.0.0.9:80", Conn: Conn{
			Proto: "tcp", LocalAddr: "10.0.0.5", LocalPort: 50001,
			RemoteAddr: "10.0.0.9", RemotePort: 80, PID: 5555,
		}, FirstSeen: first, LastSeen: last},
		{Key: "udp|10.0.0.5:50002|10.0.0.9:53", Conn: Conn{
			Proto: "udp", LocalAddr: "10.0.0.5", LocalPort: 50002,
			RemoteAddr: "10.0.0.9", RemotePort: 53,
		}, FirstSeen: first, LastSeen: last},
		// 无远端端口的记录不上报。
		{Key: "tcp|10.0.0.5:50003|0.0.0.0:0", Conn: Conn{
			Proto: "tcp", LocalAddr: "10.0.0.5", LocalPort: 50003,
			RemoteAddr: "0.0.0.0", RemotePort: 0,
		}, FirstSeen: first, LastSeen: last},
	}

	out := ToProtoConnections("10.0.0.5", records, procRoot)
	if len(out) != 3 {
		t.Fatalf("len = %d, want 3", len(out))
	}
	if out[0].Process != "java" || len(out[0].ProcessArgs) != 3 || out[0].Protocol != "tcp" ||
		out[0].SrcIp != "10.0.0.5" || out[0].DstIp != "10.0.0.9" || out[0].DstPort != 443 ||
		out[0].FirstSeen != 1000 || out[0].LastSeen != 1010 || out[0].Count != 1 {
		t.Fatalf("unexpected first conn: %+v", out[0])
	}
	if out[1].Process != "curl" || len(out[1].ProcessArgs) != 2 {
		t.Fatalf("unexpected second conn: %+v", out[1])
	}
	if out[2].Protocol != "udp" || out[2].Process != "" {
		t.Fatalf("unexpected udp conn: %+v", out[2])
	}
}

func TestNewRecordFromEBPFUsesTGID(t *testing.T) {
	now := time.Unix(100, 0)
	ev := EBPFConn{
		Conn: Conn{
			Proto: "tcp", LocalAddr: "10.0.0.5", LocalPort: 40000,
			RemoteAddr: "10.0.0.9", RemotePort: 443, State: TCPEstablished,
		},
		OldState: TCPSynSent,
		PID:      9001,
		TGID:     4242,
		Time:     now,
	}
	rec := newRecordFromEBPF(ev, now)
	if rec.Conn.PID != 4242 {
		t.Fatalf("record PID = %d, want TGID 4242", rec.Conn.PID)
	}
	ev.TGID = 0
	rec = newRecordFromEBPF(ev, now)
	if rec.Conn.PID != 9001 {
		t.Fatalf("fallback record PID = %d, want PID 9001", rec.Conn.PID)
	}
}

func TestConnectionFilterSelectsChanges(t *testing.T) {
	f := NewConnectionFilter()
	t0 := time.Unix(100, 0)
	t1 := time.Unix(110, 0)
	rec := Record{Key: "k", Conn: Conn{RemoteAddr: "10.0.0.9", RemotePort: 443}, LastSeen: t0}

	if got := f.Select([]Record{rec}); len(got) != 1 {
		t.Fatalf("first select = %d, want 1", len(got))
	}
	if got := f.Select([]Record{rec}); len(got) != 0 {
		t.Fatalf("unchanged select = %d, want 0", len(got))
	}
	rec.LastSeen = t1
	if got := f.Select([]Record{rec}); len(got) != 1 {
		t.Fatalf("updated select = %d, want 1", len(got))
	}
	rec.Closed = true
	if got := f.Select([]Record{rec}); len(got) != 1 {
		t.Fatalf("closed select = %d, want 1", len(got))
	}
	if got := f.Select([]Record{rec}); len(got) != 0 {
		t.Fatalf("closed repeat select = %d, want 0", len(got))
	}
}

func itoa(v int) string {
	if v == 0 {
		return "0"
	}
	var buf [20]byte
	i := len(buf)
	for v > 0 {
		i--
		buf[i] = byte('0' + v%10)
		v /= 10
	}
	return string(buf[i:])
}
