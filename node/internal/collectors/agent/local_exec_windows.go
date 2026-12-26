//go:build windows

package agent

import (
	"context"
	"encoding/base64"
	"errors"
	"os/exec"
	"time"
	"unicode/utf16"

	"cma/node/internal/executor"
)

// localWhitelistOS 本机 Agent 配置采集使用的白名单操作系统口径。
const localWhitelistOS = "windows"

// 系统作业对整个进程树限速，允许 PowerShell 在预算内冷启动和执行 CIM 查询。
const localCommandTimeout = 90 * time.Second

// runLocalCommand 以 PowerShell -EncodedCommand 在本机执行已通过 windows 白名单校验的只读命令。
// 不经过 cmd/shell，命令文本按 UTF-16LE 编码后作为参数传递；输出受 limitedBuffer 上限保护。
func runLocalCommand(ctx context.Context, command string, sudo bool, stdout, stderr *limitedBuffer) (executor.CommandResult, error) {
	if sudo {
		return executor.CommandResult{}, errors.New("agent: sudo is not supported on windows")
	}
	cmd := exec.CommandContext(ctx, "powershell.exe",
		"-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
		"-EncodedCommand", encodePowerShellCommand("[Console]::OutputEncoding=New-Object System.Text.UTF8Encoding($false);"+command))
	cmd.Stdout = stdout
	cmd.Stderr = stderr
	err := cmd.Run()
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
