package windows

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"

	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
)

// SamplingGap 采样缺失项：不补零、不插值，由调用方记录或上报原因。
type SamplingGap = metrics.SamplingGap

// SamplingRound 单台主机一轮 60 秒无代理采样的结果。
type SamplingRound = metrics.SamplingRound

type perfPayload struct {
	CPU     json.RawMessage `json:"cpu"`
	Mem     json.RawMessage `json:"mem"`
	Disk    json.RawMessage `json:"disk"`
	Net     json.RawMessage `json:"net"`
	Volumes json.RawMessage `json:"volumes"`
}

type winCPU struct {
	Name              string
	PercentIdleTime   *uint64
	TimestampSys100NS *uint64 `json:"Timestamp_Sys100NS"`
}

type winMemory struct {
	TotalVisibleMemorySize *uint64
	FreePhysicalMemory     *uint64
}

type winDisk struct {
	Name                 string
	DiskReadsPerSec      *uint64
	DiskWritesPerSec     *uint64
	DiskReadBytesPerSec  *uint64
	DiskWriteBytesPerSec *uint64
}

type winNet struct {
	Name                string
	BytesReceivedPerSec *uint64
	BytesSentPerSec     *uint64
}

type winVolume struct {
	DeviceID  string
	Size      *uint64
	FreeSpace *uint64
}

// MetricSampler 维护单台 Windows 主机的差分基线：首轮仅输出瞬时值（mem / disk_used），
// 连续两次有效采样起按实际时间间隔计算 CPU、磁盘读写与网络速率；
// 计数器回退或非正时间间隔时重建受影响组件的基线并跳过本轮差分值。
// 一个采样作业使用一个实例，方法内部串行化。
type MetricSampler struct {
	mu sync.Mutex

	hasCPU   bool
	cpuAt    time.Time
	cpuIdle  uint64
	cpuTS    uint64
	cpuCount int

	hasDisk bool
	diskAt  time.Time
	disk    diskCounters

	hasNet bool
	netAt  time.Time
	netRX  uint64
	netTX  uint64
}

type diskCounters struct {
	reads      uint64
	writes     uint64
	readBytes  uint64
	writeBytes uint64
}

// NewMetricSampler 创建单主机采样器。
func NewMetricSampler() *MetricSampler { return &MetricSampler{} }

// Sample 经受控 CommandRunner（白名单校验与审计由 runner 负责）执行一轮只读采样。
func (s *MetricSampler) Sample(ctx context.Context, runner executor.CommandRunner, now time.Time) (SamplingRound, error) {
	if runner == nil {
		return SamplingRound{}, errors.New("windows: command runner required")
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	now = now.UTC()
	ts := now.Unix()
	round := SamplingRound{CollectedAt: now}

	res, err := runner.Run(ctx, CmdPerfSample, false)
	if err != nil {
		if ctx.Err() != nil {
			return SamplingRound{}, ctx.Err()
		}
		return SamplingRound{}, fmt.Errorf("windows: sampling command failed: %w", err)
	}
	if res.ExitCode != 0 {
		return SamplingRound{}, fmt.Errorf("windows: sampling command failed (exit %d)", res.ExitCode)
	}
	trimmed := bytes.TrimSpace(res.Stdout)
	if len(trimmed) == 0 {
		return SamplingRound{}, errors.New("windows: empty sampling output")
	}
	var payload perfPayload
	if err := json.Unmarshal(trimmed, &payload); err != nil {
		return SamplingRound{}, fmt.Errorf("windows: decode sampling payload: %w", err)
	}

	// 瞬时值：内存使用率（Win32_OperatingSystem 数值字段，单位 KB）。
	memItems, memErr := decodeList[winMemory](payload.Mem)
	switch {
	case memErr != nil:
		round.Gaps = append(round.Gaps, SamplingGap{Item: "mem", Reason: "invalid memory counters"})
	case len(memItems) == 0:
		round.Gaps = append(round.Gaps, SamplingGap{Item: "mem", Reason: "missing memory counters"})
	default:
		item := memItems[0]
		if item.TotalVisibleMemorySize == nil || item.FreePhysicalMemory == nil || *item.TotalVisibleMemorySize == 0 {
			round.Gaps = append(round.Gaps, SamplingGap{Item: "mem", Reason: "incomplete memory counters"})
		} else {
			total := *item.TotalVisibleMemorySize
			free := *item.FreePhysicalMemory
			if free > total {
				free = total
			}
			round.Samples = append(round.Samples, metrics.MetricSample{
				Metric: metrics.MetricMem, TS: ts,
				Value: clampPercent(float64(total-free) * 100.0 / float64(total)),
			})
		}
	}

	// 瞬时值：系统盘（默认 C:）磁盘使用率（Win32_LogicalDisk 数值字段，单位字节）。
	volumes, volErr := decodeList[winVolume](payload.Volumes)
	switch {
	case volErr != nil:
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_used", Reason: "invalid fixed disk counters"})
	case len(volumes) == 0:
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_used", Reason: "missing fixed disk counters"})
	default:
		if pct, found := systemVolumeUsage(volumes); !found {
			round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_used", Reason: "system volume not found"})
		} else {
			round.Samples = append(round.Samples, metrics.MetricSample{
				Metric: metrics.MetricDiskUsed, TS: ts, Value: pct,
			})
		}
	}

	// 差分值：CPU 使用率（Win32_PerfRawData_PerfOS_Processor 原始空闲时间与时间戳，100ns 单位）。
	cpuItems, cpuErr := decodeList[winCPU](payload.CPU)
	if cpuErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "invalid cpu counters"})
	} else if idle, timestamp, count, ok := selectCPUCounter(cpuItems); !ok {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "missing cpu counters"})
	} else if !s.hasCPU {
		s.hasCPU, s.cpuAt, s.cpuIdle, s.cpuTS, s.cpuCount = true, now, idle, timestamp, count
	} else if s.cpuCount != count {
		s.cpuAt, s.cpuIdle, s.cpuTS, s.cpuCount = now, idle, timestamp, count
		round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "counter set changed"})
	} else {
		elapsed := now.Sub(s.cpuAt).Seconds()
		switch {
		case elapsed <= 0:
			s.cpuAt, s.cpuIdle, s.cpuTS = now, idle, timestamp
			round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "non-positive sample interval"})
		case idle < s.cpuIdle || timestamp < s.cpuTS:
			s.cpuAt, s.cpuIdle, s.cpuTS = now, idle, timestamp
			round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "counter reset"})
		case timestamp == s.cpuTS:
			s.cpuAt, s.cpuIdle, s.cpuTS = now, idle, timestamp
			round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "non-positive sample interval"})
		default:
			idleDelta := idle - s.cpuIdle
			tsDelta := timestamp - s.cpuTS
			idleRatio := float64(idleDelta) / float64(s.cpuCount) / float64(tsDelta)
			round.Samples = append(round.Samples, metrics.MetricSample{
				Metric: metrics.MetricCPU, TS: ts,
				Value: clampPercent(100.0 * (1.0 - idleRatio)),
			})
			s.cpuAt, s.cpuIdle, s.cpuTS = now, idle, timestamp
		}
	}

	// 差分值：磁盘 IOPS 与吞吐（Win32_PerfRawData_PerfDisk_PhysicalDisk 原始累计计数）。
	diskItems, diskErr := decodeList[winDisk](payload.Disk)
	if diskErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "invalid disk counters"})
	} else if cur, ok := selectDiskCounters(diskItems); !ok {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "missing disk counters"})
	} else if !s.hasDisk {
		s.hasDisk, s.diskAt, s.disk = true, now, cur
	} else {
		elapsed := now.Sub(s.diskAt).Seconds()
		switch {
		case elapsed <= 0:
			s.diskAt, s.disk = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "non-positive sample interval"})
		case cur.reads < s.disk.reads || cur.writes < s.disk.writes ||
			cur.readBytes < s.disk.readBytes || cur.writeBytes < s.disk.writeBytes:
			s.diskAt, s.disk = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "counter reset"})
		default:
			round.Samples = append(round.Samples,
				metrics.MetricSample{Metric: metrics.MetricDiskIOPSR, TS: ts,
					Value: float64(cur.reads-s.disk.reads) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskIOPSW, TS: ts,
					Value: float64(cur.writes-s.disk.writes) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskBPSR, TS: ts,
					Value: float64(cur.readBytes-s.disk.readBytes) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskBPSW, TS: ts,
					Value: float64(cur.writeBytes-s.disk.writeBytes) / elapsed},
			)
			s.diskAt, s.disk = now, cur
		}
	}

	// 差分值：网络收发速率（Win32_PerfRawData_Tcpip_NetworkInterface 原始累计字节，排除回环）。
	netItems, netErr := decodeList[winNet](payload.Net)
	if netErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "invalid network counters"})
	} else if rx, tx, ok := selectNetCounters(netItems); !ok {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "missing network counters"})
	} else if !s.hasNet {
		s.hasNet, s.netAt, s.netRX, s.netTX = true, now, rx, tx
	} else {
		elapsed := now.Sub(s.netAt).Seconds()
		switch {
		case elapsed <= 0:
			s.netAt, s.netRX, s.netTX = now, rx, tx
			round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "non-positive sample interval"})
		case rx < s.netRX || tx < s.netTX:
			s.netAt, s.netRX, s.netTX = now, rx, tx
			round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "counter reset"})
		default:
			round.Samples = append(round.Samples,
				metrics.MetricSample{Metric: metrics.MetricNetRX, TS: ts, Value: float64(rx-s.netRX) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricNetTX, TS: ts, Value: float64(tx-s.netTX) / elapsed},
			)
			s.netAt, s.netRX, s.netTX = now, rx, tx
		}
	}

	return round, nil
}

// selectCPUCounter 优先使用 _Total 实例；缺失时对各实例空闲时间求和并记录实例数（等价于多核平均空闲率）。
func selectCPUCounter(items []winCPU) (idle, timestamp uint64, count int, ok bool) {
	for _, item := range items {
		if strings.EqualFold(strings.TrimSpace(item.Name), "_Total") {
			if item.PercentIdleTime == nil || item.TimestampSys100NS == nil {
				return 0, 0, 0, false
			}
			return *item.PercentIdleTime, *item.TimestampSys100NS, 1, true
		}
	}
	var idleSum uint64
	haveTimestamp := false
	for _, item := range items {
		if item.PercentIdleTime == nil || item.TimestampSys100NS == nil {
			continue
		}
		idleSum += *item.PercentIdleTime
		if !haveTimestamp {
			timestamp = *item.TimestampSys100NS
			haveTimestamp = true
		}
		count++
	}
	if count == 0 {
		return 0, 0, 0, false
	}
	return idleSum, timestamp, count, true
}

// selectDiskCounters 优先使用 _Total 实例；缺失时汇总所有计数器完整的物理盘实例。
func selectDiskCounters(items []winDisk) (diskCounters, bool) {
	for _, item := range items {
		if strings.EqualFold(strings.TrimSpace(item.Name), "_Total") {
			if item.DiskReadsPerSec == nil || item.DiskWritesPerSec == nil ||
				item.DiskReadBytesPerSec == nil || item.DiskWriteBytesPerSec == nil {
				return diskCounters{}, false
			}
			return diskCounters{
				reads: *item.DiskReadsPerSec, writes: *item.DiskWritesPerSec,
				readBytes: *item.DiskReadBytesPerSec, writeBytes: *item.DiskWriteBytesPerSec,
			}, true
		}
	}
	var out diskCounters
	found := false
	for _, item := range items {
		if item.DiskReadsPerSec == nil || item.DiskWritesPerSec == nil ||
			item.DiskReadBytesPerSec == nil || item.DiskWriteBytesPerSec == nil {
			continue
		}
		out.reads += *item.DiskReadsPerSec
		out.writes += *item.DiskWritesPerSec
		out.readBytes += *item.DiskReadBytesPerSec
		out.writeBytes += *item.DiskWriteBytesPerSec
		found = true
	}
	return out, found
}

// selectNetCounters 汇总所有非回环网卡的收发字节计数，跳过缺少计数器的实例。
func selectNetCounters(items []winNet) (rx, tx uint64, ok bool) {
	for _, item := range items {
		name := strings.ToLower(strings.TrimSpace(item.Name))
		if strings.Contains(name, "loopback") {
			continue
		}
		if item.BytesReceivedPerSec == nil || item.BytesSentPerSec == nil {
			continue
		}
		rx += *item.BytesReceivedPerSec
		tx += *item.BytesSentPerSec
		ok = true
	}
	return rx, tx, ok
}

// systemVolumeUsage 取系统盘（优先 C:，否则首个有效固定卷）的使用率（0~100）。
func systemVolumeUsage(volumes []winVolume) (float64, bool) {
	var chosen *winVolume
	for i := range volumes {
		if strings.EqualFold(strings.TrimSpace(volumes[i].DeviceID), "C:") {
			chosen = &volumes[i]
			break
		}
	}
	if chosen == nil {
		for i := range volumes {
			if volumes[i].Size != nil && *volumes[i].Size > 0 && volumes[i].FreeSpace != nil {
				chosen = &volumes[i]
				break
			}
		}
	}
	if chosen == nil || chosen.Size == nil || chosen.FreeSpace == nil || *chosen.Size == 0 {
		return 0, false
	}
	size := *chosen.Size
	free := *chosen.FreeSpace
	if free > size {
		free = size
	}
	return clampPercent(float64(size-free) * 100.0 / float64(size)), true
}

func clampPercent(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 100 {
		return 100
	}
	return v
}
