package agent

import (
	"runtime/debug"
	"strings"
	"testing"
	"time"
)

func TestParseKernelRelease(t *testing.T) {
	cases := []struct {
		in         string
		major, mid int
		patch      int
		ok         bool
	}{
		{"6.10.11-linuxkit", 6, 10, 11, true},
		{"4.18.0-513.5.1.el8_9.x86_64", 4, 18, 0, true},
		{"3.10.0-1160.el7.x86_64", 3, 10, 0, true},
		{"5.4", 5, 4, 0, true},
		{"4.19.90-24.4.v2207.ky10.x86_64+", 4, 19, 90, true},
		{"", 0, 0, 0, false},
		{"1", 0, 0, 0, false},
		{"abc.def", 0, 0, 0, false},
		{"1.x.3", 0, 0, 0, false},
		{"1.2.x", 0, 0, 0, false},
		{"5.15.0.1-generic", 5, 15, 0, true},
	}
	for _, tc := range cases {
		kv, err := ParseKernelRelease(tc.in)
		if (err == nil) != tc.ok {
			t.Fatalf("ParseKernelRelease(%q) err=%v ok=%v", tc.in, err, tc.ok)
		}
		if !tc.ok {
			if !strings.Contains(kv.Raw, tc.in) && tc.in != "" {
				t.Fatalf("Raw not preserved for %q", tc.in)
			}
			continue
		}
		if kv.Major != tc.major || kv.Minor != tc.mid || kv.Patch != tc.patch {
			t.Fatalf("ParseKernelRelease(%q) = %+v", tc.in, kv)
		}
		if got := kv.String(); got != tc.in && !strings.HasPrefix(tc.in, got) && !strings.HasPrefix(got, tc.in) {
			t.Fatalf("String(%q) = %q", tc.in, got)
		}
	}
	if (KernelVersion{}).String() == "" {
		t.Fatal("empty version string")
	}
}

func TestEBPFKernelEligible(t *testing.T) {
	cases := []struct {
		release string
		want    bool
	}{
		{"4.17.19-200.el7.x86_64", false},
		{"4.18.0-513.el8.x86_64", true},
		{"4.19.90-24.4.v2207.ky10.x86_64", true},
		{"5.4.0-150-generic", true},
		{"6.10.11-linuxkit", true},
		{"3.10.0-1160.el7.x86_64", false},
		{"4.18", true},
		{"4.17", false},
		{"5.0", true},
	}
	for _, tc := range cases {
		kv, err := ParseKernelRelease(tc.release)
		if err != nil {
			t.Fatalf("parse %q: %v", tc.release, err)
		}
		if got := EBPFKernelEligible(kv); got != tc.want {
			t.Fatalf("EBPFKernelEligible(%q)=%v want %v", tc.release, got, tc.want)
		}
	}
	if ArchName() == "" {
		t.Fatal("empty arch")
	}
}

func TestConfigNormalizeValidate(t *testing.T) {
	c := Config{}.Normalize()
	if c.PollInterval != DefaultPollInterval || c.SampleInterval != DefaultSampleInterval ||
		c.ShortConnThreshold != DefaultShortConnThreshold || c.DedupeWindow != DefaultDedupeWindow ||
		c.Retention != DefaultRetention || c.ProcNetDir != "/proc/net" || c.DisableEBPF ||
		c.CPULimitPercent != DefaultCPULimitPercent || c.MemoryLimitMB != DefaultMemoryLimitMB {
		t.Fatalf("unexpected normalized defaults: %+v", c)
	}
	if err := c.Validate(); err != nil {
		t.Fatalf("validate defaults: %v", err)
	}
	bad := DefaultConfig()
	bad.PollInterval = -1
	if err := bad.Validate(); err == nil {
		t.Fatal("expected negative interval error")
	}
	bad = DefaultConfig()
	bad.CPULimitPercent = -1
	if err := bad.Validate(); err == nil {
		t.Fatal("expected negative cpu limit error")
	}
	bad = DefaultConfig()
	bad.MemoryLimitMB = -1
	if err := bad.Validate(); err == nil {
		t.Fatal("expected negative memory limit error")
	}
}

func TestMemoryLimit(t *testing.T) {
	if MemoryLimitBytes(0) != 0 || MemoryLimitBytes(-1) != 0 {
		t.Fatal("non-positive limit should map to 0")
	}
	if got, want := MemoryLimitBytes(100), int64(85*1024*1024); got != want {
		t.Fatalf("MemoryLimitBytes(100)=%d want %d", got, want)
	}
	// Windows 上 Agent 与 PowerShell 子进程共享 100 MiB 预算，Agent 自身 Go 堆软限取 42%。
	if got, want := WindowsAgentMemoryLimitBytes(100), int64(42*1024*1024); got != want {
		t.Fatalf("WindowsAgentMemoryLimitBytes(100)=%d want %d", got, want)
	}
	if WindowsAgentMemoryLimitBytes(0) != 0 || WindowsAgentMemoryLimitBytes(-1) != 0 {
		t.Fatal("non-positive windows memory limit must be 0")
	}
	prev := debug.SetMemoryLimit(-1)
	applied, previous := ApplyMemoryLimit(100)
	if applied != int64(85*1024*1024) || previous != prev {
		t.Fatalf("ApplyMemoryLimit applied=%d prev=%d cur=%d", applied, previous, prev)
	}
	if cur := debug.SetMemoryLimit(-1); cur != applied {
		t.Fatalf("memory limit not applied: %d", cur)
	}
	debug.SetMemoryLimit(previous)
	applied0, _ := ApplyMemoryLimit(0)
	if applied0 != 0 {
		t.Fatalf("zero limit applied=%d", applied0)
	}
	debug.SetMemoryLimit(prev)
}

func TestCPULimiterThrottleAndRecover(t *testing.T) {
	l := NewCPULimiter(2.0, time.Second, 4*time.Second)
	t0 := time.Unix(0, 0)
	next, pct, throttled := l.Observe(t0, 0)
	if next != time.Second || pct != 0 || throttled {
		t.Fatalf("initial observe: next=%s pct=%f throttled=%v", next, pct, throttled)
	}
	// 1 秒窗口消耗 100ms CPU = 10% > 2% → 放大到 1.5s。
	next, pct, throttled = l.Observe(t0.Add(time.Second), 100*time.Millisecond)
	if !throttled || next != 1500*time.Millisecond || pct != 10 {
		t.Fatalf("over budget: next=%s pct=%f throttled=%v", next, pct, throttled)
	}
	// 持续超限逐步放大并封顶 max。
	cpu := 100 * time.Millisecond
	wall := t0.Add(time.Second)
	for i := 0; i < 10; i++ {
		wall = wall.Add(2 * time.Second)
		cpu += 200 * time.Millisecond
		next, _, throttled = l.Observe(wall, cpu)
		if !throttled {
			t.Fatal("expected throttled")
		}
	}
	if next != 4*time.Second {
		t.Fatalf("max interval = %s want 4s", next)
	}
	// 低 CPU 时逐步恢复到基础间隔并解除限流。
	for i := 0; i < 20; i++ {
		wall = wall.Add(5 * time.Second)
		next, _, throttled = l.Observe(wall, cpu) // cpu 不再增长
		if !throttled && next == time.Second {
			break
		}
	}
	if next != time.Second || throttled {
		t.Fatalf("did not recover: next=%s throttled=%v", next, throttled)
	}
	if l.EffectiveInterval() != time.Second {
		t.Fatalf("EffectiveInterval=%s", l.EffectiveInterval())
	}
	// wallDelta <= 0 与 cpuDelta < 0 的防御分支。
	l2 := NewCPULimiter(2.0, 0, 0)
	_ = l2
	l2 = NewCPULimiter(2.0, time.Second, 0)
	l2.Observe(t0, time.Second)
	next, _, _ = l2.Observe(t0, time.Second)
	if next != time.Second {
		t.Fatalf("zero wall delta next=%s", next)
	}
	next, _, _ = l2.Observe(t0.Add(time.Second), 0)
	if next != time.Second {
		t.Fatalf("negative cpu delta next=%s", next)
	}
	if (&CPULimiter{BaseInterval: time.Second}).EffectiveInterval() != time.Second {
		t.Fatal("uninitialized EffectiveInterval")
	}
	if NewCPULimiter(2, time.Second, 500*time.Millisecond).MaxInterval != time.Second {
		t.Fatal("max < base should clamp to base")
	}
}
