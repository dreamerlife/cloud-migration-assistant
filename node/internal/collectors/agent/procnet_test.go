package agent

import (
	"errors"
	"strings"
	"testing"
)

const sampleProcNetTCP = `  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 12345 1 0000000000000000 100 0 0 10 0
   1: 0100007F:1F90 0100007F:C350 01 00000000:00000000 00:00000000 00000000  1000        0 23456 1 0000000000000000 20 4 30 10 -1
   2: 0A01A8C0:0050 0100007F:C351 08 00000000:00000000 00:00000000 00000000   500        0 0 1 0000000000000000 20 4 30 10 -1
`

func TestParseProcNetTCP(t *testing.T) {
	conns, err := ParseProcNet(strings.NewReader(sampleProcNetTCP), "tcp")
	if err != nil {
		t.Fatalf("ParseProcNet: %v", err)
	}
	if len(conns) != 3 {
		t.Fatalf("got %d conns, want 3", len(conns))
	}
	listen := conns[0]
	if listen.Proto != "tcp" || listen.Family != 4 || listen.LocalAddr != "127.0.0.1" || listen.LocalPort != 8080 ||
		listen.RemoteAddr != "0.0.0.0" || listen.RemotePort != 0 || listen.State != TCPListen || listen.StateName != "LISTEN" ||
		listen.UID != 0 || listen.Inode != 12345 {
		t.Fatalf("unexpected listen conn: %+v", listen)
	}
	if listen.Trackable() {
		t.Fatal("LISTEN connection must not be trackable")
	}
	est := conns[1]
	if est.LocalAddr != "127.0.0.1" || est.LocalPort != 8080 || est.RemoteAddr != "127.0.0.1" || est.RemotePort != 50000 ||
		est.State != TCPEstablished || est.StateName != "ESTABLISHED" || est.UID != 1000 || est.Inode != 23456 {
		t.Fatalf("unexpected established conn: %+v", est)
	}
	if !est.Trackable() {
		t.Fatal("ESTABLISHED connection should be trackable")
	}
	if conns[2].LocalAddr != "192.168.1.10" || conns[2].LocalPort != 80 || conns[2].StateName != "CLOSE_WAIT" {
		t.Fatalf("unexpected third conn: %+v", conns[2])
	}
}

func TestParseProcNetTCP6(t *testing.T) {
	in := `  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 00000000000000000000000001000000:1F90 B80D0120000000000000000001000000:C350 01 00000000:00000000 00:00000000 00000000     0        0 555 1
`
	conns, err := ParseProcNet(strings.NewReader(in), "tcp6")
	if err != nil {
		t.Fatalf("ParseProcNet tcp6: %v", err)
	}
	if len(conns) != 1 {
		t.Fatalf("got %d conns, want 1", len(conns))
	}
	c := conns[0]
	if c.Proto != "tcp6" || c.Family != 6 || c.LocalAddr != "::1" || c.LocalPort != 8080 ||
		c.RemoteAddr != "2001:db8::1" || c.RemotePort != 50000 || c.State != TCPEstablished || c.Inode != 555 {
		t.Fatalf("unexpected tcp6 conn: %+v", c)
	}
}

func TestParseProcAddr(t *testing.T) {
	valid := []struct {
		in   string
		ipv6 bool
		ip   string
		port uint16
	}{
		{"0100007F:1F90", false, "127.0.0.1", 8080},
		{"00000000:0000", false, "0.0.0.0", 0},
		{"0A01A8C0:0050", false, "192.168.1.10", 80},
		{"00000000000000000000000001000000:1F90", true, "::1", 8080},
		{"B80D0120000000000000000001000000:C350", true, "2001:db8::1", 50000},
		{"00000000000000000000000000000000:0000", true, "::", 0},
	}
	for _, tc := range valid {
		ip, port, err := ParseProcAddr(tc.in, tc.ipv6)
		if err != nil {
			t.Fatalf("ParseProcAddr(%q): %v", tc.in, err)
		}
		if ip != tc.ip || port != tc.port {
			t.Fatalf("ParseProcAddr(%q) = %s:%d, want %s:%d", tc.in, ip, port, tc.ip, tc.port)
		}
	}
	invalid := []string{"", "0100007F", "0100007F:ZZZZ", "0100007:1234", "GGGGGGGG:1234", "0100007F:12345", "0100007F:123456"}
	for _, in := range invalid {
		if _, _, err := ParseProcAddr(in, false); err == nil {
			t.Fatalf("ParseProcAddr(%q) expected error", in)
		}
	}
	if _, _, err := ParseProcAddr("01000000:0000", true); err == nil {
		t.Fatal("expected error for short ipv6")
	}
}

func TestParseProcNetErrors(t *testing.T) {
	if _, err := ParseProcNet(strings.NewReader(""), "udp"); err == nil {
		t.Fatal("expected error for unsupported proto")
	}
	short := "  sl local rem st\n0: 0100007F:1F90 00000000:0000 0A\n"
	if _, err := ParseProcNet(strings.NewReader(short), "tcp"); err == nil {
		t.Fatal("expected error for short line")
	}
	badState := "  sl local rem st tx tr retr uid timeout inode\n0: 0100007F:1F90 00000000:0000 ZZ 0 0 0 0 0 1\n"
	if _, err := ParseProcNet(strings.NewReader(badState), "tcp"); err == nil {
		t.Fatal("expected error for bad state")
	}
	badLocal := "  sl local rem st tx tr retr uid timeout inode\n0: XYZ 00000000:0000 01 0 0 0 0 0 1\n"
	if _, err := ParseProcNet(strings.NewReader(badLocal), "tcp"); err == nil {
		t.Fatal("expected error for bad local")
	}
	badRemote := "  sl local rem st tx tr retr uid timeout inode\n0: 0100007F:1F90 XYZ 01 0 0 0 0 0 1\n"
	if _, err := ParseProcNet(strings.NewReader(badRemote), "tcp"); err == nil {
		t.Fatal("expected error for bad remote")
	}
	badUID := "  sl local rem st tx tr retr uid timeout inode\n0: 0100007F:1F90 00000000:0000 01 0 0 0 XX 0 1\n"
	if _, err := ParseProcNet(strings.NewReader(badUID), "tcp"); err == nil {
		t.Fatal("expected error for bad uid")
	}
	badInode := "  sl local rem st tx tr retr uid timeout inode\n0: 0100007F:1F90 00000000:0000 01 0 0 0 0 0 XX\n"
	if _, err := ParseProcNet(strings.NewReader(badInode), "tcp"); err == nil {
		t.Fatal("expected error for bad inode")
	}
}

func TestTCPStateNameAndTrackable(t *testing.T) {
	want := map[int]string{
		TCPEstablished: "ESTABLISHED", TCPSynSent: "SYN_SENT", TCPSynRecv: "SYN_RECV",
		TCPFinWait1: "FIN_WAIT1", TCPFinWait2: "FIN_WAIT2", TCPTimeWait: "TIME_WAIT",
		TCPClose: "CLOSE", TCPCloseWait: "CLOSE_WAIT", TCPLastAck: "LAST_ACK",
		TCPListen: "LISTEN", TCPClosing: "CLOSING", TCPNewSynRecv: "NEW_SYN_RECV",
	}
	for st, name := range want {
		if got := TCPStateName(st); got != name {
			t.Fatalf("TCPStateName(%d)=%s want %s", st, got, name)
		}
	}
	if got := TCPStateName(99); got != "UNKNOWN(99)" {
		t.Fatalf("unexpected unknown state name %q", got)
	}
	for st, trackable := range map[int]bool{TCPListen: false, TCPClose: false, TCPTimeWait: false, TCPEstablished: true, TCPSynSent: true, TCPFinWait1: true, 0: false} {
		if got := (Conn{State: st}).Trackable(); got != trackable {
			t.Fatalf("Trackable(%d)=%v want %v", st, got, trackable)
		}
	}
	if (Conn{State: TCPEstablished}).Key() == "" {
		t.Fatal("empty key")
	}
}

type failingReader struct{}

func (failingReader) Read([]byte) (int, error) { return 0, errors.New("read failed") }

func TestParseProcNetReadError(t *testing.T) {
	if _, err := ParseProcNet(failingReader{}, "tcp"); err == nil {
		t.Fatal("expected read error")
	}
}
