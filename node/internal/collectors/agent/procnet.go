package agent

import (
	"bufio"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
)

// ParseProcNet 解析 /proc/net/tcp 或 /proc/net/tcp6 内容。
// proto 为 "tcp" 或 "tcp6"。
func ParseProcNet(r io.Reader, proto string) ([]Conn, error) {
	if proto != "tcp" && proto != "tcp6" {
		return nil, fmt.Errorf("unsupported proc net proto %q", proto)
	}
	family := 4
	isV6 := false
	if proto == "tcp6" {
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

// ParseProcAddr 解析 /proc/net 中的地址:端口十六进制字符串。
// IPv4 为 8 位十六进制小端字；IPv6 为 4 个 32 位小端字（共 32 位十六进制）。
// 端口为 4 位十六进制主机字节序数值。
func ParseProcAddr(s string, ipv6 bool) (string, uint16, error) {
	addrHex, portHex, ok := strings.Cut(strings.TrimSpace(s), ":")
	if !ok {
		return "", 0, fmt.Errorf("missing port separator in %q", s)
	}
	port64, err := strconv.ParseUint(portHex, 16, 16)
	if err != nil {
		return "", 0, fmt.Errorf("invalid port %q: %w", portHex, err)
	}
	wantHexLen := 8
	if ipv6 {
		wantHexLen = 32
	}
	if len(addrHex) != wantHexLen {
		return "", 0, fmt.Errorf("invalid address length %d in %q (want %d)", len(addrHex), s, wantHexLen)
	}
	raw, err := hex.DecodeString(addrHex)
	if err != nil {
		return "", 0, fmt.Errorf("invalid address hex %q: %w", addrHex, err)
	}
	if !ipv6 {
		// IPv4 在 /proc/net 中按主机字节序以 32 位十六进制表示，需要按字节反转。
		ip := net.IPv4(raw[3], raw[2], raw[1], raw[0]).String()
		return ip, uint16(port64), nil
	}
	// IPv6 为 4 个 32 位字，每个字内部按主机字节序小端存储。
	ip := make(net.IP, net.IPv6len)
	for w := 0; w < 4; w++ {
		base := w * 4
		ip[base+0] = raw[base+3]
		ip[base+1] = raw[base+2]
		ip[base+2] = raw[base+1]
		ip[base+3] = raw[base+0]
	}
	return ip.String(), uint16(port64), nil
}
