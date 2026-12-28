//go:build windows

package agent

import (
	"errors"
	"fmt"
	"strconv"
	"strings"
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
	var cpuErr, memErr, diskErr, netErr, usageErr error
	in.CPU, cpuErr = readWinSystemTimes()
	in.CPUOK = cpuErr == nil
	in.MemUsedPct, memErr = readWinMemoryUsedPercent()
	in.MemOK = memErr == nil
	if diskPath == "" {
		diskPath = `C:\`
	}
	in.DiskUsedPct = readWinDiskUsagePercent(diskPath)
	if in.DiskUsedPct < 0 {
		usageErr = errors.New("disk usage unavailable")
	}
	in.Disks, diskErr = readWinDiskCounters()
	in.Adapters, netErr = readWinNetCounters()
	return s.compute.sample(now, in), errors.Join(cpuErr, memErr, usageErr, diskErr, netErr)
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

func readWinMemoryStatus() (memoryStatusEx, error) {
	ms := memoryStatusEx{Length: uint32(unsafe.Sizeof(memoryStatusEx{}))}
	r1, _, callErr := procGlobalMemoryStatusEx.Call(uintptr(unsafe.Pointer(&ms)))
	if r1 == 0 {
		return memoryStatusEx{}, fmt.Errorf("GlobalMemoryStatusEx: %w", callErr)
	}
	if ms.TotalPhys == 0 {
		return memoryStatusEx{}, fmt.Errorf("GlobalMemoryStatusEx: total physical memory is zero")
	}
	return ms, nil
}

func readWinMemoryUsedPercent() (float64, error) {
	ms, err := readWinMemoryStatus()
	if err != nil {
		return 0, err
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

// 系统枚举支持稀疏磁盘编号。枚举不完整或单盘失败时丢弃本轮磁盘基线。
func readWinDiskCounters() (map[string]winDiskCounters, error) {
	names := make([]uint16, 65536)
	n, err := windows.QueryDosDevice(nil, &names[0], uint32(len(names)))
	if err != nil {
		return nil, fmt.Errorf("QueryDosDevice: %w", err)
	}
	out := make(map[string]winDiskCounters)
	for offset := 0; offset < int(n) && names[offset] != 0; {
		end := offset
		for end < int(n) && names[end] != 0 {
			end++
		}
		name := windows.UTF16ToString(names[offset:end])
		offset = end + 1
		suffix, ok := strings.CutPrefix(name, "PhysicalDrive")
		if !ok {
			continue
		}
		if _, err := strconv.ParseUint(suffix, 10, 32); err != nil {
			continue
		}
		p, err := windows.UTF16PtrFromString("\\\\.\\" + name)
		if err != nil {
			return nil, err
		}
		h, err := windows.CreateFile(p, 0, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, nil, windows.OPEN_EXISTING, 0, 0)
		if err != nil {
			return nil, fmt.Errorf("open %s: %w", name, err)
		}
		var perf diskPerformance
		var returned uint32
		size := uint32(unsafe.Sizeof(perf))
		err = windows.DeviceIoControl(h, ioctlDiskPerformance, nil, 0, (*byte)(unsafe.Pointer(&perf)), size, &returned, nil)
		_ = windows.CloseHandle(h)
		if err != nil {
			return nil, fmt.Errorf("disk performance %s: %w", name, err)
		}
		if returned < size || perf.BytesRead < 0 || perf.BytesWritten < 0 {
			return nil, fmt.Errorf("invalid disk counters: %s", name)
		}
		out[name] = winDiskCounters{Reads: uint64(perf.ReadCount), Writes: uint64(perf.WriteCount), BytesRead: uint64(perf.BytesRead), BytesWritten: uint64(perf.BytesWritten)}
	}
	if len(out) == 0 {
		return nil, errors.New("no physical disk counters available")
	}
	return out, nil
}

func readWinNetCounters() (map[uint64]winNetCounters, error) {
	var table *windows.MibIfTable2
	if err := windows.GetIfTable2Ex(0, &table); err != nil {
		return nil, fmt.Errorf("GetIfTable2: %w", err)
	}
	defer windows.FreeMibTable(unsafe.Pointer(table))
	count := int(table.NumEntries)
	if count <= 0 {
		return nil, fmt.Errorf("GetIfTable2: no interfaces")
	}
	rows := unsafe.Slice(&table.Table[0], count)
	out := make(map[uint64]winNetCounters)
	for i := range rows {
		row := &rows[i]
		if row.Type == ifTypeSoftwareLoopback || row.OperStatus != windows.IfOperStatusUp {
			continue
		}
		out[row.InterfaceLuid] = winNetCounters{RXBytes: row.InOctets, TXBytes: row.OutOctets}
	}
	if len(out) == 0 {
		return nil, errors.New("no active network adapters")
	}
	return out, nil
}
