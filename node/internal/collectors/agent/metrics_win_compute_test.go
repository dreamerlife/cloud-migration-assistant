package agent

import (
	"math"
	"testing"
	"time"
)

func winSampleMap(samples []MetricSample) map[string]float64 {
	out := make(map[string]float64, len(samples))
	for _, s := range samples {
		out[s.Metric] = s.Value
	}
	return out
}

func winSampleInputBase() winSampleInput {
	return winSampleInput{
		CPUOK:       true,
		CPU:         winCPUTimes{Idle: 100, Kernel: 200, User: 100},
		MemOK:       true,
		MemUsedPct:  42.5,
		DiskUsedPct: 55.0,
		Disks:       map[string]winDiskCounters{"A": {Reads: 100, Writes: 50, BytesRead: 1000, BytesWritten: 500}},
		Adapters:    map[uint64]winNetCounters{1: {RXBytes: 1000, TXBytes: 2000}},
	}
}

func TestWinMetricSamplerFirstSampleReturnsOnlyInstantMetrics(t *testing.T) {
	var s winMetricSampler
	got := s.sample(time.Unix(1700000000, 0), winSampleInputBase())
	if len(got) != 2 {
		t.Fatalf("first sample = %d metrics, want 2 (mem, disk_used)", len(got))
	}
	m := winSampleMap(got)
	if m[MetricMem] != 42.5 || m[MetricDiskUsed] != 55.0 {
		t.Fatalf("first sample values = %v, want mem=42.5 disk_used=55", m)
	}
}

func TestWinMetricSamplerSecondSampleComputesNineMetrics(t *testing.T) {
	var s winMetricSampler
	t0 := time.Unix(1700000000, 0)
	s.sample(t0, winSampleInputBase())

	in := winSampleInputBase()
	in.CPU = winCPUTimes{Idle: 150, Kernel: 300, User: 160} // 空闲 +50，总时间 +160 → 68.75%
	in.Disks["A"] = winDiskCounters{Reads: 160, Writes: 70, BytesRead: 11000, BytesWritten: 1500}
	in.Adapters[1] = winNetCounters{RXBytes: 11000, TXBytes: 2500}
	got := s.sample(t0.Add(10*time.Second), in)
	if len(got) != 9 {
		t.Fatalf("second sample = %d metrics, want 9", len(got))
	}
	m := winSampleMap(got)
	want := map[string]float64{
		MetricCPU:       68.75,
		MetricMem:       42.5,
		MetricDiskUsed:  55.0,
		MetricDiskIOPSR: 6.0,
		MetricDiskIOPSW: 2.0,
		MetricDiskBPSR:  1000.0,
		MetricDiskBPSW:  100.0,
		MetricNetRX:     1000.0,
		MetricNetTX:     50.0,
	}
	for k, w := range want {
		gotV, ok := m[k]
		if !ok {
			t.Fatalf("missing metric %s in %v", k, m)
		}
		if math.Abs(gotV-w) > 1e-9 {
			t.Fatalf("metric %s = %v, want %v", k, gotV, w)
		}
	}
}

func TestWinMetricSamplerCounterRegressionSkipsDeltaAndRebuildsBaseline(t *testing.T) {
	var s winMetricSampler
	t0 := time.Unix(1700000000, 0)
	s.sample(t0, winSampleInputBase())

	// CPU 空闲计数、磁盘与网络计数回退：本轮只返回瞬时值。
	regressed := winSampleInputBase()
	regressed.CPU = winCPUTimes{Idle: 50, Kernel: 210, User: 110}
	regressed.Disks["A"] = winDiskCounters{Reads: 10, Writes: 60, BytesRead: 100, BytesWritten: 600}
	regressed.Adapters[1] = winNetCounters{RXBytes: 500, TXBytes: 100}
	got := s.sample(t0.Add(10*time.Second), regressed)
	if len(got) != 2 {
		t.Fatalf("regressed sample = %d metrics, want 2: %v", len(got), got)
	}

	// 基线已重建：下一次正常差分应从回退值起算。
	next := winSampleInputBase()
	next.CPU = winCPUTimes{Idle: 60, Kernel: 220, User: 120} // 空闲 +10，总时间 +20 → 50%
	next.Disks["A"] = winDiskCounters{Reads: 20, Writes: 80, BytesRead: 2100, BytesWritten: 1600}
	next.Adapters[1] = winNetCounters{RXBytes: 2500, TXBytes: 300}
	got = s.sample(t0.Add(20*time.Second), next)
	if len(got) != 9 {
		t.Fatalf("sample after rebuild = %d metrics, want 9", len(got))
	}
	m := winSampleMap(got)
	if math.Abs(m[MetricCPU]-50.0) > 1e-9 {
		t.Fatalf("cpu after rebuild = %v, want 50", m[MetricCPU])
	}
	if math.Abs(m[MetricDiskIOPSR]-1.0) > 1e-9 || math.Abs(m[MetricDiskBPSR]-200.0) > 1e-9 {
		t.Fatalf("disk after rebuild = %v, want iops_r=1 bps_r=200", m)
	}
	if math.Abs(m[MetricNetRX]-200.0) > 1e-9 {
		t.Fatalf("net_rx after rebuild = %v, want 200", m[MetricNetRX])
	}
}

func TestWinMetricSamplerMissingSourcesAndClamping(t *testing.T) {
	var s winMetricSampler
	t0 := time.Unix(1700000000, 0)
	// 首次：仅内存（超上限）与 CPU 基线，disk_used 不可用（-1）。
	got := s.sample(t0, winSampleInput{
		CPUOK: true, CPU: winCPUTimes{Idle: 100, Kernel: 200, User: 100},
		MemOK: true, MemUsedPct: 120, DiskUsedPct: -1,
	})
	if len(got) != 1 || winSampleMap(got)[MetricMem] != 100 {
		t.Fatalf("clamped first sample = %v, want only mem=100", got)
	}
	// 第二轮：只有 CPU，空闲增量大于总时间增量时钳制为 0%。
	got = s.sample(t0.Add(10*time.Second), winSampleInput{
		CPUOK: true, CPU: winCPUTimes{Idle: 400, Kernel: 250, User: 150}, DiskUsedPct: -1,
	})
	if len(got) != 1 || winSampleMap(got)[MetricCPU] != 0 {
		t.Fatalf("clamped cpu sample = %v, want only cpu=0", got)
	}
	// 第三轮：CPU 数据缺失，不再输出 cpu，且不输出其他差分。
	got = s.sample(t0.Add(20*time.Second), winSampleInput{DiskUsedPct: 30})
	if len(got) != 1 || winSampleMap(got)[MetricDiskUsed] != 30 {
		t.Fatalf("sample with missing cpu = %v, want only disk_used=30", got)
	}
}

func TestWinMetricsDeviceChangeRewarmsWithoutSpike(t *testing.T) {
	var s winMetricSampler
	for i, n := range []uint64{100, 110, 120, 130, 140} {
		in := winSampleInputBase()
		in.Disks["A"] = winDiskCounters{Reads: n}
		in.Adapters[1] = winNetCounters{RXBytes: n}
		if i != 1 {
			key, id := "B", uint64(2)
			if i == 4 {
				key, id = "C", 3
			}
			in.Disks[key] = winDiskCounters{Reads: 1000 + uint64(i*5)}
			in.Adapters[id] = winNetCounters{RXBytes: 50000 + uint64(i*10)}
		}
		got := winSampleMap(s.sample(time.Unix(int64(10*i), 0), in))
		if i == 3 {
			if got[MetricDiskIOPSR] != 1.5 || got[MetricNetRX] != 2 {
				t.Fatalf("wrong stable delta: %v", got)
			}
		} else if _, ok := got[MetricDiskIOPSR]; ok {
			t.Fatalf("incomplete disk set: %v", got)
		} else if _, ok := got[MetricNetRX]; ok {
			t.Fatalf("incomplete adapter set: %v", got)
		}
	}
}
