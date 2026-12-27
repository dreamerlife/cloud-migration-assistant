//go:build windows

package agent

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"os/exec"
	"strings"
	"time"
	"unicode/utf16"

	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

// localWhitelistOS 本机 Agent 配置采集使用的白名单操作系统口径。
const localWhitelistOS = "windows"

// 系统作业对整个进程树限速，允许 PowerShell 在预算内冷启动和执行 CIM 查询。
// 批量采集在滚动窗口 CPU 节流下会被拉长，为其设置更长的超时预算（默认每 5 分钟一轮）。
const (
	localCommandTimeout = 90 * time.Second
	localBatchTimeout   = 4 * time.Minute
)

// runWindowsCommand 启动 PowerShell 子进程并等待完成；命中 CPU Governor 时按滚动窗口暂停/恢复。
func runWindowsCommand(ctx context.Context, cmd *exec.Cmd) error {
	if agentCPUGovernor != nil {
		return agentCPUGovernor.runCommand(ctx, cmd)
	}
	return cmd.Run()
}

// runLocalCommand 以 PowerShell -EncodedCommand 在本机执行已通过 windows 白名单校验的只读命令。
// 不经过 cmd/shell，命令文本按 UTF-16LE 编码后作为参数传递；输出受 limitedBuffer 上限保护。
func runLocalCommand(ctx context.Context, command string, sudo bool, stdout, stderr *limitedBuffer) (executor.CommandResult, error) {
	if sudo {
		return executor.CommandResult{}, errors.New("agent: sudo is not supported on windows")
	}
	script := "[Console]::OutputEncoding=New-Object System.Text.UTF8Encoding($false);" + command
	cmd := exec.CommandContext(ctx, "powershell.exe",
		"-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
		"-EncodedCommand", encodePowerShellCommand(script))
	cmd.Stdout = stdout
	cmd.Stderr = stderr
	err := runWindowsCommand(ctx, cmd)
	res := executor.CommandResult{Stdout: stdout.buf.Bytes(), Stderr: stderr.buf.Bytes()}
	if stdout.overflow || stderr.overflow {
		return executor.CommandResult{ExitCode: 1, Stderr: []byte("output exceeds limit")}, nil
	}
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			res.ExitCode = exitErr.ExitCode()
			return res, nil
		}
		var execErr *exec.Error
		if errors.As(err, &execErr) {
			res.ExitCode = 127
			if len(res.Stderr) == 0 {
				res.Stderr = []byte("not found")
			}
			return res, nil
		}
		return res, err
	}
	return res, nil
}

// RunBatch 实现 executor.BatchCommandRunner：逐条按 windows 白名单精确校验后，
// 把一轮配置采集的多条只读命令合并进少量 PowerShell 进程（每条命令输出独立成帧，语义与逐条执行一致）。
func (r LocalCommandRunner) RunBatch(ctx context.Context, commands []string) (map[string]executor.CommandResult, error) {
	if len(commands) == 0 {
		return map[string]executor.CommandResult{}, nil
	}
	for _, command := range commands {
		if strings.TrimSpace(command) == "" {
			return nil, errors.New("agent: empty command")
		}
		if err := whitelist.Check(localWhitelistOS, command, false); err != nil {
			return nil, err
		}
	}
	timeout := r.BatchTimeout
	if timeout <= 0 {
		timeout = localBatchTimeout
	}
	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	results := make(map[string]executor.CommandResult, len(commands))
	for _, chunk := range chunkBatchCommands(commands, maxBatchScriptChars) {
		parsed, err := runPowerShellBatch(runCtx, chunk)
		if err != nil {
			return nil, err
		}
		for i, command := range chunk {
			results[command] = parsed[i]
		}
	}
	return results, nil
}

func runPowerShellBatch(ctx context.Context, commands []string) ([]executor.CommandResult, error) {
	script := buildPowerShellBatchScript(commands)
	stdout := &limitedBuffer{limit: maxCommandOutputBytes}
	stderr := &limitedBuffer{limit: maxCommandOutputBytes}
	cmd := exec.CommandContext(ctx, "powershell.exe",
		"-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
		"-EncodedCommand", encodePowerShellCommand(script))
	cmd.Stdout = stdout
	cmd.Stderr = stderr
	err := runWindowsCommand(ctx, cmd)
	if stdout.overflow || stderr.overflow {
		return nil, errors.New("agent: batch config output exceeds limit")
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if err != nil {
		var exitErr *exec.ExitError
		var execErr *exec.Error
		if !errors.As(err, &exitErr) && !errors.As(err, &execErr) {
			return nil, fmt.Errorf("agent: batch powershell: %w", err)
		}
	}
	parsed, frames := parsePowerShellBatchOutput(stdout.buf.Bytes(), len(commands))
	// 外层 PowerShell 未正常完成且没有任何有效帧时，交由调用方回退逐条执行。
	if frames == 0 {
		return nil, fmt.Errorf("agent: batch powershell produced no output: %s", strings.TrimSpace(string(stderr.buf.Bytes())))
	}
	return parsed, nil
}

// encodePowerShellCommand 把 PowerShell 文本编码为 -EncodedCommand 要求的 UTF-16LE Base64。
func encodePowerShellCommand(command string) string {
	units := utf16.Encode([]rune(command))
	buf := make([]byte, len(units)*2)
	for i, u := range units {
		buf[2*i] = byte(u)
		buf[2*i+1] = byte(u >> 8)
	}
	return base64.StdEncoding.EncodeToString(buf)
}
