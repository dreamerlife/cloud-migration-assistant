//go:build linux || darwin

package agent

import (
	"bytes"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// probePlatformCapabilities Linux/darwin：探测 /proc/net 可用性、sock_diag 与 eBPF（失败回退轮询）。
func (c *Collector) probePlatformCapabilities(caps Capabilities, kv KernelVersion, kvErr error) (Capabilities, ebpfSource) {
	cfg := c.cfg

	// /proc/net/tcp 可用性。
	if data, err := c.readFile(filepath.Join(cfg.ProcNetDir, "tcp")); err != nil {
		caps.ProcNetAvailable = false
		caps.ProcNetError = err.Error()
	} else if _, err := ParseProcNet(bytes.NewReader(data), "tcp"); err != nil {
		caps.ProcNetAvailable = false
		caps.ProcNetError = err.Error()
	} else {
		caps.ProcNetAvailable = true
	}

	// sock_diag 可用性：执行一次 AF_INET TCP 转储探测。
	if cfg.DisableSockDiag {
		caps.SockDiagAvailable = false
		caps.SockDiagError = "disabled by config"
	} else if _, err := c.diag(afInet, protoTCP); err != nil {
		caps.SockDiagAvailable = false
		caps.SockDiagError = err.Error()
	} else {
		caps.SockDiagAvailable = true
	}
	c.sockDiagEnabled.Store(caps.SockDiagAvailable)

	// eBPF：内核 ≥ 4.18 时尝试加载；任何失败均回退到轮询并记录原因。
	var src ebpfSource
	if cfg.DisableEBPF {
		caps.EBPF.KernelEligible = kvErr == nil && EBPFKernelEligible(kv)
		caps.EBPF.Reason = "disabled by config"
	} else if kvErr != nil {
		caps.EBPF.Reason = fmt.Sprintf("parse kernel release: %v", kvErr)
	} else if !EBPFKernelEligible(kv) {
		caps.EBPF.Reason = fmt.Sprintf("kernel %s < %d.%d", kv.String(), EBPFMinKernelMajor, EBPFMinKernelMinor)
	} else {
		caps.EBPF.KernelEligible = true
		s, err := c.ebpfStart()
		if err != nil {
			caps.EBPF.Active = false
			caps.EBPF.Reason = err.Error()
		} else {
			src = s
			caps.EBPF.Active = true
			caps.EBPF.AttachPoint = EBPFAttachPoint
		}
	}
	if caps.EBPF.Active {
		caps.Mode = ModeEBPFPoll
		caps.Fallback = false
	} else {
		caps.Mode = ModePoll
		caps.Fallback = !cfg.DisableEBPF
		caps.FallbackReason = caps.EBPF.Reason
	}
	return caps, src
}

// pollOncePlatform 执行一次 /proc/net/tcp{,6} + sock_diag(AF_INET/AF_INET6) 采集并合并去重。
// 返回合并后的连接、成功的数据源数量与错误列表。
func (c *Collector) pollOncePlatform() ([]Conn, int, []string) {
	cfg := c.cfg
	var errs []string
	success := 0
	merged := make(map[string]Conn)

	add := func(conns []Conn) {
		for _, cn := range conns {
			if !cn.Trackable() {
				continue
			}
			key := cn.Key()
			if existing, ok := merged[key]; ok {
				mergeConnFields(&existing, cn)
				merged[key] = existing
			} else {
				merged[key] = cn
			}
		}
	}

	for _, f := range []struct{ name, proto string }{{"tcp", "tcp"}, {"tcp6", "tcp6"}} {
		data, err := c.readFile(filepath.Join(cfg.ProcNetDir, f.name))
		if err != nil {
			errs = append(errs, f.name+": "+err.Error())
			continue
		}
		conns, err := ParseProcNet(bytes.NewReader(data), f.proto)
		if err != nil {
			errs = append(errs, f.name+": "+err.Error())
			continue
		}
		success++
		add(conns)
	}

	// UDP 连接（已连接状态，有远端地址）：/proc/net/udp{,6}。
	// 文件缺失（如裁剪系统或测试夹具）静默跳过，不影响 TCP 采集。
	for _, f := range []struct{ name, proto string }{{"udp", "udp"}, {"udp6", "udp6"}} {
		data, err := c.readFile(filepath.Join(cfg.ProcNetDir, f.name))
		if err != nil {
			if errors.Is(err, os.ErrNotExist) {
				continue
			}
			errs = append(errs, f.name+": "+err.Error())
			continue
		}
		conns, err := ParseProcNetUDP(bytes.NewReader(data), f.proto)
		if err != nil {
			errs = append(errs, f.name+": "+err.Error())
			continue
		}
		success++
		add(conns)
	}

	if c.sockDiagEnabled.Load() && !cfg.DisableSockDiag {
		for _, family := range []uint8{afInet, afInet6} {
			conns, err := c.diag(family, protoTCP)
			if err != nil {
				// IPv6 在部分系统被禁用时 AF_INET6 可能失败，不影响 IPv4。
				if family == afInet {
					errs = append(errs, "sock_diag(v4): "+err.Error())
				}
				continue
			}
			success++
			add(conns)
		}
	}

	out := make([]Conn, 0, len(merged))
	for _, cn := range merged {
		out = append(out, cn)
	}
	return out, success, errs
}

type udpAudit struct{}

func (*udpAudit) close() {}
