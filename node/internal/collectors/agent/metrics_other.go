//go:build !linux && !darwin

package agent

// DiskUsagePercent 当前平台不支持 statfs，返回 -1 表示不可用。
func DiskUsagePercent(string) float64 { return -1 }
