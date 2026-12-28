//go:build windows

package agent

import (
	"fmt"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	winTCPTableOwnerPIDAll = 5  // TCP_TABLE_OWNER_PID_ALL
	winUDPTableOwnerPID    = 1  // UDP_TABLE_OWNER_PID
	winAFInet              = 2  // AF_INET
	winAFInet6             = 23 // AF_INET6
)

var (
	modIphlpapi             = windows.NewLazySystemDLL("iphlpapi.dll")
	procGetExtendedTcpTable = modIphlpapi.NewProc("GetExtendedTcpTable")
	procGetExtendedUdpTable = modIphlpapi.NewProc("GetExtendedUdpTable")
)

// getExtendedIPTable 调用 GetExtendedTcpTable / GetExtendedUdpTable 取原始表缓冲。
// 先取所需大小，再按大小读取。跟踪器按连接键合并，无需让系统每秒排序四张表。
func getExtendedIPTable(proc *windows.LazyProc, family, tableClass uint32) ([]byte, error) {
	var size uint32
	for attempt := 0; attempt < 3; attempt++ {
		var buf []byte
		ptr := uintptr(0)
		if size > 0 {
			buf = make([]byte, size)
			ptr = uintptr(unsafe.Pointer(&buf[0]))
		}
		r1, _, _ := proc.Call(ptr, uintptr(unsafe.Pointer(&size)), 0, uintptr(family), uintptr(tableClass), 0)
		if r1 == 0 {
			return buf, nil
		}
		if windows.Errno(r1) == windows.ERROR_INSUFFICIENT_BUFFER {
			continue
		}
		return nil, fmt.Errorf("iphlpapi table query: %w", windows.Errno(r1))
	}
	return nil, fmt.Errorf("iphlpapi table query: buffer size did not stabilize")
}

// queryWindowsTCPTable 取 IPv4 或 IPv6 的 TCP 连接表并解析。
func queryWindowsTCPTable(family uint32) ([]Conn, error) {
	buf, err := getExtendedIPTable(procGetExtendedTcpTable, family, winTCPTableOwnerPIDAll)
	if err != nil {
		return nil, err
	}
	if family == winAFInet6 {
		return parseWinTCPTableIPv6(buf), nil
	}
	return parseWinTCPTableIPv4(buf), nil
}

// queryWindowsUDPTable 取 IPv4 或 IPv6 的 UDP 端点表并解析（仅本地端点，见 socktable_win_parse.go）。
func queryWindowsUDPTable(family uint32) ([]Conn, error) {
	buf, err := getExtendedIPTable(procGetExtendedUdpTable, family, winUDPTableOwnerPID)
	if err != nil {
		return nil, err
	}
	if family == winAFInet6 {
		return parseWinUDPTableIPv6(buf), nil
	}
	return parseWinUDPTableIPv4(buf), nil
}
