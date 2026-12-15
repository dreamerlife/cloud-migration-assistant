//go:build linux || darwin

package agent

import (
	"fmt"
	"time"

	"golang.org/x/sys/unix"
)

// processCPUTime 返回当前进程累计 CPU 时间（用户态 + 内核态）。
func processCPUTime() (time.Duration, error) {
	var ru unix.Rusage
	if err := unix.Getrusage(unix.RUSAGE_SELF, &ru); err != nil {
		return 0, fmt.Errorf("getrusage: %w", err)
	}
	user := time.Duration(ru.Utime.Sec)*time.Second + time.Duration(int64(ru.Utime.Usec))*time.Microsecond
	sys := time.Duration(ru.Stime.Sec)*time.Second + time.Duration(int64(ru.Stime.Usec))*time.Microsecond
	return user + sys, nil
}
