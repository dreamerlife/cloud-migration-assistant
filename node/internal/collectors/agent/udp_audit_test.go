package agent

import (
	"fmt"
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
		if got := ToProtoConnections(cn.LocalAddr, tr.Snapshot(), t.TempDir()); len(got) != 1 || got[0].Protocol != cn.Proto {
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
