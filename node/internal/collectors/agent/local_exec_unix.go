//go:build linux || darwin

package agent

import (
	"context"
	"errors"
	"os/exec"
	"time"

	"cma/node/internal/executor"
)

// localWhitelistOS 本机 Agent 配置采集使用的白名单操作系统口径（Linux 规则，darwin 测试环境沿用）。
const localWhitelistOS = "linux"
const localCommandTimeout = 15 * time.Second

// runLocalCommand 以 argv 直接执行已通过白名单校验的只读命令（不经过 shell）。
// sudo 仅允许按 linux sudo 白名单放行的四条命令（已在 Run 中校验）。
func runLocalCommand(ctx context.Context, command string, sudo bool, stdout, stderr *limitedBuffer) (executor.CommandResult, error) {
	argv, err := SplitCommand(command)
	if err != nil {
		return executor.CommandResult{}, err
	}
	if len(argv) == 0 {
		return executor.CommandResult{}, errors.New("agent: empty command")
	}
	bin := argv[0]
	args := argv[1:]
	if sudo {
		bin = "sudo"
		args = append([]string{"-n", argv[0]}, argv[1:]...)
	}
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Stdout = stdout
	cmd.Stderr = stderr
	err = cmd.Run()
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
		// 命令不存在时按 shell 语义返回 127，交由采集器记为 gap 而不是中止整次采集。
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

// RunBatch 实现 executor.BatchCommandRunner：非 Windows 平台逐条执行（命令量小且无 PowerShell 冷启动开销）。
func (r LocalCommandRunner) RunBatch(ctx context.Context, commands []string) (map[string]executor.CommandResult, error) {
	results := make(map[string]executor.CommandResult, len(commands))
	for _, command := range commands {
		res, err := r.Run(ctx, command, false)
		if err != nil {
			return nil, err
		}
		results[command] = res
	}
	return results, nil
}
