package agent

import (
	"encoding/binary"
	"net"
	"unsafe"
)

// Windows GetExtendedTcpTable / GetExtendedUdpTable 返回的 MIB 行结构与纯解析逻辑。
// 解析与计算不依赖 Win32 调用，可在任意平台单测。
// winMibTCPRowOwnerPID 对应 MIB_TCPROW_OWNER_PID（tcpmib.h），24 字节。
type winMibTCPRowOwnerPID struct {
	State      uint32
	LocalAddr  uint32
	LocalPort  uint32
	RemoteAddr uint32
	RemotePort uint32
	OwningPID  uint32
}

// winMibTCP6RowOwnerPID 对应 MIB_TCP6ROW_OWNER_PID（tcpmib.h），56 字节。
type winMibTCP6RowOwnerPID struct {
	LocalAddr     [16]byte
	LocalScopeID  uint32
	LocalPort     uint32
	RemoteAddr    [16]byte
	RemoteScopeID uint32
	RemotePort    uint32
	State         uint32
	OwningPID     uint32
}

// winMibUDPRowOwnerPID 对应 MIB_UDPROW_OWNER_PID（tcpmib.h），12 字节（仅本地端点）。
type winMibUDPRowOwnerPID struct {
	LocalAddr uint32
	LocalPort uint32
	OwningPID uint32
}

// winMibUDP6RowOwnerPID 对应 MIB_UDP6ROW_OWNER_PID（tcpmib.h），28 字节（仅本地端点）。
type winMibUDP6RowOwnerPID struct {
	LocalAddr    [16]byte
	LocalScopeID uint32
	LocalPort    uint32
	OwningPID    uint32
}

// winPort 把 Windows 表里的端口字段（网络字节序）转为主机序端口号。
func winPort(p uint32) uint16 {
	return uint16(p&0xff)<<8 | uint16((p>>8)&0xff)
}

// winIPv4 把 MIB 行里的 IPv4 地址字段（内存小端 DWORD）转为点分十进制。
func winIPv4(addr uint32) string {
	return net.IPv4(byte(addr), byte(addr>>8), byte(addr>>16), byte(addr>>24)).String()
}

// winTCPState 把 MIB_TCP_STATE 映射为包内统一 TCP 状态（与 Linux TCP_* 常量一致）。
// 未知状态返回 0（不可跟踪），避免未识别状态被误报为活动连接。
func winTCPState(state uint32) int {
	switch state {
	case 1:
		return TCPClose // CLOSED
	case 2:
		return TCPListen // LISTEN
	case 3:
		return TCPSynSent // SYN_SENT
	case 4:
		return TCPSynRecv // SYN_RECEIVED
	case 5:
		return TCPEstablished // ESTABLISHED
	case 6:
		return TCPFinWait1 // FIN_WAIT1
	case 7:
		return TCPFinWait2 // FIN_WAIT2
	case 8:
		return TCPCloseWait // CLOSE_WAIT
	case 9:
		return TCPClosing // CLOSING
	case 10:
		return TCPLastAck // LAST_ACK
	case 11:
		return TCPTimeWait // TIME_WAIT
	case 12:
		return TCPClose // DELETE_TCB
	default:
		return 0
	}
}

func winTableRows(buf []byte, rowSize int) int {
	if len(buf) < 4 || rowSize <= 0 {
		return 0
	}
	n := int(binary.LittleEndian.Uint32(buf[:4]))
	if maxRows := (len(buf) - 4) / rowSize; n > maxRows {
		n = maxRows
	}
	return n
}

// parseWinTCPTableIPv4 解析 MIB_TCPTABLE_OWNER_PID 原始缓冲。
func parseWinTCPTableIPv4(buf []byte) []Conn {
	rowSize := int(unsafe.Sizeof(winMibTCPRowOwnerPID{}))
	n := winTableRows(buf, rowSize)
	if n == 0 {
		return nil
	}
	conns := make([]Conn, 0, n)
	for i := 0; i < n; i++ {
		row := (*winMibTCPRowOwnerPID)(unsafe.Pointer(&buf[4+i*rowSize]))
		state := winTCPState(row.State)
		conns = append(conns, Conn{
			Proto:      "tcp",
			Family:     4,
			LocalAddr:  winIPv4(row.LocalAddr),
			LocalPort:  winPort(row.LocalPort),
			RemoteAddr: winIPv4(row.RemoteAddr),
			RemotePort: winPort(row.RemotePort),
			State:      state,
			StateName:  TCPStateName(state),
			PID:        row.OwningPID,
		})
	}
	return conns
}

// parseWinTCPTableIPv6 解析 MIB_TCP6TABLE_OWNER_PID 原始缓冲。
func parseWinTCPTableIPv6(buf []byte) []Conn {
	rowSize := int(unsafe.Sizeof(winMibTCP6RowOwnerPID{}))
	n := winTableRows(buf, rowSize)
	if n == 0 {
		return nil
	}
	conns := make([]Conn, 0, n)
	for i := 0; i < n; i++ {
		row := (*winMibTCP6RowOwnerPID)(unsafe.Pointer(&buf[4+i*rowSize]))
		state := winTCPState(row.State)
		conns = append(conns, Conn{
			Proto:      "tcp6",
			Family:     6,
			LocalAddr:  net.IP(row.LocalAddr[:]).String(),
			LocalPort:  winPort(row.LocalPort),
			RemoteAddr: net.IP(row.RemoteAddr[:]).String(),
			RemotePort: winPort(row.RemotePort),
			State:      state,
			StateName:  TCPStateName(state),
			PID:        row.OwningPID,
		})
	}
	return conns
}

// parseWinUDPTableIPv4 解析 MIB_UDPTABLE_OWNER_PID 原始缓冲。
// Windows UDP 表仅提供本地端点与 OwningPid（无远端地址），因此不设置 State，
// 不进入活动连接跟踪与 connection 上报（connection 需要 dst_ip/dst_port）。
func parseWinUDPTableIPv4(buf []byte) []Conn {
	rowSize := int(unsafe.Sizeof(winMibUDPRowOwnerPID{}))
	n := winTableRows(buf, rowSize)
	if n == 0 {
		return nil
	}
	conns := make([]Conn, 0, n)
	for i := 0; i < n; i++ {
		row := (*winMibUDPRowOwnerPID)(unsafe.Pointer(&buf[4+i*rowSize]))
		conns = append(conns, Conn{
			Proto:     "udp",
			Family:    4,
			LocalAddr: winIPv4(row.LocalAddr),
			LocalPort: winPort(row.LocalPort),
			PID:       row.OwningPID,
		})
	}
	return conns
}

// parseWinUDPTableIPv6 解析 MIB_UDP6TABLE_OWNER_PID 原始缓冲（仅本地端点）。
func parseWinUDPTableIPv6(buf []byte) []Conn {
	rowSize := int(unsafe.Sizeof(winMibUDP6RowOwnerPID{}))
	n := winTableRows(buf, rowSize)
	if n == 0 {
		return nil
	}
	conns := make([]Conn, 0, n)
	for i := 0; i < n; i++ {
		row := (*winMibUDP6RowOwnerPID)(unsafe.Pointer(&buf[4+i*rowSize]))
		conns = append(conns, Conn{
			Proto:     "udp6",
			Family:    6,
			LocalAddr: net.IP(row.LocalAddr[:]).String(),
			LocalPort: winPort(row.LocalPort),
			PID:       row.OwningPID,
		})
	}
	return conns
}
