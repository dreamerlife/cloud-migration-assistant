package agent

import (
	"bufio"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

// ParseProcNetUDP 解析 /proc/net/udp 或 /proc/net/udp6 内容。
// proto 为 "udp" 或 "udp6"。
func ParseProcNetUDP(r io.Reader, proto string) ([]Conn, error) {
	if proto != "udp" && proto != "udp6" {
		return nil, fmt.Errorf("unsupported proc net udp proto %q", proto)
	}
	family := 4
	isV6 := false
	if proto == "udp6" {
		family = 6
		isV6 = true
	}
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 0, 64*1024), 1024*1024)
	var conns []Conn
	lineNo := 0
	for sc.Scan() {
		lineNo++
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, "sl") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 10 {
			return nil, fmt.Errorf("proc net %s line %d: expected at least 10 fields, got %d", proto, lineNo, len(fields))
		}
		localIP, localPort, err := ParseProcAddr(fields[1], isV6)
		if err != nil {
			return nil, fmt.Errorf("proc net %s line %d local address: %w", proto, lineNo, err)
		}
		remoteIP, remotePort, err := ParseProcAddr(fields[2], isV6)
		if err != nil {
			return nil, fmt.Errorf("proc net %s line %d remote address: %w", proto, lineNo, err)
		}
		state64, err := strconv.ParseUint(fields[3], 16, 8)
		if err != nil {
			return nil, fmt.Errorf("proc net %s line %d state: %w", proto, lineNo, err)
		}
		uid64, err := strconv.ParseUint(fields[7], 10, 32)
		if err != nil {
			return nil, fmt.Errorf("proc net %s line %d uid: %w", proto, lineNo, err)
		}
		inode64, err := strconv.ParseUint(fields[9], 10, 64)
		if err != nil {
			return nil, fmt.Errorf("proc net %s line %d inode: %w", proto, lineNo, err)
		}
		state := int(state64)
		conns = append(conns, Conn{
			Proto:      proto,
			Family:     family,
			LocalAddr:  localIP,
			LocalPort:  localPort,
			RemoteAddr: remoteIP,
			RemotePort: remotePort,
			State:      state,
			StateName:  TCPStateName(state),
			UID:        uint32(uid64),
			Inode:      inode64,
		})
	}
	if err := sc.Err(); err != nil {
		return nil, fmt.Errorf("read proc net %s: %w", proto, err)
	}
	return conns, nil
}

// ParseCmdlineBytes 解析 /proc/<pid>/cmdline 中以 NUL 分隔的启动参数。
func ParseCmdlineBytes(data []byte) []string {
	if len(data) == 0 {
		return nil
	}
	parts := strings.Split(string(data), "\x00")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if p != "" {
			out = append(out, p)
		}
	}
	return out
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
