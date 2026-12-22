package linux

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
)

// Linux SSH 60 秒无代理性能采样使用的只读命令（均在 whitelist 精确白名单内）。
const (
	CommandProcStat      = "cat /proc/stat"
	CommandProcMeminfo   = "cat /proc/meminfo"
	CommandProcDiskstats = "cat /proc/diskstats"
	CommandProcNetDev    = "cat /proc/net/dev"
	CommandDfPT          = "df -PT"
)

// SamplingGap 采样缺失项：不补零、不插值，由调用方记录或上报原因。
type SamplingGap struct {
	Item   string `json:"item"`
	Reason string `json:"reason"`
}

// SamplingRound 单台主机一轮 60 秒无代理采样的结果。
type SamplingRound struct {
	CollectedAt time.Time
	Samples     []metrics.MetricSample
	Gaps        []SamplingGap
}

// MetricSampler 维护单台主机的差分基线：首轮仅输出瞬时值（mem / disk_used），
// 连续两次有效采样起按实际时间间隔计算 CPU、磁盘读写与网络速率；
// 计数器回退或非正时间间隔时重建受影响组件的基线并跳过本轮差分值。
// 一个采样作业使用一个实例，方法内部串行化。
type MetricSampler struct {
	mu sync.Mutex

	hasCPU bool
	cpuAt  time.Time
	cpu    metrics.CPUStat

	hasDisk bool
	diskAt  time.Time
	disk    metrics.DiskStat

	hasNet bool
	netAt  time.Time
	net    metrics.NetStat
}

// NewMetricSampler 创建单主机采样器。
func NewMetricSampler() *MetricSampler { return &MetricSampler{} }

// Sample 经受控 CommandRunner（白名单校验与审计由 runner 负责）执行一轮只读采样。
func (s *MetricSampler) Sample(ctx context.Context, runner executor.CommandRunner, now time.Time) (SamplingRound, error) {
	if runner == nil {
		return SamplingRound{}, errors.New("linux: command runner required")
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	now = now.UTC()
	ts := now.Unix()
	round := SamplingRound{CollectedAt: now}

	run := func(command string) (executor.CommandResult, bool, error) {
		res, err := runner.Run(ctx, command, false)
		if err != nil {
			if ctx.Err() != nil {
				return executor.CommandResult{}, false, ctx.Err()
			}
			return executor.CommandResult{}, false, fmt.Errorf("linux: sampling command %q: %w", command, err)
		}
		return res, res.ExitCode == 0, nil
	}
	failed := func(command string, res executor.CommandResult) SamplingGap {
		return SamplingGap{Item: gapItem(command), Reason: fmt.Sprintf("%s failed (exit %d)", command, res.ExitCode)}
	}

	// 瞬时值：内存使用率。
	memRes, memOK, err := run(CommandProcMeminfo)
	if err != nil {
		return SamplingRound{}, err
	}
	if !memOK {
		round.Gaps = append(round.Gaps, failed(CommandProcMeminfo, memRes))
	} else if pct, _, _, parseErr := metrics.ParseProcMeminfo(bytes.NewReader(memRes.Stdout)); parseErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "mem", Reason: "invalid /proc/meminfo output"})
	} else {
		round.Samples = append(round.Samples, metrics.MetricSample{
			Metric: metrics.MetricMem, TS: ts, Value: clampPercent(pct),
		})
	}

	// 瞬时值：根挂载点磁盘使用率。
	dfRes, dfOK, err := run(CommandDfPT)
	if err != nil {
		return SamplingRound{}, err
	}
	if !dfOK {
		round.Gaps = append(round.Gaps, failed(CommandDfPT, dfRes))
	} else if pct, found := rootDiskUsage(string(dfRes.Stdout)); !found {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_used", Reason: "root mountpoint not found"})
	} else {
		round.Samples = append(round.Samples, metrics.MetricSample{
			Metric: metrics.MetricDiskUsed, TS: ts, Value: pct,
		})
	}

	// 差分值：CPU 使用率。
	statRes, statOK, err := run(CommandProcStat)
	if err != nil {
		return SamplingRound{}, err
	}
	if !statOK {
		round.Gaps = append(round.Gaps, failed(CommandProcStat, statRes))
	} else if cur, parseErr := metrics.ParseProcStat(bytes.NewReader(statRes.Stdout)); parseErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "invalid /proc/stat output"})
	} else if !s.hasCPU {
		s.hasCPU, s.cpuAt, s.cpu = true, now, cur
	} else {
		elapsed := now.Sub(s.cpuAt).Seconds()
		switch {
		case elapsed <= 0:
			s.cpuAt, s.cpu = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "non-positive sample interval"})
		case cpuCounterReset(s.cpu, cur):
			s.cpuAt, s.cpu = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "cpu", Reason: "counter reset"})
		default:
			round.Samples = append(round.Samples, metrics.MetricSample{
				Metric: metrics.MetricCPU, TS: ts, Value: clampPercent(metrics.CPUPercent(s.cpu, cur)),
			})
			s.cpuAt, s.cpu = now, cur
		}
	}

	// 差分值：磁盘 IOPS 与吞吐。
	diskRes, diskOK, err := run(CommandProcDiskstats)
	if err != nil {
		return SamplingRound{}, err
	}
	if !diskOK {
		round.Gaps = append(round.Gaps, failed(CommandProcDiskstats, diskRes))
	} else if cur, parseErr := metrics.ParseProcDiskstats(bytes.NewReader(diskRes.Stdout)); parseErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "invalid /proc/diskstats output"})
	} else if !s.hasDisk {
		s.hasDisk, s.diskAt, s.disk = true, now, cur
	} else {
		elapsed := now.Sub(s.diskAt).Seconds()
		switch {
		case elapsed <= 0:
			s.diskAt, s.disk = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "non-positive sample interval"})
		case diskCounterReset(s.disk, cur):
			s.diskAt, s.disk = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "disk_io", Reason: "counter reset"})
		default:
			round.Samples = append(round.Samples,
				metrics.MetricSample{Metric: metrics.MetricDiskIOPSR, TS: ts,
					Value: float64(cur.ReadsCompleted-s.disk.ReadsCompleted) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskIOPSW, TS: ts,
					Value: float64(cur.WritesCompleted-s.disk.WritesCompleted) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskBPSR, TS: ts,
					Value: float64(cur.SectorsRead-s.disk.SectorsRead) * 512.0 / elapsed},
				metrics.MetricSample{Metric: metrics.MetricDiskBPSW, TS: ts,
					Value: float64(cur.SectorsWritten-s.disk.SectorsWritten) * 512.0 / elapsed},
			)
			s.diskAt, s.disk = now, cur
		}
	}

	// 差分值：网络收发速率。
	netRes, netOK, err := run(CommandProcNetDev)
	if err != nil {
		return SamplingRound{}, err
	}
	if !netOK {
		round.Gaps = append(round.Gaps, failed(CommandProcNetDev, netRes))
	} else if cur, parseErr := metrics.ParseProcNetDev(bytes.NewReader(netRes.Stdout)); parseErr != nil {
		round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "invalid /proc/net/dev output"})
	} else if !s.hasNet {
		s.hasNet, s.netAt, s.net = true, now, cur
	} else {
		elapsed := now.Sub(s.netAt).Seconds()
		switch {
		case elapsed <= 0:
			s.netAt, s.net = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "non-positive sample interval"})
		case cur.RXBytes < s.net.RXBytes || cur.TXBytes < s.net.TXBytes:
			s.netAt, s.net = now, cur
			round.Gaps = append(round.Gaps, SamplingGap{Item: "net", Reason: "counter reset"})
		default:
			round.Samples = append(round.Samples,
				metrics.MetricSample{Metric: metrics.MetricNetRX, TS: ts,
					Value: float64(cur.RXBytes-s.net.RXBytes) / elapsed},
				metrics.MetricSample{Metric: metrics.MetricNetTX, TS: ts,
					Value: float64(cur.TXBytes-s.net.TXBytes) / elapsed},
			)
			s.netAt, s.net = now, cur
		}
	}

	return round, nil
}

func gapItem(command string) string {
	switch command {
	case CommandProcMeminfo:
		return "mem"
	case CommandProcStat:
		return "cpu"
	case CommandProcDiskstats:
		return "disk_io"
	case CommandProcNetDev:
		return "net"
	case CommandDfPT:
		return "disk_used"
	default:
		return "sampling"
	}
}

func cpuCounterReset(prev, cur metrics.CPUStat) bool {
	return cur.User < prev.User || cur.Nice < prev.Nice || cur.System < prev.System ||
		cur.Idle < prev.Idle || cur.IOWait < prev.IOWait || cur.IRQ < prev.IRQ ||
		cur.SoftIRQ < prev.SoftIRQ || cur.Steal < prev.Steal
}

func diskCounterReset(prev, cur metrics.DiskStat) bool {
	return cur.ReadsCompleted < prev.ReadsCompleted || cur.SectorsRead < prev.SectorsRead ||
		cur.WritesCompleted < prev.WritesCompleted || cur.SectorsWritten < prev.SectorsWritten
}

// rootDiskUsage 从 df -PT 输出取根挂载点的使用率（0~100）。
func rootDiskUsage(output string) (float64, bool) {
	for _, partition := range parseDF(output) {
		if partition.Mountpoint != "/" || partition.SizeBytes <= 0 {
			continue
		}
		return clampPercent(float64(partition.UsedBytes) * 100.0 / float64(partition.SizeBytes)), true
	}
	return 0, false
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
