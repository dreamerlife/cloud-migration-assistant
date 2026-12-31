package agent

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"runtime"
	"strings"
	"time"

	"cma/node/internal/collectors/linux"
	"cma/node/internal/collectors/windows"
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
// Linux 按 linux 白名单经 argv 直接执行（不经 shell）；Windows 校验白名单后优先使用原生接口，其余经 PowerShell 执行。
type LocalCommandRunner struct {
	Timeout time.Duration
	// BatchTimeout 批量执行一轮配置命令的超时（Windows；零值使用默认预算）。
	BatchTimeout time.Duration
}

// Run 先按当前平台白名单精确校验命令，再在本机执行。
func (r LocalCommandRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check(localWhitelistOS, command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	if strings.TrimSpace(command) == "" {
		return executor.CommandResult{}, errors.New("agent: empty command")
	}
	timeout := r.Timeout
	if timeout <= 0 {
		timeout = localCommandTimeout
	}
	runCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	stdout := &limitedBuffer{limit: maxCommandOutputBytes}
	stderr := &limitedBuffer{limit: maxCommandOutputBytes}
	return runLocalCommand(runCtx, command, sudo, stdout, stderr)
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
// Linux 复用 linux 采集器；Windows 复用 windows 采集器（与 WinRM 采集字段一致），原生采集与 PowerShell 共用只读白名单。
func (collector *Collector) CollectHostPayload(ctx context.Context, host string, now time.Time, runner executor.CommandRunner) ([]byte, error) {
	nowFn := func() time.Time { return now }
	var c executor.Collector
	if runtime.GOOS == "windows" {
		c = windows.New(windows.Options{Source: "agent", Now: nowFn, UDPRemoteMissing: !collector.udpObserved.Swap(false)})
	} else {
		c = linux.New(linux.Options{Source: "agent", Now: nowFn})
	}
	res, err := c.Collect(ctx, executor.Request{Target: host}, nil, runner)
	if err != nil {
		return nil, err
	}
	if len(res.Hosts) == 0 {
		return nil, errors.New("agent: empty host payload")
	}
	return res.Hosts[0].PayloadJSON, nil
}
