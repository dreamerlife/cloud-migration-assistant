//go:build windows

package agent

import (
	"fmt"
	"time"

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
