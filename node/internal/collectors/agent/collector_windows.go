//go:build windows

package agent

// probePlatformCapabilities Windows：固定 poll 模式，上报回退原因 windows_no_ebpf。
func (c *Collector) probePlatformCapabilities(caps Capabilities, _ KernelVersion, _ error) (Capabilities, ebpfSource) {
	caps.ProcNetAvailable = false
	caps.SockDiagAvailable = false
	caps.EBPF = EBPFCapability{KernelEligible: false, Active: false, Reason: WindowsNoEBPFReason}
	caps.Mode = ModePoll
	caps.Fallback = true
	caps.FallbackReason = WindowsNoEBPFReason
	return caps, nil
}

// pollOncePlatform Windows：通过 GetExtendedTcpTable / GetExtendedUdpTable 取 TCP 与 UDP 表。
func (c *Collector) pollOncePlatform() ([]Conn, int, []string) {
	var conns, endpoints []Conn
	var errs []string
	success := 0
	for _, q := range []struct {
		name string
		run  func() ([]Conn, error)
	}{
		{"tcp", func() ([]Conn, error) { return queryWindowsTCPTable(winAFInet) }},
		{"tcp6", func() ([]Conn, error) { return queryWindowsTCPTable(winAFInet6) }},
		{"udp", func() ([]Conn, error) { return queryWindowsUDPTable(winAFInet) }},
		{"udp6", func() ([]Conn, error) { return queryWindowsUDPTable(winAFInet6) }},
	} {
		cs, err := q.run()
		if err != nil {
			errs = append(errs, q.name+": "+err.Error())
			continue
		}
		success++
		if q.name == "udp" || q.name == "udp6" {
			endpoints = append(endpoints, cs...)
		} else {
			conns = append(conns, cs...)
		}
	}
	udp, err := c.udp.poll(c.now(), endpoints)
	if err != nil {
		errs = append(errs, err.Error())
	}
	if len(udp) > 0 {
		c.udpObserved.Store(true)
	}
	return append(conns, udp...), success, errs
}
