package agent

import (
	"context"
	"fmt"
	"os"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Collector Agent 短连接采集器：1 秒 /proc/net + sock_diag 轮询，内核 ≥ 4.18 启用 eBPF 补充。
type Collector struct {
	cfg         Config
	udp         udpAudit
	udpObserved atomic.Bool

	// 可注入依赖（测试使用；默认使用平台实现）。
	now           func() time.Time
	readFile      func(string) ([]byte, error)
	kernelRelease func() string
	diag          func(family, protocol uint8) ([]Conn, error)
	ebpfStart     func() (ebpfSource, error)
	cpuTime       func() (time.Duration, error)

	// 事件回调（T3-01 上报 / 验证工具写事件）。
	eventMu sync.Mutex
	onEvent func(Event)

	// 运行状态。
	stateMu         sync.RWMutex
	caps            Capabilities
	ebpfSource      ebpfSource
	pollErrorLast   string
	pollErrorFirst  string
	ebpfErrorLast   string
	lastPollAt      time.Time
	effectiveInt    time.Duration
	tracker         *tracker
	sockDiagEnabled atomic.Bool

	// 计数器。
	pollCycles       atomic.Uint64
	pollErrors       atomic.Uint64
	pollConnections  atomic.Uint64
	throttledCycles  atomic.Uint64
	ebpfEvents       atomic.Uint64
	lastPollDuration atomic.Int64 // 纳秒
}

// NewCollector 创建采集器。config 零值项会填充默认值。
func NewCollector(cfg Config) *Collector {
	c := &Collector{
		cfg:           cfg.Normalize(),
		now:           time.Now,
		readFile:      os.ReadFile,
		kernelRelease: kernelReleasePlatform,
		diag:          sockDiagCollect,
		ebpfStart:     startEBPFSource,
		cpuTime:       processCPUTime,
	}
	if c.ebpfStart == nil {
		c.ebpfStart = startEBPFSource
	}
	return c
}

// Config 返回规范化后的配置。
func (c *Collector) Config() Config { return c.cfg }

// SetEventSink 设置采集事件回调（在轮询循环与 eBPF 读取协程中被串行调用）。
func (c *Collector) SetEventSink(fn func(Event)) {
	c.eventMu.Lock()
	c.onEvent = fn
	c.eventMu.Unlock()
}

func (c *Collector) dispatch(events []Event) {
	if len(events) == 0 {
		return
	}
	c.eventMu.Lock()
	sink := c.onEvent
	if sink != nil {
		for _, ev := range events {
			sink(ev)
		}
	}
	c.eventMu.Unlock()
}

// Capabilities 返回能力上报快照。
func (c *Collector) Capabilities() Capabilities {
	c.stateMu.RLock()
	defer c.stateMu.RUnlock()
	return c.caps
}

// Records 返回当前保留的连接记录副本。
func (c *Collector) Records() []Record {
	c.stateMu.RLock()
	tr := c.tracker
	c.stateMu.RUnlock()
	if tr == nil {
		return nil
	}
	return tr.Snapshot()
}

// Stats 返回运行统计快照。
func (c *Collector) Stats() Stats {
	c.stateMu.RLock()
	tr := c.tracker
	pollErr := c.pollErrorLast
	pollErrFirst := c.pollErrorFirst
	ebpfErr := c.ebpfErrorLast
	lastPoll := c.lastPollAt
	eff := c.effectiveInt
	src := c.ebpfSource
	c.stateMu.RUnlock()

	if eff <= 0 {
		eff = c.cfg.PollInterval
	}
	st := Stats{
		PollCycles:              c.pollCycles.Load(),
		PollErrors:              c.pollErrors.Load(),
		PollConnections:         c.pollConnections.Load(),
		LastPollDurationMS:      float64(c.lastPollDuration.Load()) / float64(time.Millisecond),
		PollErrorLast:           pollErr,
		PollErrorFirst:          pollErrFirst,
		EffectivePollIntervalMS: float64(eff) / float64(time.Millisecond),
		ThrottledCycles:         c.throttledCycles.Load(),
		EBPFEvents:              c.ebpfEvents.Load(),
		EBPFErrorLast:           ebpfErr,
	}
	if !lastPoll.IsZero() {
		st.LastPollAt = lastPoll.UTC().Format(time.RFC3339Nano)
	}
	if src != nil {
		st.EBPFLostSamples = src.LostSamples()
	}
	if tr != nil {
		ts, windowNew, retained := tr.Stats(c.now(), 5*time.Second)
		st.NewConnections = ts.NewConnections
		st.MergedEvents = ts.MergedEvents
		st.DuplicateEvents = ts.DuplicateEvents
		st.ClosedConnections = ts.ClosedConnections
		st.ShortConnections = ts.ShortConnections
		st.WindowNew5s = windowNew
		st.RecordsRetained = retained
	}
	return st
}

// ProbeCapabilities 探测并返回能力上报结构（不启动采集循环；若成功挂载 eBPF 会立即释放）。
func (c *Collector) ProbeCapabilities() Capabilities {
	caps, src := c.resolveCapabilities()
	if src != nil {
		_ = src.Close()
	}
	return caps
}

// resolveCapabilities 探测运行环境并交由平台实现补充能力（eBPF 等）。
func (c *Collector) resolveCapabilities() (Capabilities, ebpfSource) {
	cfg := c.cfg
	caps := Capabilities{
		OS:                  runtime.GOOS,
		Arch:                ArchName(),
		KernelMinForEBPF:    fmt.Sprintf("%d.%d", EBPFMinKernelMajor, EBPFMinKernelMinor),
		PollIntervalMS:      cfg.PollInterval.Milliseconds(),
		ShortConnThresholdS: cfg.ShortConnThreshold.Seconds(),
		CPULimitPercent:     cfg.CPULimitPercent,
		MemoryLimitMB:       cfg.MemoryLimitMB,
	}

	release := cfg.KernelReleaseOverride
	if release == "" {
		release = c.kernelRelease()
	}
	caps.KernelRelease = release
	kv, kvErr := ParseKernelRelease(release)
	if kvErr == nil {
		caps.KernelVersion = kv.String()
	} else {
		caps.KernelVersion = release
	}
	caps, src := c.probePlatformCapabilities(caps, kv, kvErr)
	c.sockDiagEnabled.Store(caps.SockDiagAvailable)
	return caps, src
}

// pollOnce 执行一次当前平台的连接采集（Linux/darwin: /proc/net + sock_diag；Windows: GetExtendedTcpTable/UdpTable）。
// 返回合并后的连接、成功的数据源数量与错误列表。
func (c *Collector) pollOnce() ([]Conn, int, []string) {
	return c.pollOncePlatform()
}

func (c *Collector) doPoll() {
	start := c.now()
	conns, success, errs := c.pollOnce()
	dur := c.now().Sub(start)
	c.pollCycles.Add(1)
	c.lastPollDuration.Store(int64(dur))

	c.stateMu.Lock()
	c.lastPollAt = c.now()
	if len(errs) > 0 {
		joined := strings.Join(errs, "; ")
		if c.pollErrorFirst == "" {
			// 保留首次轮询错误文本：定位只在启动首个周期出现的瞬时错误时不被后续成功轮询清空。
			c.pollErrorFirst = joined
		}
		c.pollErrorLast = joined
	} else {
		c.pollErrorLast = ""
	}
	tr := c.tracker
	c.stateMu.Unlock()
	if len(errs) > 0 {
		c.pollErrors.Add(uint64(len(errs)))
	}
	if success == 0 {
		// 所有数据源均失败，不更新快照，避免误判为全部连接关闭。
		return
	}
	c.pollConnections.Add(uint64(len(conns)))
	if tr == nil {
		return
	}
	events := tr.ApplyPoll(conns, c.now())
	c.dispatch(events)
}

func (c *Collector) runEBPF(ctx context.Context, src ebpfSource) {
	err := src.Read(ctx, func(ev EBPFConn) {
		c.ebpfEvents.Add(1)
		now := c.now()
		if ev.Time.IsZero() {
			ev.Time = now
		}
		c.stateMu.RLock()
		tr := c.tracker
		c.stateMu.RUnlock()
		if tr == nil {
			return
		}
		events := tr.ApplyEBPF(ev, now)
		c.dispatch(events)
	})
	_ = src.Close()
	if err != nil && ctx.Err() == nil {
		c.stateMu.Lock()
		c.ebpfErrorLast = err.Error()
		c.caps.EBPF.Active = false
		c.caps.EBPF.Reason = "runtime error: " + err.Error()
		c.caps.Mode = ModePoll
		c.caps.Fallback = true
		c.caps.FallbackReason = c.caps.EBPF.Reason
		c.stateMu.Unlock()
	}
}

// Run 启动采集循环直到 ctx 取消。启动时探测能力并应用资源自限。
func (c *Collector) Run(ctx context.Context) error {
	if err := c.cfg.Validate(); err != nil {
		return err
	}
	cfg := c.cfg
	appliedMem, prevMem := applyPlatformMemoryLimit(cfg.MemoryLimitMB)
	defer debug.SetMemoryLimit(prevMem)

	caps, src := c.resolveCapabilities()
	caps.GOMemLimitBytes = appliedMem
	caps.MemoryLimitApplied = appliedMem > 0

	tr := newTracker(trackerConfig{
		DedupeWindow:       cfg.DedupeWindow,
		Retention:          cfg.Retention,
		ShortConnThreshold: cfg.ShortConnThreshold,
	})

	c.stateMu.Lock()
	c.caps = caps
	c.ebpfSource = src
	c.tracker = tr
	c.effectiveInt = cfg.PollInterval
	c.stateMu.Unlock()

	var wg sync.WaitGroup
	if src != nil {
		wg.Add(1)
		go func() {
			defer wg.Done()
			c.runEBPF(ctx, src)
		}()
	}

	limiter := NewCPULimiter(cfg.CPULimitPercent, cfg.PollInterval, cfg.PollInterval*4)
	timer := time.NewTimer(0)
	defer timer.Stop()
	defer c.udp.close()
	for {
		select {
		case <-ctx.Done():
			wg.Wait()
			return nil
		case <-timer.C:
			c.doPoll()
			next := cfg.PollInterval
			if cpuNow, err := c.cpuTime(); err == nil {
				var throttled bool
				next, _, throttled = limiter.Observe(c.now(), cpuNow)
				if throttled {
					c.throttledCycles.Add(1)
				}
			}
			c.stateMu.Lock()
			c.effectiveInt = next
			c.stateMu.Unlock()
			timer.Reset(next)
		}
	}
}
