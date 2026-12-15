package agent

import (
	"encoding/binary"
	"testing"
	"time"
)

func buildRawEBPFEvent(family uint32, sport, dport uint16, oldState, newState uint32, pid, tgid uint32, saddr, daddr []byte) []byte {
	raw := make([]byte, ebpfEventSize+4) // 模拟 perf 尾部多余字节
	ne := binary.NativeEndian
	ne.PutUint32(raw[0:4], family)
	ne.PutUint16(raw[4:6], sport)
	ne.PutUint16(raw[6:8], dport)
	ne.PutUint32(raw[8:12], oldState)
	ne.PutUint32(raw[12:16], newState)
	ne.PutUint32(raw[16:20], pid)
	ne.PutUint32(raw[20:24], tgid)
	copy(raw[28:44], saddr)
	copy(raw[44:60], daddr)
	return raw
}

func TestDecodeEBPFEventIPv4Outbound(t *testing.T) {
	now := time.Unix(1700000000, 0)
	raw := buildRawEBPFEvent(afInet, 40000, 8080, TCPSynSent, TCPEstablished, 123, 456,
		[]byte{127, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
		[]byte{10, 1, 2, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0})
	ev, err := DecodeEBPFEvent(raw, now)
	if err != nil {
		t.Fatalf("decode: %v", err)
	}
	if ev.Proto != "tcp" || ev.Family != 4 || ev.LocalAddr != "127.0.0.1" || ev.LocalPort != 40000 ||
		ev.RemoteAddr != "10.1.2.3" || ev.RemotePort != 8080 || ev.State != TCPEstablished ||
		ev.StateName != "ESTABLISHED" || ev.Direction != DirectionOutbound ||
		ev.PID != 123 || ev.TGID != 456 || !ev.Time.Equal(now) {
		t.Fatalf("unexpected event: %+v", ev)
	}
}

func TestDecodeEBPFEventIPv6Inbound(t *testing.T) {
	for _, oldState := range []uint32{TCPSynRecv, TCPNewSynRecv} {
		src := make([]byte, 16)
		src[15] = 1
		dst := []byte{0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x02}
		raw := buildRawEBPFEvent(afInet6, 443, 55000, oldState, TCPEstablished, 7, 8, src, dst)
		ev, err := DecodeEBPFEvent(raw, time.Now())
		if err != nil {
			t.Fatalf("decode v6: %v", err)
		}
		if ev.Proto != "tcp6" || ev.Family != 6 || ev.LocalAddr != "::1" || ev.RemoteAddr != "2001:db8::2" ||
			ev.Direction != DirectionInbound || ev.LocalPort != 443 || ev.RemotePort != 55000 {
			t.Fatalf("unexpected v6 event: %+v", ev)
		}
	}
}

func TestDecodeEBPFEventErrors(t *testing.T) {
	if _, err := DecodeEBPFEvent(make([]byte, 10), time.Now()); err == nil {
		t.Fatal("expected short error")
	}
	raw := buildRawEBPFEvent(99, 1, 2, 2, 1, 0, 0, make([]byte, 16), make([]byte, 16))
	if _, err := DecodeEBPFEvent(raw, time.Now()); err == nil {
		t.Fatal("expected family error")
	}
	raw = buildRawEBPFEvent(afInet, 1, 2, 2, TCPTimeWait, 0, 0, make([]byte, 16), make([]byte, 16))
	if _, err := DecodeEBPFEvent(raw, time.Now()); err == nil {
		t.Fatal("expected non-established error")
	}
	if directionFromOldState(9) != DirectionUnknown {
		t.Fatal("expected unknown direction")
	}
}
