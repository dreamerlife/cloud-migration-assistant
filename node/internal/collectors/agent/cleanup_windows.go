//go:build windows

package agent

import (
	"fmt"
	"os/exec"
	"syscall"
)

const (
	// Windows CreateProcess 标志：隐藏窗口 + 允许脱离父进程的 CPU 硬限作业。
	createNoWindow         = 0x08000000
	createBreakawayFromJob = 0x01000000
)

// deferRemoveAgentFiles 在当前进程退出后由独立的隐藏 PowerShell 清理进程删除仍被占用的程序文件
// （正在运行的 EXE 无法在进程内删除）。清理进程等待当前 PID 退出后再删除，并仅在程序目录
// 不含其他文件时移除 .cma-agent 归属标记与目录；包含客户文件时保留标记，保证可直接重装。
func deferRemoveAgentFiles(dir string, names []string, parentPID int) error {
	if len(names) == 0 {
		return nil
	}
	script := buildWindowsCleanupScript(parentPID, dir, names)
	cmd := exec.Command("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
		"-WindowStyle", "Hidden", "-EncodedCommand", encodePowerShellCommand(script))
	// CREATE_NO_WINDOW 与 DETACHED_PROCESS 互斥，不能同时使用；使用 CREATE_BREAKAWAY_FROM_JOB
	// 使清理进程脱离 Agent 的 1% CPU Job Object，避免与卸载回执抢占作业 CPU 预算。
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: createNoWindow | createBreakawayFromJob}
	if err := cmd.Start(); err != nil {
		return fmt.Errorf("start agent cleanup helper: %w", err)
	}
	// 释放进程句柄但不等待：父进程退出后由子进程完成清理。
	go func() { _ = cmd.Wait() }()
	return nil
}
