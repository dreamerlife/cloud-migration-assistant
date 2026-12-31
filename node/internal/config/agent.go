package config

import (
	"context"
	"net"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// advertiseAddrPattern 限制 Agent 接入地址为 host:port，避免非法字符写入节点配置。
var advertiseAddrPattern = regexp.MustCompile(`^[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?:[0-9]{1,5}$`)

func ValidAgentAdvertiseAddr(addr string) bool {
	if len(addr) > 255 || !advertiseAddrPattern.MatchString(addr) {
		return false
	}
	port, err := strconv.Atoi(addr[strings.LastIndex(addr, ":")+1:])
	return err == nil && port >= 1 && port <= 65535
}

// DetectAgentAddress 只向内核查询到控制台或代理的 IPv4 出口，不发送 UDP 数据包。
func DetectAgentAddress(ctx context.Context, console, proxy string) string {
	if proxy == "" {
		proxy = os.Getenv("HTTPS_PROXY")
	}
	if proxy == "" {
		proxy = os.Getenv("https_proxy")
	}
	if proxy != "" {
		if u, err := url.Parse(proxy); err == nil && u.Hostname() != "" {
			console = net.JoinHostPort(u.Hostname(), "80")
		}
	}
	dialer := net.Dialer{Timeout: 3 * time.Second}
	if conn, err := dialer.DialContext(ctx, "udp4", console); err == nil {
		ip := conn.LocalAddr().(*net.UDPAddr).IP
		_ = conn.Close()
		if addr := selectAgentAddress(ip, nil); addr != "" {
			return addr
		}
	}
	addrs, err := net.InterfaceAddrs()
	if err != nil {
		return ""
	}
	var ips []net.IP
	for _, addr := range addrs {
		if network, ok := addr.(*net.IPNet); ok {
			ips = append(ips, network.IP)
		}
	}
	return selectAgentAddress(nil, ips)
}

func selectAgentAddress(route net.IP, ips []net.IP) string {
	if route.To4() != nil && route.IsGlobalUnicast() {
		return net.JoinHostPort(route.String(), "8443")
	}
	var candidate net.IP
	for _, ip := range ips {
		if ip.To4() == nil || !ip.IsGlobalUnicast() {
			continue
		}
		if candidate != nil && !candidate.Equal(ip) {
			return ""
		}
		candidate = ip
	}
	if candidate == nil {
		return ""
	}
	return net.JoinHostPort(candidate.String(), "8443")
}

// PrepareAgentAddress 补齐未登记接入地址的存量节点；显式监听时使用其端口。
func (c *Config) PrepareAgentAddress(ctx context.Context) {
	if c.AgentListen == "" || strings.EqualFold(c.AgentListen, "off") {
		c.AgentAdvertiseAddr = ""
		return
	}
	if c.AgentAdvertiseAddr != "" {
		return
	}
	host, port, err := net.SplitHostPort(c.AgentListen)
	if err != nil {
		return
	}
	if host == "" || host == "0.0.0.0" || host == "::" {
		host, _, err = net.SplitHostPort(DetectAgentAddress(ctx, c.ConsoleAddr, c.HTTPSProxy))
		if err != nil {
			return
		}
	}
	if ip := net.ParseIP(host); ip != nil && !ip.IsGlobalUnicast() {
		return
	}
	if addr := net.JoinHostPort(host, port); ValidAgentAdvertiseAddr(addr) {
		c.AgentAdvertiseAddr = addr
	}
}
