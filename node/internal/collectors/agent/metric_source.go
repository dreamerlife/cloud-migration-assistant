package agent

import "time"

// PlatformMetricSampler 是各平台 10 秒性能采样的统一入口。
// Linux/darwin 从 /proc 读取原始计数；Windows 通过 Win32 计数器取值。
// 首轮只返回可获取的瞬时值（mem、disk_used），差分指标自第二轮起返回。
type PlatformMetricSampler interface {
	Sample(now time.Time, diskPath string) ([]MetricSample, error)
}

// NewPlatformMetricSampler 创建当前平台的性能采样器。
// procNetDir 仅在 Linux/darwin 用于定位 /proc/net；Windows 忽略该参数。
func NewPlatformMetricSampler(procNetDir string) PlatformMetricSampler {
	return newPlatformMetricSampler(procNetDir)
}
