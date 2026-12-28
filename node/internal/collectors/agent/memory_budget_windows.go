//go:build windows

package agent

// applyPlatformMemoryLimit Windows 平台 Agent 与 PowerShell 共享 100 MiB 预算，
// Agent 自身 Go 堆软限取总预算的 20%（20 MiB），为子进程工作集留出空间。
func applyPlatformMemoryLimit(limitMB int) (applied int64, previous int64) {
	return applyMemoryLimitBytes(WindowsAgentMemoryLimitBytes(limitMB))
}
