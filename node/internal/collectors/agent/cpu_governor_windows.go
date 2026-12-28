//go:build windows

package agent

import (
	"context"
	"os/exec"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	modNtdll             = windows.NewLazySystemDLL("ntdll.dll")
	procNtSuspendProcess = modNtdll.NewProc("NtSuspendProcess")
	procNtResumeProcess  = modNtdll.NewProc("NtResumeProcess")
)

const (
	// cpuGovernorWindow 滚动窗口：与 B-07 的 5 秒资源采样窗口同量级，覆盖采样起点相位。
	cpuGovernorWindow = 5 * time.Second
	// cpuGovernorSafety 只用目标上限的 75% 作为窗口预算，吸收 25ms 级别的调度与计数粒度抖动。
	cpuGovernorSafety = 0.75
	// cpuGovernorSampleInterval 后台采样作业累计 CPU 的间隔（用于保留进入重负载前的基线）。
	cpuGovernorSampleInterval = 100 * time.Millisecond
	// cpuGovernorTick 运行子进程期间检查并暂停/恢复的间隔。
	cpuGovernorTick = 25 * time.Millisecond
)

// jobAccountingInfo 对应 JOBOBJECT_BASIC_ACCOUNTING_INFORMATION（时间单位 100ns）。
type jobAccountingInfo struct {
	TotalUserTime             int64
	TotalKernelTime           int64
	ThisPeriodTotalUserTime   int64
	ThisPeriodTotalKernelTime int64
	TotalPageFaultCount       uint32
	TotalProcesses            uint32
	ActiveProcesses           uint32
	TotalTerminatedProcesses  uint32
}

// jobCPUTime 返回作业内全部进程（Agent 与 PowerShell 子进程）累计 CPU 时间。
func jobCPUTime() (time.Duration, error) {
	if agentJobHandle == 0 {
		return 0, windows.ERROR_INVALID_HANDLE
	}
	var info jobAccountingInfo
	if err := windows.QueryInformationJobObject(agentJobHandle, windows.JobObjectBasicAccountingInformation,
		uintptr(unsafe.Pointer(&info)), uint32(unsafe.Sizeof(info)), nil); err != nil {
		return 0, err
	}
	return time.Duration(info.TotalUserTime+info.TotalKernelTime) * 100, nil
}

type cpuTick struct {
	at  time.Time
	cpu time.Duration
}

// cpuGovernor 基于作业累计 CPU 时间对重负载子进程（PowerShell）做滚动窗口节流。
//
// Windows 作业对象的 CPU 速率硬限按较长周期结算，短窗口内仍可能出现超过 2% 的突发
// （例如冷启动 PowerShell/CIM 查询）。本 Governor 以 5 秒滚动窗口内作业 CPU ≤ 目标上限的
// 75% 为预算，超出时用 NtSuspendProcess 暂停子进程、窗口预算恢复后继续，抑制短窗口尖峰。
type cpuGovernor struct {
	limitPercent float64
	window       time.Duration
	safety       float64

	mu           sync.Mutex
	ticks        []cpuTick
	stop         chan struct{}
	childRunning bool
	once         sync.Once
}

func startCPUGovernor(limitPercent float64) *cpuGovernor {
	g := &cpuGovernor{
		limitPercent: limitPercent,
		window:       cpuGovernorWindow,
		safety:       cpuGovernorSafety,
		stop:         make(chan struct{}),
	}
	if limitPercent > 0 {
		go g.sampleLoop()
	}
	return g
}

func (g *cpuGovernor) close() {
	if g == nil {
		return
	}
	g.once.Do(func() { close(g.stop) })
}

func (g *cpuGovernor) sampleLoop() {
	ticker := time.NewTicker(cpuGovernorSampleInterval)
	defer ticker.Stop()
	for {
		select {
		case <-g.stop:
			return
		case <-ticker.C:
			g.mu.Lock()
			active := g.childRunning
			g.mu.Unlock()
			if !active {
				if cpu, err := jobCPUTime(); err == nil {
					g.record(time.Now(), cpu)
				}
			}
		}
	}
}

func (g *cpuGovernor) record(now time.Time, cpu time.Duration) {
	g.mu.Lock()
	defer g.mu.Unlock()
	// 两个采样协程可能乱序到达，旧值不能清掉已经消耗的预算。
	if n := len(g.ticks); n > 0 && (cpu < g.ticks[n-1].cpu || !now.After(g.ticks[n-1].at)) {
		return
	}
	g.ticks = append(g.ticks, cpuTick{at: now, cpu: cpu})
	// 保留比窗口多 1 秒的历史，使窗口起点前最近的一个样本可作为基准。
	cutoff := now.Add(-g.window - time.Second)
	drop := 0
	for drop < len(g.ticks)-1 && g.ticks[drop].at.Before(cutoff) {
		drop++
	}
	if drop > 0 {
		g.ticks = append(g.ticks[:0], g.ticks[drop:]...)
	}
}

// usage 返回滚动窗口内已消耗的作业 CPU 与预算；基准取不晚于 now-window 的最近样本，
// 没有更早样本时以最早样本为基准（保守计算，不会低估窗口消耗）。
func (g *cpuGovernor) usage(now time.Time) (used, allowed time.Duration, ok bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if len(g.ticks) == 0 {
		return 0, 0, false
	}
	cutoff := now.Add(-g.window)
	baseIdx := 0
	for i := range g.ticks {
		if !g.ticks[i].at.After(cutoff) {
			baseIdx = i
		} else {
			break
		}
	}
	base := g.ticks[baseIdx]
	last := g.ticks[len(g.ticks)-1]
	used = last.cpu - base.cpu
	if used < 0 {
		used = 0
	}
	span := last.at.Sub(base.at)
	if span > g.window {
		span = g.window
	}
	if span <= 0 {
		return used, 0, true
	}
	allowed = time.Duration(g.limitPercent / 100 * float64(span) * g.safety)
	return used, allowed, true
}

// waitForRoom 在启动新的重负载子进程前等待窗口预算回落（最多等一个窗口自然滑出）。
func (g *cpuGovernor) waitForRoom(ctx context.Context) {
	if g == nil || g.limitPercent <= 0 {
		return
	}
	for {
		now := time.Now()
		if cpu, err := jobCPUTime(); err == nil {
			g.record(now, cpu)
		}
		used, allowed, ok := g.usage(now)
		if !ok || allowed <= 0 || used <= allowed*2/5 {
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(50 * time.Millisecond):
		}
	}
}

// runCommand 启动并等待子进程，期间按窗口预算暂停/恢复子进程以约束瞬时 CPU。
func (g *cpuGovernor) runCommand(ctx context.Context, cmd *exec.Cmd) error {
	if g == nil || g.limitPercent <= 0 {
		return cmd.Run()
	}
	g.waitForRoom(ctx)
	if err := cmd.Start(); err != nil {
		return err
	}
	procHandle, _ := windows.OpenProcess(windows.PROCESS_SUSPEND_RESUME|windows.PROCESS_QUERY_LIMITED_INFORMATION,
		false, uint32(cmd.Process.Pid))
	waitCh := make(chan error, 1)
	go func() { waitCh <- cmd.Wait() }()
	if procHandle == 0 {
		return <-waitCh
	}
	defer func() { _ = windows.CloseHandle(procHandle) }()
	// 批处理串行执行。运行期间只保留一个采样源，挂起时按空闲频率检查预算。
	g.mu.Lock()
	g.childRunning = true
	g.mu.Unlock()
	defer func() { g.mu.Lock(); g.childRunning = false; g.mu.Unlock() }()
	ticker := time.NewTicker(cpuGovernorTick)
	defer ticker.Stop()
	suspended := false
	resume := func() {
		if suspended {
			if status, _, _ := procNtResumeProcess.Call(uintptr(procHandle)); status == 0 {
				suspended = false
				ticker.Reset(cpuGovernorTick)
			}
		}
	}
	defer resume()
	for {
		select {
		case err := <-waitCh:
			return err
		case <-ctx.Done():
			// CommandContext 的取消协程会终止进程；确保子进程未被悬挂后等待退出。
			resume()
			return <-waitCh
		case <-ticker.C:
			if cpu, err := jobCPUTime(); err == nil {
				g.record(time.Now(), cpu)
			}
			used, allowed, ok := g.usage(time.Now())
			if !ok || allowed <= 0 {
				continue
			}
			if !suspended && used >= allowed*55/100 {
				if status, _, _ := procNtSuspendProcess.Call(uintptr(procHandle)); status == 0 {
					suspended = true
					ticker.Reset(cpuGovernorSampleInterval)
				}
			} else if suspended && used <= allowed*30/100 {
				resume()
			}
		}
	}
}
