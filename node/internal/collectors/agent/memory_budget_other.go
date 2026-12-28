//go:build !windows

package agent

// applyPlatformMemoryLimit 非 Windows 平台沿用 GOMEMLIMIT = 85% 总预算。
func applyPlatformMemoryLimit(limitMB int) (applied int64, previous int64) {
	return ApplyMemoryLimit(limitMB)
}
