// Package metrics 提供 Linux procfs 性能指标的解析与差分口径，供 Agent 10 秒采样与无代理 SSH 60 秒采样共用。
package metrics

import (
	"bufio"
	"bytes"
	"fmt"
	"io"
	"strconv"
	"strings"
	"time"
)

// MetricSample 单次采样的指标点（与 proto/node.proto MetricPoint.metric 口径一致）。
type MetricSample struct {
	Metric string  `json:"metric"`
	TS     int64   `json:"ts"`
	Value  float64 `json:"value"`
}

// SamplingGap 采样缺失项：不补零、不插值，由调用方记录或上报原因。
type SamplingGap struct {
	Item   string `json:"item"`
	Reason string `json:"reason"`
}

// SamplingRound 单台主机一轮 60 秒无代理采样的结果（Linux SSH 与 Windows WinRM 共用）。
type SamplingRound struct {
	CollectedAt time.Time
	Samples     []MetricSample
	Gaps        []SamplingGap
}

// 指标名称常量（对齐 V1__init.sql 与 node.proto）。
const (
	MetricCPU       = "cpu"
	MetricMem       = "mem"
	MetricDiskIOPSR = "disk_iops_r"
	MetricDiskIOPSW = "disk_iops_w"
	MetricDiskBPSR  = "disk_bps_r"
	MetricDiskBPSW  = "disk_bps_w"
	MetricDiskUsed  = "disk_used"
	MetricNetRX     = "net_rx"
	MetricNetTX     = "net_tx"
)

// CPUStat /proc/stat 第一行汇总数据。
type CPUStat struct {
	User, Nice, System, Idle, IOWait, IRQ, SoftIRQ, Steal uint64
}

func (c CPUStat) Total() uint64 {
	return c.User + c.Nice + c.System + c.Idle + c.IOWait + c.IRQ + c.SoftIRQ + c.Steal
}

func (c CPUStat) IdleTotal() uint64 {
	return c.Idle + c.IOWait
}

// ParseProcStat 解析 /proc/stat 中的总 cpu 行。
func ParseProcStat(r io.Reader) (CPUStat, error) {
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if !strings.HasPrefix(line, "cpu ") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 5 {
			return CPUStat{}, fmt.Errorf("proc/stat cpu line too short: %q", line)
		}
		parse := func(idx int) uint64 {
			if idx >= len(fields) {
				return 0
			}
			v, _ := strconv.ParseUint(fields[idx], 10, 64)
			return v
		}
		return CPUStat{
			User:    parse(1),
			Nice:    parse(2),
			System:  parse(3),
			Idle:    parse(4),
			IOWait:  parse(5),
			IRQ:     parse(6),
			SoftIRQ: parse(7),
			Steal:   parse(8),
		}, nil
	}
	if err := sc.Err(); err != nil {
		return CPUStat{}, err
	}
	return CPUStat{}, fmt.Errorf("proc/stat missing aggregate cpu line")
}

// CPUPercent 计算两次 /proc/stat 采样间的 CPU 使用率（0~100）。
func CPUPercent(prev, curr CPUStat) float64 {
	totalDelta := curr.Total() - prev.Total()
	if totalDelta == 0 {
		return 0
	}
	idleDelta := curr.IdleTotal() - prev.IdleTotal()
	if idleDelta > totalDelta {
		return 0
	}
	return float64(totalDelta-idleDelta) * 100.0 / float64(totalDelta)
}

// ParseProcMeminfo 解析 /proc/meminfo 计算内存使用率（0~100）。
func ParseProcMeminfo(r io.Reader) (usedPercent float64, totalKB, availableKB uint64, err error) {
	var memTotal, memAvail, memFree, buffers, cached uint64
	hasAvail := false
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		fields := strings.Fields(sc.Text())
		if len(fields) < 2 {
			continue
		}
		val, perr := strconv.ParseUint(fields[1], 10, 64)
		if perr != nil {
			continue
		}
		switch fields[0] {
		case "MemTotal:":
			memTotal = val
		case "MemAvailable:":
			memAvail = val
			hasAvail = true
		case "MemFree:":
			memFree = val
		case "Buffers:":
			buffers = val
		case "Cached:":
			cached = val
		}
	}
	if err = sc.Err(); err != nil {
		return 0, 0, 0, err
	}
	if memTotal == 0 {
		return 0, 0, 0, fmt.Errorf("proc/meminfo missing MemTotal")
	}
	if !hasAvail {
		memAvail = memFree + buffers + cached
	}
	if memAvail > memTotal {
		memAvail = memTotal
	}
	used := memTotal - memAvail
	return float64(used) * 100.0 / float64(memTotal), memTotal, memAvail, nil
}

// DiskStat /proc/diskstats 汇总读写计数（扇区按 512 字节计）。
type DiskStat struct {
	ReadsCompleted  uint64
	SectorsRead     uint64
	WritesCompleted uint64
	SectorsWritten  uint64
}

// ParseProcDiskstats 解析 /proc/diskstats，跳过分区与虚拟回环/ram 设备。
func ParseProcDiskstats(r io.Reader) (DiskStat, error) {
	var out DiskStat
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		fields := strings.Fields(sc.Text())
		if len(fields) < 10 {
			continue
		}
		name := fields[2]
		if strings.HasPrefix(name, "loop") || strings.HasPrefix(name, "ram") || strings.HasPrefix(name, "dm-") {
			continue
		}
		reads, err1 := strconv.ParseUint(fields[3], 10, 64)
		secR, err2 := strconv.ParseUint(fields[5], 10, 64)
		writes, err3 := strconv.ParseUint(fields[7], 10, 64)
		secW, err4 := strconv.ParseUint(fields[9], 10, 64)
		if err1 != nil || err2 != nil || err3 != nil || err4 != nil {
			continue
		}
		out.ReadsCompleted += reads
		out.SectorsRead += secR
		out.WritesCompleted += writes
		out.SectorsWritten += secW
	}
	if err := sc.Err(); err != nil {
		return DiskStat{}, err
	}
	return out, nil
}

// NetStat /proc/net/dev 汇总收发字节数（排除 lo）。
type NetStat struct {
	RXBytes uint64
	TXBytes uint64
}

// ParseProcNetDev 解析 /proc/net/dev 汇总非 lo 网卡收发字节。
func ParseProcNetDev(r io.Reader) (NetStat, error) {
	var out NetStat
	sc := bufio.NewScanner(r)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		iface, rest, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		iface = strings.TrimSpace(iface)
		if iface == "lo" {
			continue
		}
		fields := strings.Fields(rest)
		if len(fields) < 9 {
			continue
		}
		rx, err1 := strconv.ParseUint(fields[0], 10, 64)
		tx, err2 := strconv.ParseUint(fields[8], 10, 64)
		if err1 != nil || err2 != nil {
			continue
		}
		out.RXBytes += rx
		out.TXBytes += tx
	}
	if err := sc.Err(); err != nil {
		return NetStat{}, err
	}
	return out, nil
}

// MetricSampler 维护上次采样基线，计算 10 秒间隔速率指标。
type MetricSampler struct {
	hasPrev  bool
	prevTime time.Time
	prevCPU  CPUStat
	prevDisk DiskStat
	prevNet  NetStat
}

// SampleFromProcData 从原始 /proc 字节内容计算本次 MetricSample 列表。
func (s *MetricSampler) SampleFromProcData(now time.Time, statData, meminfoData, diskstatsData, netdevData []byte, diskUsedPct float64) ([]MetricSample, error) {
	ts := now.Unix()
	var samples []MetricSample

	if len(meminfoData) > 0 {
		memPct, _, _, err := ParseProcMeminfo(bytes.NewReader(meminfoData))
		if err != nil {
			return nil, err
		}
		samples = append(samples, MetricSample{Metric: MetricMem, TS: ts, Value: memPct})
	}
	if diskUsedPct >= 0 {
		samples = append(samples, MetricSample{Metric: MetricDiskUsed, TS: ts, Value: diskUsedPct})
	}

	var curCPU CPUStat
	var curDisk DiskStat
	var curNet NetStat
	var err error
	if len(statData) > 0 {
		curCPU, err = ParseProcStat(bytes.NewReader(statData))
		if err != nil {
			return nil, err
		}
	}
	if len(diskstatsData) > 0 {
		curDisk, err = ParseProcDiskstats(bytes.NewReader(diskstatsData))
		if err != nil {
			return nil, err
		}
	}
	if len(netdevData) > 0 {
		curNet, err = ParseProcNetDev(bytes.NewReader(netdevData))
		if err != nil {
			return nil, err
		}
	}

	if s.hasPrev {
		elapsed := now.Sub(s.prevTime).Seconds()
		if elapsed > 0 {
			if len(statData) > 0 {
				samples = append(samples, MetricSample{Metric: MetricCPU, TS: ts, Value: CPUPercent(s.prevCPU, curCPU)})
			}
			if len(diskstatsData) > 0 {
				dr := float64(curDisk.ReadsCompleted-s.prevDisk.ReadsCompleted) / elapsed
				dw := float64(curDisk.WritesCompleted-s.prevDisk.WritesCompleted) / elapsed
				br := float64(curDisk.SectorsRead-s.prevDisk.SectorsRead) * 512.0 / elapsed
				bw := float64(curDisk.SectorsWritten-s.prevDisk.SectorsWritten) * 512.0 / elapsed
				samples = append(samples,
					MetricSample{Metric: MetricDiskIOPSR, TS: ts, Value: dr},
					MetricSample{Metric: MetricDiskIOPSW, TS: ts, Value: dw},
					MetricSample{Metric: MetricDiskBPSR, TS: ts, Value: br},
					MetricSample{Metric: MetricDiskBPSW, TS: ts, Value: bw},
				)
			}
			if len(netdevData) > 0 {
				rx := float64(curNet.RXBytes-s.prevNet.RXBytes) / elapsed
				tx := float64(curNet.TXBytes-s.prevNet.TXBytes) / elapsed
				samples = append(samples,
					MetricSample{Metric: MetricNetRX, TS: ts, Value: rx},
					MetricSample{Metric: MetricNetTX, TS: ts, Value: tx},
				)
			}
		}
	}

	s.prevTime = now
	s.prevCPU = curCPU
	s.prevDisk = curDisk
	s.prevNet = curNet
	s.hasPrev = true
	return samples, nil
}
