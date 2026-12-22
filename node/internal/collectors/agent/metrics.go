package agent

import (
	"io"

	"cma/node/internal/collectors/metrics"
)

// MetricSample 单次采样的指标点（与 proto/node.proto MetricPoint.metric 口径一致）。
type MetricSample = metrics.MetricSample

// 指标名称常量（对齐 V1__init.sql 与 node.proto）。
const (
	MetricCPU       = metrics.MetricCPU
	MetricMem       = metrics.MetricMem
	MetricDiskIOPSR = metrics.MetricDiskIOPSR
	MetricDiskIOPSW = metrics.MetricDiskIOPSW
	MetricDiskBPSR  = metrics.MetricDiskBPSR
	MetricDiskBPSW  = metrics.MetricDiskBPSW
	MetricDiskUsed  = metrics.MetricDiskUsed
	MetricNetRX     = metrics.MetricNetRX
	MetricNetTX     = metrics.MetricNetTX
)

// CPUStat /proc/stat 第一行汇总数据。
type CPUStat = metrics.CPUStat

// DiskStat /proc/diskstats 汇总读写计数（扇区按 512 字节计）。
type DiskStat = metrics.DiskStat

// NetStat /proc/net/dev 汇总收发字节数（排除 lo）。
type NetStat = metrics.NetStat

// ParseProcStat 解析 /proc/stat 中的总 cpu 行。
func ParseProcStat(r io.Reader) (CPUStat, error) { return metrics.ParseProcStat(r) }

// CPUPercent 计算两次 /proc/stat 采样间的 CPU 使用率（0~100）。
func CPUPercent(prev, curr CPUStat) float64 { return metrics.CPUPercent(prev, curr) }

// ParseProcMeminfo 解析 /proc/meminfo 计算内存使用率（0~100）。
func ParseProcMeminfo(r io.Reader) (usedPercent float64, totalKB, availableKB uint64, err error) {
	return metrics.ParseProcMeminfo(r)
}

// ParseProcDiskstats 解析 /proc/diskstats，跳过分区与虚拟回环/ram 设备。
func ParseProcDiskstats(r io.Reader) (DiskStat, error) { return metrics.ParseProcDiskstats(r) }

// ParseProcNetDev 解析 /proc/net/dev 汇总非 lo 网卡收发字节。
func ParseProcNetDev(r io.Reader) (NetStat, error) { return metrics.ParseProcNetDev(r) }

// MetricSampler 维护上次采样基线，计算 10 秒间隔速率指标。
type MetricSampler = metrics.MetricSampler
