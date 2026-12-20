package agent

import (
	"strings"
	"testing"
	"time"
)

func TestParseProcStatAndCPUPercent(t *testing.T) {
	s1 := "cpu  100 0 50 800 50 0 0 0 0 0\ncpu0 50 0 25 400 25 0 0 0 0 0\n"
	s2 := "cpu  150 0 70 830 50 0 0 0 0 0\n"
	p1, err := ParseProcStat(strings.NewReader(s1))
	if err != nil {
		t.Fatalf("ParseProcStat s1: %v", err)
	}
	p2, err := ParseProcStat(strings.NewReader(s2))
	if err != nil {
		t.Fatalf("ParseProcStat s2: %v", err)
	}
	// total delta = 100, idle delta = 30 => busy 70%
	got := CPUPercent(p1, p2)
	if got < 69.9 || got > 70.1 {
		t.Fatalf("CPUPercent = %v, want ~70", got)
	}
}

func TestParseProcMeminfo(t *testing.T) {
	raw := "MemTotal:       10000 kB\nMemFree:         2000 kB\nMemAvailable:    2500 kB\n"
	pct, total, avail, err := ParseProcMeminfo(strings.NewReader(raw))
	if err != nil {
		t.Fatalf("ParseProcMeminfo: %v", err)
	}
	if total != 10000 || avail != 2500 || pct != 75.0 {
		t.Fatalf("got pct=%v total=%d avail=%d, want 75, 10000, 2500", pct, total, avail)
	}
}

func TestMetricSamplerFromProcData(t *testing.T) {
	var sampler MetricSampler
	t0 := time.Unix(1000, 0)
	t1 := time.Unix(1010, 0)

	stat1 := []byte("cpu  100 0 0 900 0 0 0 0\n")
	stat2 := []byte("cpu  200 0 0 1800 0 0 0 0\n")
	mem := []byte("MemTotal: 1000 kB\nMemAvailable: 500 kB\n")
	disk1 := []byte("   8       0 sda 100 0 2000 0 50 0 1000 0 0 0 0\n   7       0 loop0 999 0 999 0 999 0 999 0 0 0 0\n")
	disk2 := []byte("   8       0 sda 120 0 2020 0 60 0 1040 0 0 0 0\n   7       0 loop0 999 0 999 0 999 0 999 0 0 0 0\n")
	net1 := []byte("Inter-| Receive\n face |bytes\n  lo: 1000 0 0 0 0 0 0 0 1000\n eth0: 100 0 0 0 0 0 0 0 200\n")
	net2 := []byte("Inter-| Receive\n face |bytes\n  lo: 9999 0 0 0 0 0 0 0 9999\n eth0: 1100 0 0 0 0 0 0 0 700\n")

	first, err := sampler.SampleFromProcData(t0, stat1, mem, disk1, net1, 42.5)
	if err != nil {
		t.Fatalf("first sample: %v", err)
	}
	if len(first) != 2 {
		t.Fatalf("first sample len = %d, want 2 (mem + disk_used)", len(first))
	}
	second, err := sampler.SampleFromProcData(t1, stat2, mem, disk2, net2, 43.0)
	if err != nil {
		t.Fatalf("second sample: %v", err)
	}
	got := make(map[string]float64, len(second))
	for _, s := range second {
		got[s.Metric] = s.Value
	}
	if got[MetricCPU] != 10.0 || got[MetricMem] != 50.0 || got[MetricDiskUsed] != 43.0 {
		t.Fatalf("unexpected cpu/mem/disk_used: %+v", got)
	}
	if got[MetricDiskIOPSR] != 2.0 || got[MetricDiskIOPSW] != 1.0 {
		t.Fatalf("unexpected disk iops: %+v", got)
	}
	if got[MetricNetRX] != 100.0 || got[MetricNetTX] != 50.0 {
		t.Fatalf("unexpected net rate: %+v", got)
	}
}

func TestDiskUsagePercent(t *testing.T) {
	pct := DiskUsagePercent("/")
	if pct < 0 || pct > 100 {
		t.Fatalf("DiskUsagePercent(/) = %v, want 0..100", pct)
	}
	if got := DiskUsagePercent(""); got < 0 || got > 100 {
		t.Fatalf("DiskUsagePercent(empty) = %v, want 0..100", got)
	}
}
