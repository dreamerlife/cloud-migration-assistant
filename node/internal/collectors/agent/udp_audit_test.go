package agent

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

func TestUDPConnectionRequiresEventAndOwnedEndpoint(t *testing.T) {
	const event = `<Event xmlns="http://schemas.microsoft.com/win/2004/08/events/event"><System><EventID>5156</EventID><TimeCreated SystemTime="2026-12-25T10:00:00.123Z"/></System><EventData><Data Name="ProcessID">123</Data><Data Name="Protocol">%s</Data><Data Name="Direction">%s</Data><Data Name="SourceAddress">%s</Data><Data Name="SourcePort">%d</Data><Data Name="DestAddress">%s</Data><Data Name="DestPort">%d</Data></EventData></Event>`
	now := time.Date(2026, 12, 25, 10, 0, 1, 0, time.UTC)
	endpoints := []Conn{{Proto: "udp", Family: 4, LocalAddr: "0.0.0.0", LocalPort: 54321, PID: 123}, {Proto: "udp6", Family: 6, LocalAddr: "2001:db8::1", LocalPort: 1234, PID: 123}}
	outbound := fmt.Sprintf(event, "17", "%%14593", "192.0.2.1", 54321, "192.0.2.2", 53)
	inbound := fmt.Sprintf(event, "17", "%%14592", "2001:db8::2", 1000, "2001:db8::1", 1234)
	for _, raw := range []string{outbound, inbound} {
		cn, ok := auditUDPConn(raw, now, endpoints)
		if !ok || cn.PID != 123 || !cn.reportable() || !cn.Trackable() {
			t.Fatalf("missing connection: %+v", cn)
		}
		if raw == inbound && (cn.RemoteAddr != "2001:db8::2" || cn.RemotePort != 1000 || cn.Proto != "udp6") {
			t.Fatal(cn)
		}
		if raw == outbound && (cn.RemoteAddr != "192.0.2.2" || cn.RemotePort != 53 || cn.LocalAddr != "192.0.2.1") {
			t.Fatal(cn)
		}
		tr := newTracker(trackerConfig{})
		tr.ApplyPoll([]Conn{cn}, now)
		if got := ToProtoConnections(cn.LocalAddr, tr.Snapshot(), agentTestDir(t)); len(got) != 1 || got[0].Protocol != cn.Proto {
			t.Fatalf("not reported: %v", got)
		}
	}
	for _, raw := range []string{"invalid", fmt.Sprintf(event, "6", "%%14593", "192.0.2.1", 54321, "192.0.2.2", 53), fmt.Sprintf(event, "17", "%%14593", "192.0.2.1", 54321, "0.0.0.0", 0)} {
		if _, ok := auditUDPConn(raw, now, endpoints); ok {
			t.Fatal("invalid event accepted")
		}
	}
	if _, ok := auditUDPConn(outbound, now.Add(time.Minute), endpoints); ok {
		t.Fatal("old event accepted")
	}
	endpoints[0].PID = 124
	if _, ok := auditUDPConn(outbound, now, endpoints); ok {
		t.Fatal("reused port accepted")
	}
}

// 订阅查询仅按提供者与 EventID 过滤；UDP 判定统一在事件 XML 解析阶段按 Protocol=17 完成。
func TestUDPAuditQueryDefersProtocolFilterToXML(t *testing.T) {
	q := udpAuditEventQuery
	if !strings.Contains(q, "Microsoft-Windows-Security-Auditing") || !strings.Contains(q, "EventID=5156") {
		t.Fatalf("subscription query must select 5156 events only: %s", q)
	}
	if strings.Contains(q, "EventData") || strings.Contains(q, "Protocol") {
		t.Fatalf("subscription query must not rely on EventData Protocol filtering: %s", q)
	}
	raw := `<Event><System><EventID>5156</EventID><TimeCreated SystemTime="2026-12-25T10:00:00Z"/></System><EventData><Data Name="ProcessID">123</Data><Data Name="Protocol">17</Data><Data Name="Direction">%%14593</Data><Data Name="SourceAddress">192.0.2.1</Data><Data Name="SourcePort">54321</Data><Data Name="DestAddress">192.0.2.2</Data><Data Name="DestPort">53</Data></EventData></Event>`
	endpoints := []Conn{{Proto: "udp", Family: 4, LocalAddr: "192.0.2.1", LocalPort: 54321, PID: 123}}
	if _, ok := auditUDPConn(raw, time.Date(2026, 12, 25, 10, 0, 1, 0, time.UTC), endpoints); !ok {
		t.Fatal("Protocol=17 UDP event rejected")
	}
	if _, ok := auditUDPConn(strings.Replace(raw, ">17<", ">6<", 1), time.Date(2026, 12, 25, 10, 0, 1, 0, time.UTC), endpoints); ok {
		t.Fatal("Protocol=6 event accepted as UDP")
	}
}
