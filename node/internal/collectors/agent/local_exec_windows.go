//go:build windows

package agent

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"syscall"
	"time"
	"unicode/utf16"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"

	wc "cma/node/internal/collectors/windows"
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
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NO_WINDOW}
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
	// 先读原生数据。整轮使用同一个截止时间，未完成项显式失败，避免再次逐条冷启动。
	var pending []string
	for _, cmd := range commands {
		results[cmd] = executor.CommandResult{ExitCode: 1}
		if runCtx.Err() != nil {
			continue
		}
		var data []byte
		var err error
		switch cmd {
		case wc.CmdOS, wc.CmdComputerSystem:
			data, err = nativeSystemInfo(cmd)
		case wc.CmdProcess:
			data, err = nativeProcesses(runCtx)
		case wc.CmdTCP, wc.CmdUDP:
			data, err = nativeSockets(runCtx, cmd == wc.CmdTCP)
		default:
			pending = append(pending, cmd)
			continue
		}
		if err != nil {
			pending = append(pending, cmd)
			continue
		}
		results[cmd] = executor.CommandResult{Stdout: data}
	}
	for _, chunk := range chunkBatchCommands(pending, maxBatchScriptChars) {
		if runCtx.Err() != nil {
			break
		}
		parsed, err := runPowerShellBatch(runCtx, chunk)
		for i, result := range parsed {
			results[chunk[i]] = result
		}
		if err != nil && ctx.Err() == nil {
			log.Printf("agent: Windows configuration batch incomplete: %v", err)
		}
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	return results, nil
}

// nativeSystemInfo 复用 Windows 采集器的系统信息字段合同。只读当前主机，失败时交回 CIM。
func nativeSystemInfo(command string) ([]byte, error) {
	name, err := os.Hostname()
	if err != nil {
		return nil, err
	}
	switch command {
	case wc.CmdOS:
		if runtime.GOARCH != "amd64" {
			return nil, errors.New("unsupported system architecture")
		}
		key, err := registry.OpenKey(registry.LOCAL_MACHINE, "SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", registry.QUERY_VALUE)
		if err != nil {
			return nil, err
		}
		defer func() { _ = key.Close() }()
		caption, _, err := key.GetStringValue("ProductName")
		if err != nil {
			return nil, err
		}
		if strings.TrimSpace(caption) == "" {
			return nil, errors.New("empty Windows product name")
		}
		v := windows.RtlGetVersion()
		return json.Marshal(map[string]string{
			"Caption": caption, "CSName": name, "OSArchitecture": "64-bit",
			"Version":     fmt.Sprintf("%d.%d.%d", v.MajorVersion, v.MinorVersion, v.BuildNumber),
			"BuildNumber": fmt.Sprint(v.BuildNumber),
		})
	case wc.CmdComputerSystem:
		mem, err := readWinMemoryStatus()
		if err != nil {
			return nil, err
		}
		count := windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS)
		if count == 0 {
			return nil, errors.New("no active processors")
		}
		return json.Marshal(map[string]any{"Name": name, "TotalPhysicalMemory": mem.TotalPhys, "NumberOfLogicalProcessors": count})
	default:
		return nil, errors.New("unsupported system query")
	}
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
	// 超时或输出截断时，已收到结束标记的完整帧仍然有效。
	parsed, frames := parsePowerShellBatchOutput(stdout.buf.Bytes(), len(commands))
	if ctx.Err() != nil {
		return parsed, ctx.Err()
	}
	if stdout.overflow || stderr.overflow {
		return parsed, errors.New("agent: batch config output exceeds limit")
	}
	if err != nil {
		return parsed, fmt.Errorf("agent: batch powershell: %w", err)
	}
	if frames != len(commands) {
		return parsed, fmt.Errorf("agent: batch powershell returned %d/%d frames", frames, len(commands))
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
