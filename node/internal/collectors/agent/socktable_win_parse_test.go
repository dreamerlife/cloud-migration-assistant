package agent

import (
	"encoding/binary"
	"net"
	"testing"
)

const winTCP4RowSize = 24

func winPortField(port uint16) uint32 {
	return uint32(port&0xff)<<8 | uint32(port>>8)
}

func buildWinTCP4Table(rows ...winMibTCPRowOwnerPID) []byte {
	buf := make([]byte, 4+len(rows)*winTCP4RowSize)
	binary.LittleEndian.PutUint32(buf[:4], uint32(len(rows)))
	for i, row := range rows {
		off := 4 + i*winTCP4RowSize
		binary.LittleEndian.PutUint32(buf[off:], row.State)
		binary.LittleEndian.PutUint32(buf[off+4:], row.LocalAddr)
		binary.LittleEndian.PutUint32(buf[off+8:], row.LocalPort)
		binary.LittleEndian.PutUint32(buf[off+12:], row.RemoteAddr)
		binary.LittleEndian.PutUint32(buf[off+16:], row.RemotePort)
		binary.LittleEndian.PutUint32(buf[off+20:], row.OwningPID)
	}
	return buf
}

func buildWinTCP6Table(rows ...winMibTCP6RowOwnerPID) []byte {
	const rowSize = 56
	buf := make([]byte, 4+len(rows)*rowSize)
	binary.LittleEndian.PutUint32(buf[:4], uint32(len(rows)))
	for i, row := range rows {
		off := 4 + i*rowSize
		copy(buf[off:off+16], row.LocalAddr[:])
		binary.LittleEndian.PutUint32(buf[off+16:], row.LocalScopeID)
		binary.LittleEndian.PutUint32(buf[off+20:], row.LocalPort)
		copy(buf[off+24:off+40], row.RemoteAddr[:])
		binary.LittleEndian.PutUint32(buf[off+40:], row.RemoteScopeID)
		binary.LittleEndian.PutUint32(buf[off+44:], row.RemotePort)
		binary.LittleEndian.PutUint32(buf[off+48:], row.State)
		binary.LittleEndian.PutUint32(buf[off+52:], row.OwningPID)
	}
	return buf
}

func buildWinUDP4Table(rows ...winMibUDPRowOwnerPID) []byte {
	buf := make([]byte, 4+len(rows)*12)
	binary.LittleEndian.PutUint32(buf[:4], uint32(len(rows)))
	for i, row := range rows {
		off := 4 + i*12
		binary.LittleEndian.PutUint32(buf[off:], row.LocalAddr)
		binary.LittleEndian.PutUint32(buf[off+4:], row.LocalPort)
		binary.LittleEndian.PutUint32(buf[off+8:], row.OwningPID)
	}
	return buf
}

func buildWinUDP6Table(rows ...winMibUDP6RowOwnerPID) []byte {
	buf := make([]byte, 4+len(rows)*28)
	binary.LittleEndian.PutUint32(buf[:4], uint32(len(rows)))
	for i, row := range rows {
		off := 4 + i*28
		copy(buf[off:off+16], row.LocalAddr[:])
		binary.LittleEndian.PutUint32(buf[off+16:], row.LocalScopeID)
		binary.LittleEndian.PutUint32(buf[off+20:], row.LocalPort)
		binary.LittleEndian.PutUint32(buf[off+24:], row.OwningPID)
	}
	return buf
}

func TestWinTCPStateMapping(t *testing.T) {
	cases := map[uint32]int{
		1: TCPClose, 2: TCPListen, 3: TCPSynSent, 4: TCPSynRecv, 5: TCPEstablished,
		6: TCPFinWait1, 7: TCPFinWait2, 8: TCPCloseWait, 9: TCPClosing, 10: TCPLastAck,
		11: TCPTimeWait, 12: TCPClose, 99: 0,
	}
	for in, want := range cases {
		if got := winTCPState(in); got != want {
			t.Fatalf("winTCPState(%d) = %d, want %d", in, got, want)
		}
	}
}

func TestWinPortAndIPv4Decoding(t *testing.T) {
	cases := map[uint16]uint32{
		0: winPortField(0), 22: winPortField(22), 80: winPortField(80),
		443: winPortField(443), 8080: winPortField(8080), 65535: winPortField(65535),
	}
	for want, field := range cases {
		if got := winPort(field); got != want {
			t.Fatalf("winPort(%#x) = %d, want %d", field, got, want)
		}
	}
	if got := winIPv4(0x0100007F); got != "127.0.0.1" {
		t.Fatalf("winIPv4(0x0100007F) = %q, want 127.0.0.1", got)
	}
	if got := winIPv4(0xC0A8010A); got != "10.1.168.192" {
		t.Fatalf("winIPv4(0xC0A8010A) = %q, want 10.1.168.192", got)
	}
}

func TestParseWinTCPTableIPv4(t *testing.T) {
	table := buildWinTCP4Table(
		winMibTCPRowOwnerPID{State: 5, LocalAddr: 0x0100007F, LocalPort: winPortField(50001), RemoteAddr: 0x0100007F, RemotePort: winPortField(8080), OwningPID: 4242},
		winMibTCPRowOwnerPID{State: 2, LocalAddr: 0, LocalPort: winPortField(22), RemoteAddr: 0, RemotePort: 0, OwningPID: 4},
		winMibTCPRowOwnerPID{State: 12, LocalAddr: 0x0100007F, LocalPort: winPortField(50002), RemoteAddr: 0x0100007F, RemotePort: winPortField(443), OwningPID: 7},
		winMibTCPRowOwnerPID{State: 99, LocalAddr: 0x0100007F, LocalPort: winPortField(50003), RemoteAddr: 0x0100007F, RemotePort: winPortField(443), OwningPID: 8},
	)
	conns := parseWinTCPTableIPv4(table)
	if len(conns) != 4 {
		t.Fatalf("parsed %d conns, want 4", len(conns))
	}
	est := conns[0]
	if est.Proto != "tcp" || est.Family != 4 || est.LocalAddr != "127.0.0.1" || est.LocalPort != 50001 ||
		est.RemoteAddr != "127.0.0.1" || est.RemotePort != 8080 || est.State != TCPEstablished ||
		est.StateName != "ESTABLISHED" || est.PID != 4242 || !est.Trackable() {
		t.Fatalf("unexpected established conn: %+v", est)
	}
	if conns[1].State != TCPListen || conns[1].Trackable() {
		t.Fatalf("listen conn should not be trackable: %+v", conns[1])
	}
	if conns[2].State != TCPClose || conns[2].Trackable() {
		t.Fatalf("delete_tcb conn should map to closed and not trackable: %+v", conns[2])
	}
	if conns[3].State != 0 || conns[3].Trackable() {
		t.Fatalf("unknown state conn should not be trackable: %+v", conns[3])
	}
}

func TestParseWinTCPTableIPv6(t *testing.T) {
	local := net.ParseIP("2001:db8::1").To16()
	remote := net.ParseIP("2001:db8::2").To16()
	row := winMibTCP6RowOwnerPID{
		LocalPort:  winPortField(443),
		RemotePort: winPortField(8443),
		State:      5,
		OwningPID:  300,
	}
	copy(row.LocalAddr[:], local)
	copy(row.RemoteAddr[:], remote)
	conns := parseWinTCPTableIPv6(buildWinTCP6Table(row))
	if len(conns) != 1 {
		t.Fatalf("parsed %d conns, want 1", len(conns))
	}
	got := conns[0]
	if got.Proto != "tcp6" || got.Family != 6 || got.LocalAddr != "2001:db8::1" || got.LocalPort != 443 ||
		got.RemoteAddr != "2001:db8::2" || got.RemotePort != 8443 || got.State != TCPEstablished || got.PID != 300 {
		t.Fatalf("unexpected tcp6 conn: %+v", got)
	}
}

func TestParseWinUDPTableIPv4AndIPv6(t *testing.T) {
	v4 := parseWinUDPTableIPv4(buildWinUDP4Table(winMibUDPRowOwnerPID{
		LocalAddr: 0, LocalPort: winPortField(53), OwningPID: 777,
	}))
	if len(v4) != 1 {
		t.Fatalf("parsed %d udp conns, want 1", len(v4))
	}
	if v4[0].Proto != "udp" || v4[0].Family != 4 || v4[0].LocalAddr != "0.0.0.0" || v4[0].LocalPort != 53 ||
		v4[0].PID != 777 || v4[0].Trackable() {
		t.Fatalf("unexpected udp conn: %+v", v4[0])
	}

	v6 := parseWinUDPTableIPv6(buildWinUDP6Table(winMibUDP6RowOwnerPID{
		LocalPort: winPortField(5353), OwningPID: 888,
	}))
	if len(v6) != 1 {
		t.Fatalf("parsed %d udp6 conns, want 1", len(v6))
	}
	if v6[0].Proto != "udp6" || v6[0].Family != 6 || v6[0].LocalAddr != "::" || v6[0].LocalPort != 5353 ||
		v6[0].PID != 888 || v6[0].Trackable() {
		t.Fatalf("unexpected udp6 conn: %+v", v6[0])
	}
}

func TestParseWinTablesTruncatedAndEmpty(t *testing.T) {
	if got := parseWinTCPTableIPv4(nil); got != nil {
		t.Fatalf("nil buffer parsed %v", got)
	}
	if got := parseWinTCPTableIPv4([]byte{0, 0, 0, 0}); got != nil {
		t.Fatalf("empty table parsed %v", got)
	}
	// 声明 5 行但只提供 1 行数据：只解析可容纳的行，不越界。
	buf := buildWinTCP4Table(winMibTCPRowOwnerPID{State: 5, LocalAddr: 0x0100007F, LocalPort: winPortField(1234), RemoteAddr: 0x0100007F, RemotePort: winPortField(80), OwningPID: 1})
	binary.LittleEndian.PutUint32(buf[:4], 5)
	conns := parseWinTCPTableIPv4(buf)
	if len(conns) != 1 || conns[0].PID != 1 {
		t.Fatalf("truncated table = %+v, want 1 row", conns)
	}
}
