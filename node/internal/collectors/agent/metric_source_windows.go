//go:build windows

package agent

import (
	"fmt"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	// ioctlDiskPerformance 对应 IOCTL_DISK_PERFORMANCE（winioctl.h）。
	ioctlDiskPerformance = 0x00070020
	// ifTypeSoftwareLoopback 对应 IF_TYPE_SOFTWARE_LOOPBACK（ifmib.h），用于排除回环网卡。
	ifTypeSoftwareLoopback = 24
)

var (
	modKernel32              = windows.NewLazySystemDLL("kernel32.dll")
	procGetSystemTimes       = modKernel32.NewProc("GetSystemTimes")
	procGlobalMemoryStatusEx = modKernel32.NewProc("GlobalMemoryStatusEx")
)

// memoryStatusEx 对应 MEMORYSTATUSEX（WinBase.h）。
type memoryStatusEx struct {
	Length               uint32
	MemoryLoad           uint32
	TotalPhys            uint64
	AvailPhys            uint64
	TotalPageFile        uint64
	AvailPageFile        uint64
	TotalVirtual         uint64
	AvailVirtual         uint64
	AvailExtendedVirtual uint64
}

// diskPerformance 对应 DISK_PERFORMANCE（winioctl.h）。
type diskPerformance struct {
	BytesRead           int64
	BytesWritten        int64
	ReadTime            int64
	WriteTime           int64
	IdleTime            int64
	ReadCount           uint32
	WriteCount          uint32
	QueueDepth          uint32
	SplitCount          uint32
	QueryTime           int64
	StorageDeviceNumber uint32
	StorageManagerName  [8]uint16
}

// windowsMetricSampler 通过 Win32 API 读取 Windows 性能计数器，并交由 winMetricSampler 计算差分指标。
type windowsMetricSampler struct {
	compute winMetricSampler
}

func newPlatformMetricSampler(string) PlatformMetricSampler {
	return &windowsMetricSampler{}
}

// Sample 采集一轮 Windows 指标；单个来源失败时仅跳过该来源，不影响其他来源。
func (s *windowsMetricSampler) Sample(now time.Time, diskPath string) ([]MetricSample, error) {
	in := winSampleInput{DiskUsedPct: -1}
	if cpu, err := readWinSystemTimes(); err == nil {
		in.CPUOK, in.CPU = true, cpu
	}
	if pct, err := readWinMemoryUsedPercent(); err == nil {
		in.MemOK, in.MemUsedPct = true, pct
	}
	if diskPath == "" {
		diskPath = `C:\`
	}
	if pct := readWinDiskUsagePercent(diskPath); pct >= 0 {
		in.DiskUsedPct = pct
	}
	if disk, err := readWinDiskCounters(); err == nil {
		in.DiskOK, in.Disk = true, disk
	}
	if net, err := readWinNetCounters(); err == nil {
		in.NetOK, in.Net = true, net
	}
	return s.compute.sample(now, in), nil
}

// winSystemTimes 调用 GetSystemTimes 取累计空闲、内核（含空闲）与用户态时间。
func readWinSystemTimes() (winCPUTimes, error) {
	var idle, kernel, user windows.Filetime
	r1, _, callErr := procGetSystemTimes.Call(
		uintptr(unsafe.Pointer(&idle)),
		uintptr(unsafe.Pointer(&kernel)),
		uintptr(unsafe.Pointer(&user)),
	)
	if r1 == 0 {
		return winCPUTimes{}, fmt.Errorf("GetSystemTimes: %w", callErr)
	}
	return winCPUTimes{
		Idle:   uint64(idle.HighDateTime)<<32 | uint64(idle.LowDateTime),
		Kernel: uint64(kernel.HighDateTime)<<32 | uint64(kernel.LowDateTime),
		User:   uint64(user.HighDateTime)<<32 | uint64(user.LowDateTime),
	}, nil
}

// winMemoryUsedPercent 通过 GlobalMemoryStatusEx 计算物理内存使用率（0~100）。
func readWinMemoryUsedPercent() (float64, error) {
	ms := memoryStatusEx{Length: uint32(unsafe.Sizeof(memoryStatusEx{}))}
	r1, _, callErr := procGlobalMemoryStatusEx.Call(uintptr(unsafe.Pointer(&ms)))
	if r1 == 0 {
		return 0, fmt.Errorf("GlobalMemoryStatusEx: %w", callErr)
	}
	if ms.TotalPhys == 0 {
		return 0, fmt.Errorf("GlobalMemoryStatusEx: total physical memory is zero")
	}
	avail := ms.AvailPhys
	if avail > ms.TotalPhys {
		avail = ms.TotalPhys
	}
	return float64(ms.TotalPhys-avail) * 100.0 / float64(ms.TotalPhys), nil
}

// winDiskUsagePercent 通过 GetDiskFreeSpaceEx 返回指定磁盘的使用率；不可用时返回 -1。
func readWinDiskUsagePercent(path string) float64 {
	p, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return -1
	}
	var freeAvailable, total, totalFree uint64
	if err := windows.GetDiskFreeSpaceEx(p, &freeAvailable, &total, &totalFree); err != nil {
		return -1
	}
	if total == 0 {
		return -1
	}
	free := totalFree
	if free > total {
		free = total
	}
	return float64(total-free) * 100.0 / float64(total)
}

// winDiskCounters 汇总各物理磁盘的 IOCTL_DISK_PERFORMANCE 计数；全部不可用时返回错误。
func readWinDiskCounters() (winDiskCounters, error) {
	var out winDiskCounters
	opened := 0
	for i := 0; i < 16; i++ {
		name := fmt.Sprintf(`\\.\PhysicalDrive%d`, i)
		p, err := windows.UTF16PtrFromString(name)
		if err != nil {
			continue
		}
		h, err := windows.CreateFile(p, windows.GENERIC_READ, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, nil, windows.OPEN_EXISTING, 0, 0)
		if err != nil {
			continue
		}
		var perf diskPerformance
		var returned uint32
		ioErr := windows.DeviceIoControl(h, ioctlDiskPerformance, nil, 0, (*byte)(unsafe.Pointer(&perf)), uint32(unsafe.Sizeof(perf)), &returned, nil)
		_ = windows.CloseHandle(h)
		if ioErr != nil {
			continue
		}
		opened++
		out.Reads += uint64(perf.ReadCount)
		out.Writes += uint64(perf.WriteCount)
		out.BytesRead += uint64(perf.BytesRead)
		out.BytesWritten += uint64(perf.BytesWritten)
	}
	if opened == 0 {
		return winDiskCounters{}, fmt.Errorf("no physical disk performance counters available")
	}
	return out, nil
}

// winNetCounters 通过 GetIfTable2 汇总非回环、处于 Up 状态的网卡收发字节。
func readWinNetCounters() (winNetCounters, error) {
	var table *windows.MibIfTable2
	if err := windows.GetIfTable2Ex(0, &table); err != nil {
		return winNetCounters{}, fmt.Errorf("GetIfTable2: %w", err)
	}
	defer windows.FreeMibTable(unsafe.Pointer(table))
	count := int(table.NumEntries)
	if count <= 0 {
		return winNetCounters{}, fmt.Errorf("GetIfTable2: no interfaces")
	}
	rows := unsafe.Slice(&table.Table[0], count)
	var out winNetCounters
	for i := range rows {
		row := &rows[i]
		if row.Type == ifTypeSoftwareLoopback || row.OperStatus != windows.IfOperStatusUp {
			continue
		}
		out.RXBytes += row.InOctets
		out.TXBytes += row.OutOctets
	}
	return out, nil
}
