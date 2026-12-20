package agent

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os/exec"
	"strings"
	"time"

	"cma/node/internal/collectors/linux"
	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

// maxCommandOutputBytes 单条配置采集命令输出上限（防止大输出撑破 Agent 100 MB 内存红线）。
const maxCommandOutputBytes = 4 << 20

// limitedBuffer 有界输出缓冲：超过上限后丢弃后续数据并标记 overflow。
type limitedBuffer struct {
	buf      bytes.Buffer
	limit    int
	overflow bool
}

func (b *limitedBuffer) Write(p []byte) (int, error) {
	if b.limit <= 0 {
		b.limit = maxCommandOutputBytes
	}
	if b.buf.Len() >= b.limit {
		b.overflow = true
		return len(p), nil
	}
	remain := b.limit - b.buf.Len()
	if len(p) > remain {
		b.buf.Write(p[:remain])
		b.overflow = true
		return len(p), nil
	}
	b.buf.Write(p)
	return len(p), nil
}

// LocalCommandRunner 在 Agent 所在主机本机执行白名单只读命令，
// 与无代理采集复用同一白名单与 payload 解析器（PRD 3.2.1 全部配置项）。
type LocalCommandRunner struct {
	Timeout time.Duration
}

// Run 先按 Linux 白名单精确校验命令，再在本机执行（不经过 shell）。
func (r LocalCommandRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check("linux", command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	argv, err := SplitCommand(command)
	if err != nil {
		return executor.CommandResult{}, err
	}
	if len(argv) == 0 {
		return executor.CommandResult{}, errors.New("agent: empty command")
	}
	timeout := r.Timeout
	if timeout <= 0 {
		timeout = 15 * time.Second
	}
	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	bin := argv[0]
	args := argv[1:]
	if sudo {
		bin = "sudo"
		args = append([]string{"-n", argv[0]}, argv[1:]...)
	}
	cmd := exec.CommandContext(runCtx, bin, args...)
	stdout := &limitedBuffer{limit: maxCommandOutputBytes}
	stderr := &limitedBuffer{limit: maxCommandOutputBytes}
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

// SplitCommand 按空白切分命令，支持单引号与双引号包裹的参数（不含转义与 shell 展开）。
func SplitCommand(command string) ([]string, error) {
	var args []string
	var cur strings.Builder
	inToken := false
	var quote rune
	for _, r := range command {
		switch {
		case quote != 0:
			if r == quote {
				quote = 0
				continue
			}
			cur.WriteRune(r)
			inToken = true
		case r == '\'' || r == '"':
			quote = r
			inToken = true
		case r == ' ' || r == '\t' || r == '\n':
			if inToken {
				args = append(args, cur.String())
				cur.Reset()
				inToken = false
			}
		default:
			cur.WriteRune(r)
			inToken = true
		}
	}
	if quote != 0 {
		return nil, fmt.Errorf("agent: unclosed quote in command %q", command)
	}
	if inToken {
		args = append(args, cur.String())
	}
	return args, nil
}

// CollectHostPayload 采集本机 PRD 3.2.1 配置项，输出与无代理采集一致的 payload_json（source=agent）。
func CollectHostPayload(ctx context.Context, host string, now time.Time, runner executor.CommandRunner) ([]byte, error) {
	c := linux.New(linux.Options{
		Source: "agent",
		Now:    func() time.Time { return now },
	})
	res, err := c.Collect(ctx, executor.Request{Target: host}, nil, runner)
	if err != nil {
		return nil, err
	}
	if len(res.Hosts) == 0 {
		return nil, errors.New("agent: empty host payload")
	}
	return res.Hosts[0].PayloadJSON, nil
}
