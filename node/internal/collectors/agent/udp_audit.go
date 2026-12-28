//go:build windows || linux || darwin

package agent

import (
	"encoding/xml"
	"net/netip"
	"strconv"
	"time"
)

// udpAuditEventQuery 只按提供者与事件 ID 订阅已有的 5156 事件（不修改审计策略）。
// 不把 Protocol=17 放进事件日志 XPath 过滤：不同 Windows 版本/本地化环境下 EventData 字段过滤行为不一致，
// 统一在事件 XML 解析阶段按 Protocol=17 判断 UDP。
const udpAuditEventQuery = "*[System[Provider[@Name='Microsoft-Windows-Security-Auditing'] and EventID=5156]]"

// auditUDPConn 仅保留新鲜、方向明确、可与本机 UDP 表核对的允许连接事件。
// 不从本地监听端口推测远端，也不保存原始安全日志。
func auditUDPConn(raw string, now time.Time, endpoints []Conn) (Conn, bool) {
	var event struct {
		ID      int `xml:"System>EventID"`
		Created struct {
			Time time.Time `xml:"SystemTime,attr"`
		} `xml:"System>TimeCreated"`
		Fields []struct {
			Name  string `xml:"Name,attr"`
			Value string `xml:",chardata"`
		} `xml:"EventData>Data"`
	}
	if xml.Unmarshal([]byte(raw), &event) != nil || event.ID != 5156 {
		return Conn{}, false
	}
	if age := now.Sub(event.Created.Time); age < 0 || age > 10*time.Second {
		return Conn{}, false
	}
	fields := make(map[string]string, len(event.Fields))
	for _, f := range event.Fields {
		fields[f.Name] = f.Value
	}
	if fields["Protocol"] != "17" {
		return Conn{}, false
	}
	pid, err := strconv.ParseUint(fields["ProcessID"], 0, 32)
	if err != nil || pid == 0 {
		return Conn{}, false
	}
	local, remote := fields["SourceAddress"], fields["DestAddress"]
	lp, rp := fields["SourcePort"], fields["DestPort"]
	switch fields["Direction"] {
	case "%%14592": // 入站
		local, remote = remote, local
		lp, rp = rp, lp
	case "%%14593": // 出站
	default:
		return Conn{}, false
	}
	addr, err := netip.ParseAddr(local)
	if err != nil || addr.IsUnspecified() {
		return Conn{}, false
	}
	peer, err := netip.ParseAddr(remote)
	if err != nil || peer.IsUnspecified() {
		return Conn{}, false
	}
	addr, peer = addr.Unmap(), peer.Unmap()
	if addr.BitLen() != peer.BitLen() || addr.IsUnspecified() || peer.IsUnspecified() {
		return Conn{}, false
	}
	port, err := strconv.ParseUint(lp, 10, 16)
	if err != nil || port == 0 {
		return Conn{}, false
	}
	dest, err := strconv.ParseUint(rp, 10, 16)
	if err != nil || dest == 0 {
		return Conn{}, false
	}
	for _, ep := range endpoints {
		if ep.PID != uint32(pid) || ep.LocalPort != uint16(port) || (ep.Family == 4) != addr.Is4() {
			continue
		}
		if ep.LocalAddr != addr.String() && ep.LocalAddr != "0.0.0.0" && ep.LocalAddr != "::" {
			continue
		}
		ep.LocalAddr, ep.RemoteAddr, ep.RemotePort = addr.String(), peer.String(), uint16(dest)
		ep.State, ep.StateName = TCPEstablished, "UDP"
		return ep, true
	}
	return Conn{}, false
}
