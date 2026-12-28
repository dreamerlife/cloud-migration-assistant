package agent

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"syscall"
)

// Linux netlink INET_DIAG 协议常量（与 linux/netlink.h、linux/sock_diag.h、linux/inet_diag.h 一致）。
const (
	netlinkHeaderLen   = 16
	sockDiagByFamily   = 20
	nlmFRequest        = 0x01
	nlmFRoot           = 0x100
	nlmFMatch          = 0x200
	nlmFDump           = nlmFRoot | nlmFMatch
	nlmsgNoop          = 1
	nlmsgError         = 2
	nlmsgDone          = 3
	nlmsgOverrun       = 4
	inetDiagReqV2Len   = 56
	inetDiagMsgLen     = 72
	inetDiagStatesAll  = 0xffffffff
	afInet             = 2
	afInet6            = 10
	familyIPv4         = 4
	familyIPv6         = 6
	netlinkInetDiag    = 4
	socketRecvTimeoutS = 2
)

// EncodeSockDiagRequest 构造 inet_diag_req_v2 转储请求（SOCK_DIAG_BY_FAMILY + NLM_F_DUMP）。
// family 为 AF_INET(2) 或 AF_INET6(10)，protocol 为 IPPROTO_TCP(6)。
func EncodeSockDiagRequest(family, protocol uint8, states uint32, seq uint32) []byte {
	buf := make([]byte, netlinkHeaderLen+inetDiagReqV2Len)
	ne := binary.NativeEndian
	// nlmsghdr（16 字节）
	ne.PutUint32(buf[0:4], uint32(len(buf)))
	ne.PutUint16(buf[4:6], sockDiagByFamily)
	ne.PutUint16(buf[6:8], nlmFRequest|nlmFDump)
	ne.PutUint32(buf[8:12], seq)
	ne.PutUint32(buf[12:16], 0) // nlmsg_pid=0 由内核填充
	// inet_diag_req_v2（56 字节）
	off := netlinkHeaderLen
	buf[off] = family
	buf[off+1] = protocol
	buf[off+2] = 0 // idiag_ext
	buf[off+3] = 0 // pad
	ne.PutUint32(buf[off+4:off+8], states)
	// id（48 字节）全 0 表示匹配所有连接。
	return buf
}

// DecodeSockDiagMessages 解码一次 recv 到的 netlink 数据报，可能包含多条 nlmsghdr 消息。
// 返回解析出的连接、是否收到 NLMSG_DONE 以及错误。
func DecodeSockDiagMessages(buf []byte, expectedSeq uint32) ([]Conn, bool, error) {
	ne := binary.NativeEndian
	var conns []Conn
	off := 0
	for off+netlinkHeaderLen <= len(buf) {
		msgLen := int(ne.Uint32(buf[off : off+4]))
		if msgLen < netlinkHeaderLen {
			return conns, false, fmt.Errorf("netlink message length %d < header", msgLen)
		}
		if off+msgLen > len(buf) {
			return conns, false, fmt.Errorf("netlink message length %d exceeds buffer remaining %d", msgLen, len(buf)-off)
		}
		msgType := ne.Uint16(buf[off+4 : off+6])
		seq := ne.Uint32(buf[off+8 : off+12])
		payload := buf[off+netlinkHeaderLen : off+msgLen]
		if expectedSeq != 0 && seq != expectedSeq {
			off += nlmsgAlign(msgLen)
			continue
		}
		switch msgType {
		case nlmsgDone:
			return conns, true, nil
		case nlmsgError:
			if len(payload) < 4 {
				return conns, false, errors.New("truncated nlmsg_error payload")
			}
			code := int32(ne.Uint32(payload[0:4]))
			if code == 0 {
				return conns, true, nil
			}
			errno := syscall.Errno(-code)
			return conns, false, fmt.Errorf("sock_diag netlink error: %d (%s)", code, netlinkErrnoText(errno))
		case sockDiagByFamily:
			conn, err := decodeInetDiagMsg(payload)
			if err != nil {
				return conns, false, err
			}
			conns = append(conns, conn)
		case nlmsgNoop, nlmsgOverrun:
			// 忽略
		default:
			// 未知消息类型忽略（向前兼容）。
		}
		next := off + nlmsgAlign(msgLen)
		if next <= off {
			break
		}
		off = next
	}
	return conns, false, nil
}

func nlmsgAlign(n int) int {
	const align = 4
	return (n + align - 1) &^ (align - 1)
}

// netlinkErrnoText 为 netlink 负错误码（Linux errno）提供跨平台一致的文本：
// Windows 上 syscall.Errno(13).Error() 会按 Win32 错误码翻译成无关文本，且该解码器单测在 Windows 运行。
func netlinkErrnoText(errno syscall.Errno) string {
	switch int(errno) {
	case 1:
		return "operation not permitted"
	case 13:
		return "permission denied"
	default:
		return errno.Error()
	}
}

// decodeInetDiagMsg 解码单条 struct inet_diag_msg（含其后 rtattr，忽略扩展属性）。
func decodeInetDiagMsg(p []byte) (Conn, error) {
	if len(p) < inetDiagMsgLen {
		return Conn{}, fmt.Errorf("inet_diag_msg too short: %d < %d", len(p), inetDiagMsgLen)
	}
	ne := binary.NativeEndian
	family := p[0]
	state := int(p[1])
	// sockid 位于偏移 4：
	// sport(2) dport(2) src[4](16) dst[4](16) if(4) cookie[2](8)
	sport := binary.BigEndian.Uint16(p[4:6])
	dport := binary.BigEndian.Uint16(p[6:8])
	src := p[8:24]
	dst := p[24:40]
	var proto, localAddr, remoteAddr string
	var fam int
	switch family {
	case afInet:
		proto = "tcp"
		fam = familyIPv4
		localAddr = net.IP(append([]byte(nil), src[:4]...)).String()
		remoteAddr = net.IP(append([]byte(nil), dst[:4]...)).String()
	case afInet6:
		proto = "tcp6"
		fam = familyIPv6
		localAddr = net.IP(append([]byte(nil), src[:16]...)).String()
		remoteAddr = net.IP(append([]byte(nil), dst[:16]...)).String()
	default:
		return Conn{}, fmt.Errorf("unsupported inet_diag family %d", family)
	}
	uid := ne.Uint32(p[64:68])
	inode := uint64(ne.Uint32(p[68:72]))
	return Conn{
		Proto:      proto,
		Family:     fam,
		LocalAddr:  localAddr,
		LocalPort:  sport,
		RemoteAddr: remoteAddr,
		RemotePort: dport,
		State:      state,
		StateName:  TCPStateName(state),
		UID:        uid,
		Inode:      inode,
	}, nil
}

// sockDiagCollect 平台实现（测试可替换）。
var sockDiagCollect = collectSockDiagPlatform

func protoLabelForFamily(family uint8) string {
	if family == afInet6 {
		return "tcp6"
	}
	return "tcp"
}
