package agent

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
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

// reportable 是否需要作为连接记录上报：必须有远端地址与端口。
func (c Conn) reportable() bool {
	if c.RemotePort == 0 || c.RemoteAddr == "" {
		return false
	}
	switch c.RemoteAddr {
	case "0.0.0.0", "::", "::ffff:0.0.0.0":
		return false
	}
	return true
}

// ToProtoConnections 将连接记录转换为协议 Connection（含进程名与启动参数）。
// 进程信息优先使用 eBPF 事件携带的 PID，否则按 socket inode 反查 /proc/<pid>/fd。
func ToProtoConnections(hostIP string, records []Record, procRoot string) []*nodev1.Connection {
	if len(records) == 0 {
		return nil
	}
	if procRoot == "" {
		procRoot = "/proc"
	}
	var inodePIDs map[uint64]uint32
	lookupPID := func(rec Record) uint32 {
		if rec.Conn.PID != 0 {
			return rec.Conn.PID
		}
		if rec.Conn.Inode == 0 {
			return 0
		}
		if inodePIDs == nil {
			inodePIDs = ResolveInodePIDs(procRoot)
		}
		return inodePIDs[rec.Conn.Inode]
	}
	out := make([]*nodev1.Connection, 0, len(records))
	for _, rec := range records {
		if !rec.Conn.reportable() {
			continue
		}
		proto := rec.Conn.Proto
		if proto == "" {
			proto = "tcp"
		}
		src := rec.Conn.LocalAddr
		if src == "" {
			src = hostIP
		}
		process := ""
		var args []string
		if pid := lookupPID(rec); pid != 0 {
			process = ReadProcessComm(procRoot, pid)
			if parsed, err := ReadProcessArgs(procRoot, pid); err == nil {
				args = parsed
			}
			if process == "" && len(args) > 0 {
				process = filepath.Base(args[0])
			}
		}
		firstSeen := rec.FirstSeen.Unix()
		lastSeen := rec.LastSeen.Unix()
		if rec.FirstSeen.IsZero() {
			firstSeen = 0
		}
		if rec.LastSeen.IsZero() {
			lastSeen = 0
		}
		out = append(out, &nodev1.Connection{
			SrcIp:       src,
			DstIp:       rec.Conn.RemoteAddr,
			DstPort:     int32(rec.Conn.RemotePort),
			Process:     process,
			FirstSeen:   firstSeen,
			LastSeen:    lastSeen,
			Count:       1,
			ProcessArgs: args,
			Protocol:    proto,
		})
	}
	return out
}

// ConnectionFilter 过滤未上报过或已更新的连接记录，避免每个采样周期重复上报同一连接。
type ConnectionFilter struct {
	seen      map[string]time.Time
	closed    map[string]bool
	lastPrune time.Time
}

// NewConnectionFilter 创建连接上报过滤器。
func NewConnectionFilter() *ConnectionFilter {
	return &ConnectionFilter{
		seen:   make(map[string]time.Time),
		closed: make(map[string]bool),
	}
}

// Select 返回自上次上报后有变化（新出现、最近活跃时间前进或首次关闭）的连接记录。
func (f *ConnectionFilter) Select(records []Record) []Record {
	if len(records) == 0 {
		return nil
	}
	if len(f.seen) > 4096 {
		f.prune(records)
	}
	out := make([]Record, 0, len(records))
	for _, rec := range records {
		prev, ok := f.seen[rec.Key]
		if ok && !rec.LastSeen.After(prev) && (!rec.Closed || f.closed[rec.Key]) {
			continue
		}
		f.seen[rec.Key] = rec.LastSeen
		if rec.Closed {
			f.closed[rec.Key] = true
		}
		out = append(out, rec)
	}
	return out
}

// prune 清理已不在跟踪器中的连接键，防止长期运行时映射无限增长。
func (f *ConnectionFilter) prune(records []Record) {
	now := time.Now()
	if !f.lastPrune.IsZero() && now.Sub(f.lastPrune) < time.Minute {
		return
	}
	f.lastPrune = now
	active := make(map[string]struct{}, len(records))
	for _, rec := range records {
		active[rec.Key] = struct{}{}
	}
	for key := range f.seen {
		if _, ok := active[key]; !ok {
			delete(f.seen, key)
			delete(f.closed, key)
		}
	}
}
