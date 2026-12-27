package agent

import (
	"runtime/debug"
	"time"
)

// memoryHeadroomFactor 将 GOMEMLIMIT 设为内存上限的 85%，为 Go 二进制的代码段、
// 运行时栈与内核缓冲区留出余量，保证进程 RSS 不超过配置上限。
const memoryHeadroomFactor = 0.85

// MemoryLimitBytes 计算 GOMEMLIMIT 软限制字节数（85% 余量）；limitMB <= 0 返回 0。
func MemoryLimitBytes(limitMB int) int64 {
	if limitMB <= 0 {
		return 0
	}
	total := int64(limitMB) * 1024 * 1024
	return int64(float64(total) * memoryHeadroomFactor)
}

// windowsAgentMemoryFactor Windows 上 Agent 与 PowerShell 子进程共享 100 MiB 预算：
// 作业内每进程工作集上限 48 MiB，Agent 自身 Go 堆软限按总预算的 42% 收紧，
// 两者合计最坏不超过 96 MiB。
const windowsAgentMemoryFactor = 0.42

// WindowsAgentMemoryLimitBytes 计算 Windows 平台 Agent 自身的 Go 堆软限制（总预算的 42%）；limitMB <= 0 返回 0。
func WindowsAgentMemoryLimitBytes(limitMB int) int64 {
	if limitMB <= 0 {
		return 0
	}
	total := int64(limitMB) * 1024 * 1024
	return int64(float64(total) * windowsAgentMemoryFactor)
}

// ApplyMemoryLimit 通过 runtime/debug.SetMemoryLimit 施加软内存限制。
// 返回实际应用的字节数与之前的上限（调用方可在退出时恢复）。
func ApplyMemoryLimit(limitMB int) (applied int64, previous int64) {
	return applyMemoryLimitBytes(MemoryLimitBytes(limitMB))
}

func applyMemoryLimitBytes(applied int64) (appliedBytes int64, previous int64) {
	previous = debug.SetMemoryLimit(-1)
	if applied > 0 {
		debug.SetMemoryLimit(applied)
	}
	return applied, previous
}

// CPULimiter 基于进程 CPU 时间的自适应轮询节流器。
// 每轮观察窗口的 CPU 占用百分比（100% = 1 核）；超过配置上限时放大轮询间隔，
// 低于上限时逐步恢复到基础间隔，从而实现 Agent 的 CPU 自限（默认 ≤ 2%）。
type CPULimiter struct {
	LimitPercent      float64
	BaseInterval      time.Duration
	MaxInterval       time.Duration
	lastWall          time.Time
	lastCPU           time.Duration
	effectiveInterval time.Duration
	throttled         bool
	initialized       bool
}

// NewCPULimiter 创建 CPU 节流器；maxInterval <= 0 时默认为 base * 4。
func NewCPULimiter(limitPercent float64, base, maxInterval time.Duration) *CPULimiter {
	if base <= 0 {
		base = DefaultPollInterval
	}
	if maxInterval <= 0 {
		maxInterval = base * 4
	}
	if maxInterval < base {
		maxInterval = base
	}
	return &CPULimiter{
		LimitPercent:      limitPercent,
		BaseInterval:      base,
		MaxInterval:       maxInterval,
		effectiveInterval: base,
	}
}

// Observe 记录当前墙钟与进程累计 CPU 时间，返回下一次轮询间隔、窗口 CPU 百分比与是否限流。
func (l *CPULimiter) Observe(now time.Time, cpuTotal time.Duration) (next time.Duration, cpuPercent float64, throttled bool) {
	if !l.initialized {
		l.initialized = true
		l.lastWall = now
		l.lastCPU = cpuTotal
		l.effectiveInterval = l.BaseInterval
		return l.effectiveInterval, 0, false
	}
	wallDelta := now.Sub(l.lastWall)
	cpuDelta := cpuTotal - l.lastCPU
	if wallDelta <= 0 {
		return l.effectiveInterval, 0, l.throttled
	}
	if cpuDelta < 0 {
		cpuDelta = 0
	}
	cpuPercent = float64(cpuDelta) / float64(wallDelta) * 100
	l.lastWall = now
	l.lastCPU = cpuTotal

	if cpuPercent > l.LimitPercent {
		// 超出预算：按 1.5 倍放大间隔，直到上限。
		next = l.effectiveInterval + l.effectiveInterval/2
		if next <= l.effectiveInterval {
			next = l.effectiveInterval * 2
		}
		if next > l.MaxInterval {
			next = l.MaxInterval
		}
		l.effectiveInterval = next
		l.throttled = true
		return l.effectiveInterval, cpuPercent, true
	}
	// 低于预算：逐步回落到基础间隔。
	if l.effectiveInterval > l.BaseInterval {
		next = l.effectiveInterval * 4 / 5
		if next < l.BaseInterval {
			next = l.BaseInterval
		}
		l.effectiveInterval = next
	}
	if l.effectiveInterval <= l.BaseInterval {
		l.effectiveInterval = l.BaseInterval
		l.throttled = false
	}
	return l.effectiveInterval, cpuPercent, l.throttled
}

// EffectiveInterval 返回当前生效的轮询间隔。
func (l *CPULimiter) EffectiveInterval() time.Duration {
	if l.effectiveInterval <= 0 {
		return l.BaseInterval
	}
	return l.effectiveInterval
}
