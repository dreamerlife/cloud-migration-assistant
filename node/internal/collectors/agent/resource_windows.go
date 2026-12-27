//go:build windows

package agent

import (
	"fmt"
	"math"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// processCPUTime 返回当前进程累计 CPU 时间（内核态 + 用户态），供 CPU 自限节流器计算占用率。
func processCPUTime() (time.Duration, error) {
	h := windows.CurrentProcess()
	var creation, exit, kernel, user windows.Filetime
	if err := windows.GetProcessTimes(h, &creation, &exit, &kernel, &user); err != nil {
		return 0, fmt.Errorf("GetProcessTimes: %w", err)
	}
	filetimeToDuration := func(ft windows.Filetime) time.Duration {
		ticks := uint64(ft.HighDateTime)<<32 | uint64(ft.LowDateTime)
		return time.Duration(ticks * 100) // 100ns 单位换算为纳秒
	}
	return filetimeToDuration(kernel) + filetimeToDuration(user), nil
}

// jobObjectLimitWorkingSet 是 Windows SDK JOB_OBJECT_LIMIT_WORKING_SET（0x00000001）。
const jobObjectLimitWorkingSet = 0x00000001

// windowsJobWorkingSetMaxMB 作业内单个进程的工作集上限（MiB）。PRD 的内存预算是
// Agent 与 PowerShell 子进程合计 ≤ 100 MiB：每个进程上限取 48 MiB，合计最坏 96 MiB。
// Agent 自身 Go 堆软限在 Windows 上另按总预算的 42%（见 WindowsAgentMemoryLimitBytes）收紧，
// 避免依赖系统裁剪造成抖动。
const windowsJobWorkingSetMaxMB = 48

var (
	// agentJobHandle 当前进程所属作业句柄，供 CPU Governor 读取作业累计 CPU 时间。
	agentJobHandle windows.Handle
	// agentCPUGovernor 当前作业的滚动窗口 CPU 节流器（PowerShell 等重负载子进程使用）。
	agentCPUGovernor *cpuGovernor
)

// ApplyProcessBudget 将 Agent 和之后启动的 PowerShell 放在同一个作业中：
// 作业级 CPU 速率硬限 + 每进程工作集上限 + 滚动窗口 CPU 节流器共同保证
// Agent 与 PowerShell 合计 CPU ≤ 2%（单核口径）、工作集合计 ≤ 100 MiB。
// Windows 按整机的万分比记 CPU，而配置以一个逻辑核为 100%。
func ApplyProcessBudget(cfg Config) error {
	if agentCPUGovernor != nil {
		agentCPUGovernor.close()
		agentCPUGovernor = nil
	}
	if agentJobHandle != 0 {
		_ = windows.CloseHandle(agentJobHandle)
		agentJobHandle = 0
	}
	job, err := windows.CreateJobObject(nil, nil)
	if err != nil {
		return fmt.Errorf("create agent job: %w", err)
	}
	processors := windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS)
	rate := math.Floor(cfg.CPULimitPercent * 100 / float64(processors))
	if rate < 1 || rate > 10000 || math.IsNaN(rate) {
		_ = windows.CloseHandle(job)
		return fmt.Errorf("CPU limit cannot be represented on %d processors", processors)
	}
	const enableHardCap = 0x1 | 0x4
	cpu := struct{ Flags, Rate uint32 }{enableHardCap, uint32(rate)}
	if _, err := windows.SetInformationJobObject(job, windows.JobObjectCpuRateControlInformation, uintptr(unsafe.Pointer(&cpu)), uint32(unsafe.Sizeof(cpu))); err != nil {
		_ = windows.CloseHandle(job)
		return fmt.Errorf("set agent job CPU limit: %w", err)
	}
	// 工作集上限与 B-07 的 RSS 验收口径一致。JOB_MEMORY 限制提交量，
	// Go 保留地址空间和 PowerShell 子进程会在 RSS 未达上限时触发 ERROR_COMMITMENT_LIMIT。
	var limits windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	limits.BasicLimitInformation.LimitFlags = jobObjectLimitWorkingSet
	limits.BasicLimitInformation.MinimumWorkingSetSize = 1 << 20
	limits.BasicLimitInformation.MaximumWorkingSetSize = uintptr(windowsJobWorkingSetMaxMB) << 20
	if _, err := windows.SetInformationJobObject(job, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits))); err != nil {
		_ = windows.CloseHandle(job)
		return fmt.Errorf("set agent job memory limit: %w", err)
	}
	if err := windows.AssignProcessToJobObject(job, windows.CurrentProcess()); err != nil {
		_ = windows.CloseHandle(job)
		return fmt.Errorf("assign agent job: %w", err)
	}
	// 不设置 KILL_ON_JOB_CLOSE：作业随进程存续；句柄保留供 CPU Governor 查询作业累计 CPU。
	agentJobHandle = job
	agentCPUGovernor = startCPUGovernor(cfg.CPULimitPercent)
	return nil
}
