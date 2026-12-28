//go:build linux || darwin

package agent

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

const testProcHeader = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
const testProcEst = "   0: 0100007F:C351 0100007F:1F90 01 00000000:00000000 00:00000000 00000000  1000        0 777 1\n"
const testProcListen = "   1: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 888 1\n"

func makeProcDir(t *testing.T, tcp, tcp6 string) string {
	t.Helper()
	dir := t.TempDir()
	if tcp != "" {
		writeFile(t, filepath.Join(dir, "tcp"), tcp)
	}
	if tcp6 != "" {
		writeFile(t, filepath.Join(dir, "tcp6"), tcp6)
	}
	return dir
}

func writeFile(t *testing.T, path, content string) {
	t.Helper()
	if err := os.WriteFile(path, []byte(content), 0o644); err != nil {
		t.Fatalf("write %s: %v", path, err)
	}
}

func testConn(port uint16) Conn {
	return Conn{
		Proto: "tcp", Family: 4,
		LocalAddr: "127.0.0.1", LocalPort: port,
		RemoteAddr: "127.0.0.1", RemotePort: 8080,
		State: TCPEstablished, StateName: "ESTABLISHED", UID: 1000, Inode: 777,
	}
}

type fakeEBPFSource struct {
	mu       sync.Mutex
	events   []EBPFConn
	readErr  error
	lost     uint64
	closed   int
	closeErr error
	block    bool
}

func (f *fakeEBPFSource) Read(ctx context.Context, emit func(EBPFConn)) error {
	f.mu.Lock()
	evs := append([]EBPFConn(nil), f.events...)
	err := f.readErr
	block := f.block
	f.mu.Unlock()
	for _, ev := range evs {
		emit(ev)
	}
	if err != nil {
		return err
	}
	if block {
		<-ctx.Done()
	}
	return nil
}

func (f *fakeEBPFSource) LostSamples() uint64 {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.lost
}

func (f *fakeEBPFSource) Close() error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.closed++
	return f.closeErr
}

func waitFor(t *testing.T, timeout time.Duration, cond func() bool, msg string) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timeout waiting for %s", msg)
}

func waitCtxCancel(t *testing.T, cancel context.CancelFunc, done <-chan error) {
	t.Helper()
	cancel()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("Run returned error: %v", err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("Run did not return after cancel")
	}
}

func TestCollectorRunEBPFAndPollMerge(t *testing.T) {
	dir := makeProcDir(t, testProcHeader+testProcEst, testProcHeader)
	procConn := testConn(50001)
	ebpfConn := testConn(50002)
	src := &fakeEBPFSource{
		events: []EBPFConn{{Conn: ebpfConn, OldState: TCPSynSent, Direction: DirectionOutbound}},
		block:  true,
	}
	created := 0
	diagCalls := 0
	var mu sync.Mutex
	prevLimit := debug.SetMemoryLimit(-1)
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "6.10.11-linuxkit"
	c := NewCollector(cfg)
	c.ebpfStart = func() (ebpfSource, error) {
		created++
		return src, nil
	}
	c.diag = func(family, protocol uint8) ([]Conn, error) {
		mu.Lock()
		diagCalls++
		mu.Unlock()
		if family == afInet {
			return []Conn{procConn, {Proto: "tcp", Family: 4, State: TCPListen, StateName: "LISTEN"}}, nil
		}
		return nil, nil
	}
	var events []Event
	var evMu sync.Mutex
	c.SetEventSink(func(ev Event) {
		evMu.Lock()
		events = append(events, ev)
		evMu.Unlock()
	})

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()

	waitFor(t, 3*time.Second, func() bool {
		st := c.Stats()
		return st.NewConnections >= 2 && st.EBPFEvents >= 1 && st.PollCycles >= 1
	}, "poll and ebpf events")

	caps := c.Capabilities()
	if caps.Mode != ModeEBPFPoll || !caps.EBPF.Active || !caps.EBPF.KernelEligible || caps.EBPF.AttachPoint != EBPFAttachPoint ||
		caps.Fallback || !caps.ProcNetAvailable || !caps.SockDiagAvailable || caps.OS == "" || caps.Arch == "" ||
		caps.KernelRelease != "6.10.11-linuxkit" || caps.KernelVersion != "6.10.11" || caps.PollIntervalMS != 10 ||
		caps.MemoryLimitMB != DefaultMemoryLimitMB || !caps.MemoryLimitApplied || caps.GOMemLimitBytes != MemoryLimitBytes(100) {
		t.Fatalf("unexpected capabilities: %+v", caps)
	}
	st := c.Stats()
	if st.NewConnections != 2 || st.EBPFEvents < 1 || st.PollConnections < 1 || st.LastPollAt == "" ||
		st.EffectivePollIntervalMS != 10 || st.RecordsRetained < 2 || st.WindowNew5s < 2 {
		t.Fatalf("unexpected stats: %+v", st)
	}
	if len(c.Records()) < 2 {
		t.Fatalf("records: %+v", c.Records())
	}
	waitCtxCancel(t, cancel, done)
	if created != 1 {
		t.Fatalf("ebpf source created %d times", created)
	}
	src.mu.Lock()
	if src.closed != 1 {
		t.Fatalf("ebpf source closed %d times", src.closed)
	}
	src.mu.Unlock()
	evMu.Lock()
	if len(events) < 2 {
		t.Fatalf("events: %+v", events)
	}
	evMu.Unlock()
	if cur := debug.SetMemoryLimit(-1); cur != prevLimit {
		t.Fatalf("memory limit not restored: %d != %d", cur, prevLimit)
	}
}

func TestCollectorPollCloseDetection(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	conn := testConn(50010)
	var calls atomic.Int64
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.DisableEBPF = true
	cfg.KernelReleaseOverride = "6.10.11-linuxkit"
	c := NewCollector(cfg)
	c.ebpfStart = func() (ebpfSource, error) {
		t.Fatal("ebpf must not be started when disabled")
		return nil, nil
	}
	c.diag = func(family, protocol uint8) ([]Conn, error) {
		if family != afInet {
			return nil, nil
		}
		// 第一次调用是能力探测；随后让连接存在若干周期后消失。
		n := calls.Add(1)
		if n >= 2 && n <= 4 {
			return []Conn{conn}, nil
		}
		return nil, nil
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	waitFor(t, 3*time.Second, func() bool {
		st := c.Stats()
		return st.NewConnections >= 1 && st.ClosedConnections >= 1 && st.ShortConnections >= 1
	}, "connection close detection")
	caps := c.Capabilities()
	if caps.Mode != ModePoll || caps.Fallback || caps.EBPF.Reason != "disabled by config" {
		t.Fatalf("unexpected caps: %+v", caps)
	}
	waitCtxCancel(t, cancel, done)
}

func TestCollectorKernelIneligibleFallback(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "3.10.0-1160.el7.x86_64"
	c := NewCollector(cfg)
	started := 0
	c.ebpfStart = func() (ebpfSource, error) {
		started++
		return nil, nil
	}
	c.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	waitFor(t, 2*time.Second, func() bool { return c.Stats().PollCycles >= 1 }, "poll cycle")
	caps := c.Capabilities()
	if caps.Mode != ModePoll || !caps.Fallback || caps.EBPF.KernelEligible || caps.EBPF.Active ||
		!strings.Contains(caps.EBPF.Reason, "3.10.0") || !strings.Contains(caps.EBPF.Reason, "< 4.18") ||
		!strings.Contains(caps.FallbackReason, "4.18") || caps.KernelVersion != "3.10.0" {
		t.Fatalf("unexpected fallback caps: %+v", caps)
	}
	if started != 0 {
		t.Fatalf("ebpf start called %d times", started)
	}
	waitCtxCancel(t, cancel, done)
}

func TestCollectorEBPFLoadFailureFallback(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "5.15.0-91-generic"
	c := NewCollector(cfg)
	c.ebpfStart = func() (ebpfSource, error) {
		return nil, errors.New("load ebpf collection: no BTF")
	}
	c.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	waitFor(t, 2*time.Second, func() bool { return c.Stats().PollCycles >= 1 }, "poll cycle")
	caps := c.Capabilities()
	if caps.Mode != ModePoll || !caps.Fallback || !caps.EBPF.KernelEligible || caps.EBPF.Active ||
		!strings.Contains(caps.EBPF.Reason, "no BTF") || !strings.Contains(caps.FallbackReason, "no BTF") {
		t.Fatalf("unexpected caps: %+v", caps)
	}
	waitCtxCancel(t, cancel, done)
}

func TestCollectorEBPFRuntimeErrorFallback(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "6.10.11-linuxkit"
	c := NewCollector(cfg)
	src := &fakeEBPFSource{readErr: errors.New("perf ring failure"), block: true}
	c.ebpfStart = func() (ebpfSource, error) { return src, nil }
	c.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	waitFor(t, 2*time.Second, func() bool {
		caps := c.Capabilities()
		return !caps.EBPF.Active && caps.Mode == ModePoll && strings.Contains(c.Stats().EBPFErrorLast, "perf ring failure")
	}, "runtime fallback")
	caps := c.Capabilities()
	if !caps.Fallback || !strings.Contains(caps.FallbackReason, "runtime error") {
		t.Fatalf("unexpected caps: %+v", caps)
	}
	waitCtxCancel(t, cancel, done)
	src.mu.Lock()
	closed := src.closed
	src.mu.Unlock()
	if closed != 1 {
		t.Fatalf("source closed %d times", closed)
	}
}

func TestCollectorInvalidKernelAndSockDiagFallback(t *testing.T) {
	dir := makeProcDir(t, testProcHeader+testProcEst, "")
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "not-a-kernel"
	c := NewCollector(cfg)
	c.ebpfStart = func() (ebpfSource, error) {
		t.Fatal("ebpf must not start when kernel release cannot be parsed")
		return nil, nil
	}
	c.diag = func(family, protocol uint8) ([]Conn, error) {
		return nil, errors.New("operation not permitted")
	}
	caps := c.ProbeCapabilities()
	if caps.Mode != ModePoll || !caps.Fallback || caps.EBPF.KernelEligible ||
		!strings.Contains(caps.EBPF.Reason, "parse kernel release") ||
		caps.SockDiagAvailable || !strings.Contains(caps.SockDiagError, "not permitted") {
		t.Fatalf("unexpected caps: %+v", caps)
	}
	// /proc/net/tcp6 缺失不影响 /proc/net/tcp。
	if !caps.ProcNetAvailable {
		t.Fatalf("proc net should be available: %+v", caps)
	}
	// 禁用 sock_diag。
	cfg.DisableSockDiag = true
	c2 := NewCollector(cfg)
	c2.diag = func(family, protocol uint8) ([]Conn, error) {
		t.Fatal("diag must not be called when disabled")
		return nil, nil
	}
	c2.ebpfStart = func() (ebpfSource, error) { return nil, errors.New("off") }
	caps2 := c2.ProbeCapabilities()
	if caps2.SockDiagAvailable || caps2.SockDiagError != "disabled by config" {
		t.Fatalf("unexpected disabled diag caps: %+v", caps2)
	}
}

func TestCollectorProbeCapabilitiesClosesSource(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	cfg := DefaultConfig()
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "6.10.11-linuxkit"
	c := NewCollector(cfg)
	src := &fakeEBPFSource{block: true}
	c.ebpfStart = func() (ebpfSource, error) { return src, nil }
	c.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	caps := c.ProbeCapabilities()
	if caps.Mode != ModeEBPFPoll || !caps.EBPF.Active || caps.MemoryLimitApplied {
		t.Fatalf("unexpected probe caps: %+v", caps)
	}
	src.mu.Lock()
	closed := src.closed
	src.mu.Unlock()
	if closed != 1 {
		t.Fatalf("probe did not close source: closed=%d", closed)
	}
	// 探测不应修改已运行能力/统计。
	if c.Capabilities().Mode != "" {
		t.Fatalf("ProbeCapabilities mutated collector state: %+v", c.Capabilities())
	}
}

func TestCollectorPollOnceMergeAndErrors(t *testing.T) {
	procTcp := testProcHeader + testProcEst + testProcListen
	procTcp6 := testProcHeader + "   0: 00000000000000000000000001000000:1F90 00000000000000000000000001000000:C351 01 00000000:00000000 00:00000000 00000000 0 0 901 1\n"
	dir := makeProcDir(t, procTcp, procTcp6)
	cfg := DefaultConfig()
	cfg.ProcNetDir = dir
	c := NewCollector(cfg)
	diagConn := testConn(50001) // 与 proc tcp 同一连接，但补充 uid/inode
	diagConn.Inode = 123456
	c.diag = func(family, protocol uint8) ([]Conn, error) {
		if family == afInet {
			return []Conn{diagConn}, nil
		}
		return nil, errors.New("ipv6 disabled")
	}
	c.sockDiagEnabled.Store(true)
	conns, success, errs := c.pollOnce()
	if success != 3 {
		t.Fatalf("success=%d want 3", success)
	}
	if len(errs) != 0 {
		t.Fatalf("ipv6 diag error should not be reported: %v", errs)
	}
	if len(conns) != 2 {
		t.Fatalf("conns=%+v want 2 (v4 merged + v6)", conns)
	}
	var inode uint64
	for _, cn := range conns {
		if cn.Proto == "tcp" {
			if cn.LocalPort != 50001 || cn.RemotePort != 8080 || cn.Trackable() != true {
				t.Fatalf("unexpected v4 conn: %+v", cn)
			}
			inode = cn.Inode
		}
	}
	if inode != 123456 {
		t.Fatalf("diag inode should be merged, got %d", inode)
	}

	// IPv4 diag 错误被记录；proc 仍成功。
	c.diag = func(family, protocol uint8) ([]Conn, error) {
		return nil, errors.New("eperm")
	}
	conns, success, errs = c.pollOnce()
	if success != 2 || len(conns) != 2 || len(errs) != 1 || !strings.Contains(errs[0], "sock_diag(v4)") {
		t.Fatalf("pollOnce errors: conns=%d success=%d errs=%v", len(conns), success, errs)
	}

	// proc 全部缺失且 diag 失败：success=0，doPoll 不更新快照。
	cfg2 := DefaultConfig()
	cfg2.ProcNetDir = t.TempDir()
	c2 := NewCollector(cfg2)
	c2.diag = func(family, protocol uint8) ([]Conn, error) { return nil, errors.New("fail") }
	c2.sockDiagEnabled.Store(true)
	c2.tracker = newTestTracker()
	c2.doPoll()
	st := c2.Stats()
	if st.PollCycles != 1 || st.PollErrors == 0 || st.PollErrorLast == "" || st.PollConnections != 0 {
		t.Fatalf("all-fail poll stats: %+v", st)
	}
	// 首次错误文本保留，后续成功轮询清空 PollErrorLast 后仍可诊断首个周期的瞬时错误。
	if st.PollErrorFirst == "" || st.PollErrorFirst != st.PollErrorLast {
		t.Fatalf("first poll error not retained: %+v", st)
	}

	// /proc 解析错误在能力探测中体现。
	dirBad := makeProcDir(t, "bad header\n", testProcHeader)
	c3 := NewCollector(Config{ProcNetDir: dirBad, KernelReleaseOverride: "6.10.11-linuxkit"})
	c3.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	c3.ebpfStart = func() (ebpfSource, error) { return nil, errors.New("ebpf fail") }
	caps := c3.ProbeCapabilities()
	if caps.ProcNetAvailable || caps.ProcNetError == "" {
		t.Fatalf("expected proc net parse error: %+v", caps)
	}

	// /proc/net/tcp 缺失。
	emptyDir := t.TempDir()
	c4 := NewCollector(Config{ProcNetDir: emptyDir, KernelReleaseOverride: "6.10.11-linuxkit"})
	c4.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	c4.ebpfStart = func() (ebpfSource, error) { return nil, errors.New("ebpf fail") }
	caps = c4.ProbeCapabilities()
	if caps.ProcNetAvailable || caps.ProcNetError == "" {
		t.Fatalf("expected proc net missing error: %+v", caps)
	}
}

func TestCollectorBeforeRunAndValidation(t *testing.T) {
	c := NewCollector(Config{PollInterval: -1, MemoryLimitMB: 0})
	if c.Config().PollInterval != DefaultPollInterval || c.Config().MemoryLimitMB != DefaultMemoryLimitMB {
		t.Fatalf("config not normalized: %+v", c.Config())
	}
	if c.Records() != nil {
		t.Fatal("records before run should be nil")
	}
	caps := c.Capabilities()
	if caps.Mode != "" {
		t.Fatalf("caps before run: %+v", caps)
	}
	st := c.Stats()
	if st.EffectivePollIntervalMS != float64(DefaultPollInterval/time.Millisecond) || st.PollCycles != 0 {
		t.Fatalf("stats before run: %+v", st)
	}
	// 无效配置直接通过 Run 返回错误（绕过 Normalize）。
	bad := NewCollector(DefaultConfig())
	bad.cfg.CPULimitPercent = -1
	if err := bad.Run(context.Background()); err == nil {
		t.Fatal("expected validation error")
	}
	// 无 tracker 的 doPoll 与 nil 事件 sink 不 panic。
	dir := makeProcDir(t, testProcHeader+testProcEst, testProcHeader)
	c2 := NewCollector(Config{ProcNetDir: dir, KernelReleaseOverride: "6.10.11-linuxkit"})
	c2.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	c2.doPoll()
	if c2.Stats().PollCycles != 1 {
		t.Fatal("poll cycle not counted")
	}
}

func TestCollectorLostSamplesStats(t *testing.T) {
	dir := makeProcDir(t, testProcHeader, testProcHeader)
	cfg := DefaultConfig()
	cfg.PollInterval = 10 * time.Millisecond
	cfg.ProcNetDir = dir
	cfg.KernelReleaseOverride = "6.10.11-linuxkit"
	c := NewCollector(cfg)
	src := &fakeEBPFSource{lost: 7, block: true}
	c.ebpfStart = func() (ebpfSource, error) { return src, nil }
	c.diag = func(family, protocol uint8) ([]Conn, error) { return nil, nil }
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	waitFor(t, 2*time.Second, func() bool { return c.Stats().PollCycles >= 1 }, "poll")
	if lost := c.Stats().EBPFLostSamples; lost != 7 {
		t.Fatalf("lost samples=%d want 7", lost)
	}
	waitCtxCancel(t, cancel, done)
}
