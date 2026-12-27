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

// ApplyProcessBudget 将 Agent 和之后启动的 PowerShell 放在同一个作业中。
// Windows 按整机的万分比记 CPU，而配置以一个逻辑核为 100%。
func ApplyProcessBudget(cfg Config) error {
	job, err := windows.CreateJobObject(nil, nil)
	if err != nil {
		return fmt.Errorf("create agent job: %w", err)
	}
	// 不设置 KILL_ON_JOB_CLOSE。最后一个句柄关闭后限制仍随作业内的进程存续。
	defer func() { _ = windows.CloseHandle(job) }()
	processors := windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS)
	rate := math.Floor(cfg.CPULimitPercent * 100 / float64(processors))
	if rate < 1 || rate > 10000 || math.IsNaN(rate) {
		return fmt.Errorf("CPU limit cannot be represented on %d processors", processors)
	}
	const enableHardCap = 0x1 | 0x4
	cpu := struct{ Flags, Rate uint32 }{enableHardCap, uint32(rate)}
	if _, err := windows.SetInformationJobObject(job, windows.JobObjectCpuRateControlInformation, uintptr(unsafe.Pointer(&cpu)), uint32(unsafe.Sizeof(cpu))); err != nil {
		return fmt.Errorf("set agent job CPU limit: %w", err)
	}
	// 工作集上限与 PRD / B-07 的 RSS 验收口径一致。JOB_MEMORY 限制提交量，
	// Go 保留地址空间和 PowerShell 子进程会在 RSS 未达 100 MiB 时触发 ERROR_COMMITMENT_LIMIT。
	var limits windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	limits.BasicLimitInformation.LimitFlags = jobObjectLimitWorkingSet
	limits.BasicLimitInformation.MinimumWorkingSetSize = 1 << 20
	limits.BasicLimitInformation.MaximumWorkingSetSize = uintptr(cfg.MemoryLimitMB) << 20
	if _, err := windows.SetInformationJobObject(job, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits))); err != nil {
		return fmt.Errorf("set agent job memory limit: %w", err)
	}
	if err := windows.AssignProcessToJobObject(job, windows.CurrentProcess()); err != nil {
		return fmt.Errorf("assign agent job: %w", err)
	}
	return nil
}
