package agent

import "time"

// winCPUTimes 是 GetSystemTimes 返回的累计 CPU 时间（100 纳秒为单位；Kernel 包含 Idle）。
type winCPUTimes struct {
	Idle   uint64
	Kernel uint64
	User   uint64
}

// winDiskCounters 是物理磁盘累计读写次数与字节数（IOCTL_DISK_PERFORMANCE 汇总）。
type winDiskCounters struct {
	Reads        uint64
	Writes       uint64
	BytesRead    uint64
	BytesWritten uint64
}

// winNetCounters 是各非回环网卡累计收发字节（GetIfTable2 汇总）。
type winNetCounters struct {
	RXBytes uint64
	TXBytes uint64
}

// winSampleInput 是一轮 Windows 采样的原始结果；各来源可独立缺失（OK=false 或 DiskUsedPct<0）。
type winSampleInput struct {
	CPUOK       bool
	CPU         winCPUTimes
	MemOK       bool
	MemUsedPct  float64
	DiskUsedPct float64
	Disks       map[string]winDiskCounters
	Adapters    map[uint64]winNetCounters
}

// winMetricSampler 维护上一轮基线，按与 Linux MetricSampler 相同的口径计算 Windows 指标差分。
type winMetricSampler struct {
	hasPrev      bool
	prevTime     time.Time
	prevCPU      winCPUTimes
	prevDisks    map[string]winDiskCounters
	prevAdapters map[uint64]winNetCounters
	prevCPUOK    bool
}

func clampPercent(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 100 {
		return 100
	}
	return v
}

// sample 计算本轮指标：mem 与 disk_used 每轮可取；cpu 与磁盘/网络速率自第二轮起在计数器未回退时输出。
// 任一计数器回退（如设备重置）时跳过对应差分指标并重建基线，不产生负值或尖峰。
func (s *winMetricSampler) sample(now time.Time, in winSampleInput) []MetricSample {
	ts := now.Unix()
	samples := make([]MetricSample, 0, 9)
	if in.MemOK {
		samples = append(samples, MetricSample{Metric: MetricMem, TS: ts, Value: clampPercent(in.MemUsedPct)})
	}
	if in.DiskUsedPct >= 0 {
		samples = append(samples, MetricSample{Metric: MetricDiskUsed, TS: ts, Value: clampPercent(in.DiskUsedPct)})
	}
	if s.hasPrev {
		if elapsed := now.Sub(s.prevTime).Seconds(); elapsed > 0 {
			if in.CPUOK && s.prevCPUOK &&
				in.CPU.Kernel >= s.prevCPU.Kernel && in.CPU.User >= s.prevCPU.User && in.CPU.Idle >= s.prevCPU.Idle {
				// Kernel 已包含 Idle：总时间 = Kernel + User，空闲 = Idle。
				total := (in.CPU.Kernel - s.prevCPU.Kernel) + (in.CPU.User - s.prevCPU.User)
				idle := in.CPU.Idle - s.prevCPU.Idle
				if total > 0 {
					if idle > total {
						idle = total
					}
					samples = append(samples, MetricSample{Metric: MetricCPU, TS: ts, Value: float64(total-idle) * 100.0 / float64(total)})
				}
			}
			if d, ok := diskDelta(s.prevDisks, in.Disks); ok {
				dr, dw := float64(d.Reads)/elapsed, float64(d.Writes)/elapsed
				br, bw := float64(d.BytesRead)/elapsed, float64(d.BytesWritten)/elapsed
				samples = append(samples,
					MetricSample{Metric: MetricDiskIOPSR, TS: ts, Value: dr},
					MetricSample{Metric: MetricDiskIOPSW, TS: ts, Value: dw},
					MetricSample{Metric: MetricDiskBPSR, TS: ts, Value: br},
					MetricSample{Metric: MetricDiskBPSW, TS: ts, Value: bw},
				)
			}
			if d, ok := netDelta(s.prevAdapters, in.Adapters); ok {
				rx, tx := float64(d.RXBytes)/elapsed, float64(d.TXBytes)/elapsed
				samples = append(samples,
					MetricSample{Metric: MetricNetRX, TS: ts, Value: rx},
					MetricSample{Metric: MetricNetTX, TS: ts, Value: tx},
				)
			}
		}
	}
	s.hasPrev = true
	s.prevTime = now
	s.prevCPU, s.prevCPUOK = in.CPU, in.CPUOK
	s.prevDisks, s.prevAdapters = in.Disks, in.Adapters
	return samples
}

// 设备集合变化、暂时漏读或任一设备计数回退时，整组速率缺测一轮，避免把部分总量当作主机总量。
func diskDelta(prev, now map[string]winDiskCounters) (winDiskCounters, bool) {
	var d winDiskCounters
	if len(now) == 0 || len(prev) != len(now) {
		return d, false
	}
	for id, v := range now {
		old, ok := prev[id]
		if !ok || v.Reads < old.Reads || v.Writes < old.Writes || v.BytesRead < old.BytesRead || v.BytesWritten < old.BytesWritten {
			return winDiskCounters{}, false
		}
		d.Reads += v.Reads - old.Reads
		d.Writes += v.Writes - old.Writes
		d.BytesRead += v.BytesRead - old.BytesRead
		d.BytesWritten += v.BytesWritten - old.BytesWritten
	}
	return d, true
}

func netDelta(prev, now map[uint64]winNetCounters) (winNetCounters, bool) {
	var d winNetCounters
	if len(now) == 0 || len(prev) != len(now) {
		return d, false
	}
	for id, v := range now {
		old, ok := prev[id]
		if !ok || v.RXBytes < old.RXBytes || v.TXBytes < old.TXBytes {
			return winNetCounters{}, false
		}
		d.RXBytes += v.RXBytes - old.RXBytes
		d.TXBytes += v.TXBytes - old.TXBytes
	}
	return d, true
}
