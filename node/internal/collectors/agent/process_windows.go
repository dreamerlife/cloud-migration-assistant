//go:build windows

package agent

import (
	"fmt"
	"path/filepath"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// ProcessCommandLineInformation 对应 PROCESSINFOCLASS.ProcessCommandLineInformation（winternl.h）。
const processCommandLineInformation = 60

// 进程名/命令行缓存：同一 PID 在多个连接、多个 10 秒采样周期内只查询一次。
// 缓存以进程创建时间校验 PID 复用；过期或被回收后重新查询。
const (
	processInfoCacheTTL = 60 * time.Second
	processInfoCacheMax = 4096
)

type processInfoCacheEntry struct {
	creation  uint64
	name      string
	args      []string
	argsOK    bool
	expiresAt time.Time
}

var (
	processInfoMu    sync.Mutex
	processInfoCache = make(map[uint32]processInfoCacheEntry)
)

// unicodeString 对应 64 位 Windows 的 UNICODE_STRING 布局（Length/MaximumLength 后接指针）。
type unicodeString struct {
	Length        uint16
	MaximumLength uint16
	Buffer        *uint16
}

// ResolveInodePIDs Windows 的 GetExtendedTcpTable / GetExtendedUdpTable 直接返回 OwningPid，
// 无需按 socket inode 反查进程，返回空映射以保持调用方一致。
func ResolveInodePIDs(string) map[uint64]uint32 { return nil }

func openProcessForQuery(pid uint32) (windows.Handle, error) {
	if pid == 0 {
		return 0, fmt.Errorf("invalid pid 0")
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return 0, fmt.Errorf("open process %d: %w", pid, err)
	}
	return h, nil
}

func processCreationTime(h windows.Handle) (uint64, bool) {
	var creation, exit, kernel, user windows.Filetime
	if err := windows.GetProcessTimes(h, &creation, &exit, &kernel, &user); err != nil {
		return 0, false
	}
	return uint64(creation.HighDateTime)<<32 | uint64(creation.LowDateTime), true
}

func processCommFromHandle(h windows.Handle) string {
	buf := make([]uint16, 4096)
	size := uint32(len(buf))
	if err := windows.QueryFullProcessImageName(h, 0, &buf[0], &size); err != nil {
		return ""
	}
	return filepath.Base(windows.UTF16ToString(buf[:size]))
}

func processCommandLineFromHandle(h windows.Handle) (string, error) {
	var required uint32
	_ = windows.NtQueryInformationProcess(h, processCommandLineInformation, nil, 0, &required)
	if required == 0 || required > 1<<17 {
		return "", fmt.Errorf("query command line length: required=%d", required)
	}
	buf := make([]byte, required)
	var returned uint32
	if err := windows.NtQueryInformationProcess(h, processCommandLineInformation, unsafe.Pointer(&buf[0]), required, &returned); err != nil {
		return "", fmt.Errorf("query command line: %w", err)
	}
	us := (*unicodeString)(unsafe.Pointer(&buf[0]))
	if us.Length == 0 || us.Buffer == nil {
		return "", nil
	}
	cmd := windows.UTF16ToString(unsafe.Slice(us.Buffer, int(us.Length)/2))
	return cmd, nil
}

func processArgsFromHandle(h windows.Handle) ([]string, error) {
	cmd, err := processCommandLineFromHandle(h)
	if err != nil {
		return nil, err
	}
	return splitWindowsCommandLine(cmd), nil
}

// ReadProcessComm 读取指定 PID 的进程映像名（QueryFullProcessImageNameW，失败返回空串）。
func ReadProcessComm(_ string, pid uint32) string {
	h, err := openProcessForQuery(pid)
	if err != nil {
		return ""
	}
	defer func() { _ = windows.CloseHandle(h) }()
	return processCommFromHandle(h)
}

// ReadProcessArgs 读取指定 PID 的启动命令行并拆分为参数列表。
// 进程无权限或已退出时返回错误，调用方按“仅上报进程名”降级，不崩溃。
func ReadProcessArgs(_ string, pid uint32) ([]string, error) {
	h, err := openProcessForQuery(pid)
	if err != nil {
		return nil, err
	}
	defer func() { _ = windows.CloseHandle(h) }()
	return processArgsFromHandle(h)
}

// readProcessInfoCached 返回进程名、启动参数与参数是否可读；同一进程（PID + 创建时间）
// 在 TTL 内复用缓存结果，避免每条连接、每个采样周期重复查询进程信息。
func readProcessInfoCached(_ string, pid uint32) (string, []string, bool) {
	h, err := openProcessForQuery(pid)
	if err != nil {
		return "", nil, false
	}
	defer func() { _ = windows.CloseHandle(h) }()
	creation, hasCreation := processCreationTime(h)
	now := time.Now()
	if hasCreation {
		processInfoMu.Lock()
		entry, ok := processInfoCache[pid]
		processInfoMu.Unlock()
		if ok && entry.creation == creation && now.Before(entry.expiresAt) {
			return entry.name, entry.args, entry.argsOK
		}
	}
	name := processCommFromHandle(h)
	args, argsErr := processArgsFromHandle(h)
	entry := processInfoCacheEntry{
		creation:  creation,
		name:      name,
		args:      args,
		argsOK:    argsErr == nil,
		expiresAt: now.Add(processInfoCacheTTL),
	}
	if hasCreation && (name != "" || argsErr == nil) {
		processInfoMu.Lock()
		if len(processInfoCache) >= processInfoCacheMax {
			for key, value := range processInfoCache {
				if now.After(value.expiresAt) {
					delete(processInfoCache, key)
				}
			}
			if len(processInfoCache) >= processInfoCacheMax {
				processInfoCache = make(map[uint32]processInfoCacheEntry)
			}
		}
		processInfoCache[pid] = entry
		processInfoMu.Unlock()
	}
	return name, args, argsErr == nil
}
