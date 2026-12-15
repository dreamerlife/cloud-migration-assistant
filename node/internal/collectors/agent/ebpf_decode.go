package agent

import (
	"encoding/binary"
	"fmt"
	"net"
	"time"
)

// ebpfEventSize=eBPF 程序 struct event_t 的固定大小（60 字节）。
// 布局（小端）：
//
//	0  family u32
//	4  sport u16 (host order)
//	6  dport u16 (host order)
//	8  oldstate u32
//	12 newstate u32
//	16 pid u32
//	20 tgid u32
//	24 pad u32
//	28 saddr [16]u8
//	44 daddr [16]u8
const ebpfEventSize = 60

// DecodeEBPFEvent 解码一帧 perf 事件负载为连接事件。
func DecodeEBPFEvent(raw []byte, now time.Time) (EBPFConn, error) {
	if len(raw) < ebpfEventSize {
		return EBPFConn{}, fmt.Errorf("ebpf event too short: %d < %d", len(raw), ebpfEventSize)
	}
	ne := binary.NativeEndian
	family := ne.Uint32(raw[0:4])
	sport := ne.Uint16(raw[4:6])
	dport := ne.Uint16(raw[6:8])
	oldState := int(ne.Uint32(raw[8:12]))
	newState := int(ne.Uint32(raw[12:16]))
	pid := ne.Uint32(raw[16:20])
	tgid := ne.Uint32(raw[20:24])
	saddr := raw[28:44]
	daddr := raw[44:60]

	var proto, localAddr, remoteAddr string
	var fam int
	switch family {
	case afInet:
		proto = "tcp"
		fam = familyIPv4
		localAddr = net.IP(append([]byte(nil), saddr[:4]...)).String()
		remoteAddr = net.IP(append([]byte(nil), daddr[:4]...)).String()
	case afInet6:
		proto = "tcp6"
		fam = familyIPv6
		localAddr = net.IP(append([]byte(nil), saddr[:16]...)).String()
		remoteAddr = net.IP(append([]byte(nil), daddr[:16]...)).String()
	default:
		return EBPFConn{}, fmt.Errorf("unsupported eBPF address family %d", family)
	}
	if newState != TCPEstablished {
		return EBPFConn{}, fmt.Errorf("unexpected eBPF state transition %d -> %d", oldState, newState)
	}
	conn := Conn{
		Proto:      proto,
		Family:     fam,
		LocalAddr:  localAddr,
		LocalPort:  sport,
		RemoteAddr: remoteAddr,
		RemotePort: dport,
		State:      TCPEstablished,
		StateName:  TCPStateName(TCPEstablished),
	}
	return EBPFConn{
		Conn:      conn,
		OldState:  oldState,
		NewState:  newState,
		Direction: directionFromOldState(oldState),
		PID:       pid,
		TGID:      tgid,
		Time:      now,
	}, nil
}

func directionFromOldState(oldState int) string {
	switch oldState {
	case TCPSynSent:
		return DirectionOutbound
	case TCPSynRecv, TCPNewSynRecv:
		return DirectionInbound
	default:
		return DirectionUnknown
	}
}
