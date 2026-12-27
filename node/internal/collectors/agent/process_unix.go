//go:build linux || darwin

package agent

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

// ResolveInodePIDs 扫描 /proc/<pid>/fd，建立 socket inode → PID 映射。
// 无法读取的进程（权限不足或已退出）直接跳过。
func ResolveInodePIDs(procRoot string) map[uint64]uint32 {
	if procRoot == "" {
		procRoot = "/proc"
	}
	out := make(map[uint64]uint32)
	entries, err := os.ReadDir(procRoot)
	if err != nil {
		return out
	}
	for _, entry := range entries {
		if !entry.IsDir() {
			continue
		}
		pid64, err := strconv.ParseUint(entry.Name(), 10, 32)
		if err != nil || pid64 == 0 {
			continue
		}
		fdDir := filepath.Join(procRoot, entry.Name(), "fd")
		fds, err := os.ReadDir(fdDir)
		if err != nil {
			continue
		}
		for _, fd := range fds {
			target, err := os.Readlink(filepath.Join(fdDir, fd.Name()))
			if err != nil {
				continue
			}
			if !strings.HasPrefix(target, "socket:[") || !strings.HasSuffix(target, "]") {
				continue
			}
			inode, err := strconv.ParseUint(target[len("socket:["):len(target)-1], 10, 64)
			if err != nil || inode == 0 {
				continue
			}
			if _, exists := out[inode]; !exists {
				out[inode] = uint32(pid64)
			}
		}
	}
	return out
}

// ReadProcessComm 读取 /proc/<pid>/comm（进程名）。
func ReadProcessComm(procRoot string, pid uint32) string {
	if procRoot == "" {
		procRoot = "/proc"
	}
	data, err := os.ReadFile(filepath.Join(procRoot, strconv.FormatUint(uint64(pid), 10), "comm"))
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(data))
}

// ReadProcessArgs 读取指定 PID 的启动参数列表（支持自定义 procRoot 便于单测）。
func ReadProcessArgs(procRoot string, pid uint32) ([]string, error) {
	if procRoot == "" {
		procRoot = "/proc"
	}
	path := filepath.Join(procRoot, strconv.FormatUint(uint64(pid), 10), "cmdline")
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	return ParseCmdlineBytes(data), nil
}

// readProcessInfoCached 读取进程名、启动参数与参数是否可读；Linux/darwin 单次 /proc 读取开销小，不跨调用缓存。
func readProcessInfoCached(procRoot string, pid uint32) (string, []string, bool) {
	name := ReadProcessComm(procRoot, pid)
	args, err := ReadProcessArgs(procRoot, pid)
	return name, args, err == nil
}
