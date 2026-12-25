//go:build windows

package agent

import (
	"fmt"
	"path/filepath"
	"unsafe"

	"golang.org/x/sys/windows"
)

// ProcessCommandLineInformation 对应 PROCESSINFOCLASS.ProcessCommandLineInformation（winternl.h）。
const processCommandLineInformation = 60

// unicodeString 对应 64 位 Windows 的 UNICODE_STRING 布局（Length/MaximumLength 后接指针）。
type unicodeString struct {
	Length        uint16
	MaximumLength uint16
	Buffer        *uint16
}

// ResolveInodePIDs Windows 的 GetExtendedTcpTable / GetExtendedUdpTable 直接返回 OwningPid，
// 无需按 socket inode 反查进程，返回空映射以保持调用方一致。
func ResolveInodePIDs(string) map[uint64]uint32 { return nil }

// ReadProcessComm 读取指定 PID 的进程映像名（QueryFullProcessImageNameW，失败返回空串）。
func ReadProcessComm(_ string, pid uint32) string {
	if pid == 0 {
		return ""
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return ""
	}
	defer func() { _ = windows.CloseHandle(h) }()
	buf := make([]uint16, 4096)
	size := uint32(len(buf))
	if err := windows.QueryFullProcessImageName(h, 0, &buf[0], &size); err != nil {
		return ""
	}
	return filepath.Base(windows.UTF16ToString(buf[:size]))
}

// ReadProcessArgs 读取指定 PID 的启动命令行并拆分为参数列表。
// 进程无权限或已退出时返回错误，调用方按“仅上报进程名”降级，不崩溃。
func ReadProcessArgs(_ string, pid uint32) ([]string, error) {
	if pid == 0 {
		return nil, fmt.Errorf("invalid pid 0")
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return nil, fmt.Errorf("open process %d: %w", pid, err)
	}
	defer func() { _ = windows.CloseHandle(h) }()

	var required uint32
	_ = windows.NtQueryInformationProcess(h, processCommandLineInformation, nil, 0, &required)
	if required == 0 || required > 1<<17 {
		return nil, fmt.Errorf("query command line length for pid %d: required=%d", pid, required)
	}
	buf := make([]byte, required)
	var returned uint32
	if err := windows.NtQueryInformationProcess(h, processCommandLineInformation, unsafe.Pointer(&buf[0]), required, &returned); err != nil {
		return nil, fmt.Errorf("query command line for pid %d: %w", pid, err)
	}
	us := (*unicodeString)(unsafe.Pointer(&buf[0]))
	if us.Length == 0 || us.Buffer == nil {
		return nil, nil
	}
	cmd := windows.UTF16ToString(unsafe.Slice(us.Buffer, int(us.Length)/2))
	return splitWindowsCommandLine(cmd), nil
}
