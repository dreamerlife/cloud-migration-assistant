package agent

import (
	"encoding/binary"
	"strings"
	"testing"
)

func buildDiagMsg(seq uint32, family uint8, state uint8, sport, dport uint16, src, dst []byte, uid, inode uint32) []byte {
	payload := make([]byte, inetDiagMsgLen+8) // 末尾附带一个被忽略的 rtattr
	payload[0] = family
	payload[1] = state
	binary.BigEndian.PutUint16(payload[4:6], sport)
	binary.BigEndian.PutUint16(payload[6:8], dport)
	copy(payload[8:24], src)
	copy(payload[24:40], dst)
	ne := binary.NativeEndian
	ne.PutUint32(payload[64:68], uid)
	ne.PutUint32(payload[68:72], inode)
	// 构造一个 rtattr（rta_len=8, rta_type=2 INET_DIAG_INFO）验证解析会忽略扩展属性。
	ne.PutUint16(payload[72:74], 8)
	ne.PutUint16(payload[74:76], 2)
	return buildNetlinkMsg(seq, sockDiagByFamily, payload)
}

func buildNetlinkMsg(seq uint32, msgType uint16, payload []byte) []byte {
	msgLen := netlinkHeaderLen + len(payload)
	total := nlmsgAlign(msgLen)
	buf := make([]byte, total)
	ne := binary.NativeEndian
	ne.PutUint32(buf[0:4], uint32(msgLen))
	ne.PutUint16(buf[4:6], msgType)
	ne.PutUint16(buf[6:8], 0)
	ne.PutUint32(buf[8:12], seq)
	ne.PutUint32(buf[12:16], 0)
	copy(buf[16:], payload)
	return buf
}

func buildDoneMsg(seq uint32) []byte {
	return buildNetlinkMsg(seq, nlmsgDone, []byte{0, 0, 0, 0})
}

func buildErrorMsg(seq uint32, code int32) []byte {
	p := make([]byte, 4)
	binary.NativeEndian.PutUint32(p, uint32(code))
	return buildNetlinkMsg(seq, nlmsgError, p)
}

func TestEncodeSockDiagRequest(t *testing.T) {
	req := EncodeSockDiagRequest(afInet, protoTCP, inetDiagStatesAll, 42)
	if len(req) != netlinkHeaderLen+inetDiagReqV2Len {
		t.Fatalf("request len=%d want %d", len(req), netlinkHeaderLen+inetDiagReqV2Len)
	}
	ne := binary.NativeEndian
	if got := ne.Uint32(req[0:4]); got != uint32(len(req)) {
		t.Fatalf("nlmsg_len=%d want %d", got, len(req))
	}
	if ne.Uint16(req[4:6]) != sockDiagByFamily {
		t.Fatalf("nlmsg_type=%d", ne.Uint16(req[4:6]))
	}
	if ne.Uint16(req[6:8]) != nlmFRequest|nlmFDump {
		t.Fatalf("nlmsg_flags=0x%x", ne.Uint16(req[6:8]))
	}
	if ne.Uint32(req[8:12]) != 42 {
		t.Fatalf("seq=%d", ne.Uint32(req[8:12]))
	}
	if req[16] != afInet || req[17] != protoTCP || req[18] != 0 || req[19] != 0 {
		t.Fatalf("header family/proto/ext/pad=%v", req[16:20])
	}
	if ne.Uint32(req[20:24]) != inetDiagStatesAll {
		t.Fatalf("states=0x%x", ne.Uint32(req[20:24]))
	}
	// 剩余 sockid 与请求负载应全 0。
	for i := 24; i < len(req); i++ {
		if req[i] != 0 {
			t.Fatalf("byte %d not zero", i)
		}
	}
}

func TestDecodeSockDiagIPv4(t *testing.T) {
	src := make([]byte, 16)
	dst := make([]byte, 16)
	copy(src[:4], []byte{127, 0, 0, 1})
	copy(dst[:4], []byte{10, 0, 0, 5})
	buf := append([]byte{}, buildDiagMsg(7, afInet, TCPEstablished, 12345, 8080, src, dst, 1000, 98765)...)
	buf = append(buf, buildDoneMsg(7)...)
	conns, done, err := DecodeSockDiagMessages(buf, 7)
	if err != nil {
		t.Fatalf("decode: %v", err)
	}
	if !done {
		t.Fatal("expected done=true")
	}
	if len(conns) != 1 {
		t.Fatalf("got %d conns", len(conns))
	}
	c := conns[0]
	if c.Proto != "tcp" || c.Family != 4 || c.LocalAddr != "127.0.0.1" || c.LocalPort != 12345 ||
		c.RemoteAddr != "10.0.0.5" || c.RemotePort != 8080 || c.State != TCPEstablished ||
		c.StateName != "ESTABLISHED" || c.UID != 1000 || c.Inode != 98765 {
		t.Fatalf("unexpected conn: %+v", c)
	}
}

func TestDecodeSockDiagIPv6(t *testing.T) {
	src := make([]byte, 16)
	dst := make([]byte, 16)
	src[15] = 1 // ::1
	// 2001:db8::1
	copy(dst, []byte{0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x01})
	buf := append([]byte{}, buildDiagMsg(9, afInet6, TCPEstablished, 4444, 443, src, dst, 0, 0)...)
	buf = append(buf, buildDoneMsg(9)...)
	conns, done, err := DecodeSockDiagMessages(buf, 9)
	if err != nil || !done || len(conns) != 1 {
		t.Fatalf("decode v6: conns=%v done=%v err=%v", conns, done, err)
	}
	c := conns[0]
	if c.Proto != "tcp6" || c.Family != 6 || c.LocalAddr != "::1" || c.RemoteAddr != "2001:db8::1" ||
		c.LocalPort != 4444 || c.RemotePort != 443 {
		t.Fatalf("unexpected v6 conn: %+v", c)
	}
}

func TestDecodeSockDiagMultiAndErrors(t *testing.T) {
	src4 := make([]byte, 16)
	copy(src4[:4], []byte{127, 0, 0, 1})
	dst4 := make([]byte, 16)
	copy(dst4[:4], []byte{10, 0, 0, 2})
	var buf []byte
	buf = append(buf, buildDiagMsg(5, afInet, 1, 1000, 2000, src4, dst4, 1, 2)...)
	buf = append(buf, buildDiagMsg(5, afInet, 8, 1001, 2001, src4, dst4, 1, 3)...)
	buf = append(buf, buildDoneMsg(5)...)
	conns, done, err := DecodeSockDiagMessages(buf, 5)
	if err != nil || !done || len(conns) != 2 {
		t.Fatalf("multi decode: len=%d done=%v err=%v", len(conns), done, err)
	}
	if conns[1].StateName != "CLOSE_WAIT" || conns[1].LocalPort != 1001 {
		t.Fatalf("unexpected second conn: %+v", conns[1])
	}

	// 无 DONE 时 done=false。
	conns, done, err = DecodeSockDiagMessages(buildDiagMsg(5, afInet, 1, 1, 2, src4, dst4, 1, 2), 5)
	if err != nil || done || len(conns) != 1 {
		t.Fatalf("no-done decode: conns=%d done=%v err=%v", len(conns), done, err)
	}

	// 序号不匹配的消息被跳过。
	mismatch := append(buildDiagMsg(6, afInet, 1, 1, 2, src4, dst4, 1, 2), buildDoneMsg(5)...)
	conns, done, err = DecodeSockDiagMessages(mismatch, 5)
	if err != nil || !done || len(conns) != 0 {
		t.Fatalf("seq mismatch: conns=%d done=%v err=%v", len(conns), done, err)
	}

	// expectedSeq=0 时接受任意序号。
	conns, _, err = DecodeSockDiagMessages(buildDiagMsg(77, afInet, 1, 1, 2, src4, dst4, 1, 2), 0)
	if err != nil || len(conns) != 1 {
		t.Fatalf("seq zero: conns=%d err=%v", len(conns), err)
	}

	// NLMSG_ERROR：ACK(0) 视为完成，负错误码返回错误。
	if _, done, err := DecodeSockDiagMessages(buildErrorMsg(5, 0), 5); err != nil || !done {
		t.Fatalf("ack error msg: done=%v err=%v", done, err)
	}
	if _, _, err := DecodeSockDiagMessages(buildErrorMsg(5, -13), 5); err == nil || !strings.Contains(strings.ToLower(err.Error()), "permission denied") {
		t.Fatalf("expected permission error, got %v", err)
	}
	if _, _, err := DecodeSockDiagMessages(buildNetlinkMsg(5, nlmsgError, []byte{1, 2}), 5); err == nil {
		t.Fatal("expected truncated nlmsg_error error")
	}

	// 畸形长度。
	if _, _, err := DecodeSockDiagMessages([]byte{4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, 5); err == nil {
		t.Fatal("expected msgLen < header error")
	}
	bad := buildDoneMsg(5)
	binary.NativeEndian.PutUint32(bad[0:4], 1000)
	if _, _, err := DecodeSockDiagMessages(bad, 5); err == nil {
		t.Fatal("expected msgLen > buffer error")
	}

	// 不支持的地址族。
	badFam := buildNetlinkMsg(5, sockDiagByFamily, make([]byte, inetDiagMsgLen))
	if _, _, err := DecodeSockDiagMessages(badFam, 5); err == nil {
		t.Fatal("expected unsupported family error")
	}
	// 短 inet_diag_msg。
	shortMsg := buildNetlinkMsg(5, sockDiagByFamily, make([]byte, 10))
	if _, _, err := DecodeSockDiagMessages(shortMsg, 5); err == nil {
		t.Fatal("expected short msg error")
	}
	// 未知消息类型与 NOOP/OVERRUN 忽略，后续 DONE 生效。
	unknown := append(buildNetlinkMsg(5, 99, []byte{1, 2, 3, 4}), buildNetlinkMsg(5, nlmsgNoop, nil)...)
	unknown = append(unknown, buildNetlinkMsg(5, nlmsgOverrun, nil)...)
	unknown = append(unknown, buildDoneMsg(5)...)
	if _, done, err := DecodeSockDiagMessages(unknown, 5); err != nil || !done {
		t.Fatalf("unknown msg types: done=%v err=%v", done, err)
	}
	if protoLabelForFamily(afInet) != "tcp" || protoLabelForFamily(afInet6) != "tcp6" {
		t.Fatal("unexpected proto labels")
	}
}
