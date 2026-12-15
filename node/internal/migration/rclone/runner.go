package rclone

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os/exec"
	"strings"
	"time"
)

// CommandRunner 是外部进程执行的最小接口，便于在单元测试中注入假实现。
type CommandRunner interface {
	Run(ctx context.Context, name string, args ...string) (stdout, stderr []byte, err error)
}

// ExitError 表示外部命令以非零状态退出。
type ExitError struct {
	Code   int
	Stderr string
	Err    error
}

func (e *ExitError) Error() string {
	if e.Err != nil {
		return fmt.Sprintf("rclone: 退出码 %d: %v: %s", e.Code, e.Err, strings.TrimSpace(e.Stderr))
	}
	return fmt.Sprintf("rclone: 退出码 %d: %s", e.Code, strings.TrimSpace(e.Stderr))
}

func (e *ExitError) Unwrap() error { return e.Err }

// ExecCommandRunner 使用 os/exec 执行外部命令。
type ExecCommandRunner struct {
	// Env 非空时作为子进程环境变量（完全替换）；为空时继承当前环境。
	Env []string
}

// Run 执行命令并分别返回 stdout、stderr。
func (e ExecCommandRunner) Run(ctx context.Context, name string, args ...string) ([]byte, []byte, error) {
	cmd := exec.CommandContext(ctx, name, args...)
	if len(e.Env) > 0 {
		cmd.Env = e.Env
	}
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			return stdout.Bytes(), stderr.Bytes(), &ExitError{
				Code:   exitErr.ExitCode(),
				Stderr: stderr.String(),
				Err:    err,
			}
		}
		return stdout.Bytes(), stderr.Bytes(), err
	}
	return stdout.Bytes(), stderr.Bytes(), nil
}

// Result 是一次 rclone 命令执行结果。
type Result struct {
	Binary   string
	Args     []string
	Stdout   []byte
	Stderr   []byte
	ExitCode int
	Duration time.Duration
}

// CommandLine 返回可读的命令行（仅用于日志；不含凭据相关参数）。
func (r Result) CommandLine() string {
	return strings.Join(append([]string{r.Binary}, r.Args...), " ")
}

// Runner 封装 rclone 可执行文件调用。
type Runner struct {
	Binary string
	Cmd    CommandRunner
}

func (r *Runner) binary() string {
	if r != nil && r.Binary != "" {
		return r.Binary
	}
	return "rclone"
}

func (r *Runner) executor() CommandRunner {
	if r != nil && r.Cmd != nil {
		return r.Cmd
	}
	return ExecCommandRunner{}
}

// BuildArgs 校验选项并生成 rclone 参数。
func (r *Runner) BuildArgs(op Operation, src, dst string, opts Options) ([]string, error) {
	if op != "" {
		opts.Operation = op
	}
	return opts.Args(src, dst)
}

// RunArgs 执行任意 rclone 参数并记录结果。
func (r *Runner) RunArgs(ctx context.Context, args ...string) (Result, error) {
	res := Result{Binary: r.binary(), Args: append([]string(nil), args...)}
	start := time.Now()
	stdout, stderr, err := r.executor().Run(ctx, res.Binary, args...)
	res.Duration = time.Since(start)
	res.Stdout = stdout
	res.Stderr = stderr
	var exitErr *ExitError
	if errors.As(err, &exitErr) {
		res.ExitCode = exitErr.Code
	} else if err != nil {
		res.ExitCode = -1
	}
	if err != nil {
		if exitErr != nil {
			return res, exitErr
		}
		return res, fmt.Errorf("rclone: 执行失败: %w", err)
	}
	return res, nil
}

// Copy 按选项执行 copy/sync/move。
func (r *Runner) Copy(ctx context.Context, op Operation, src, dst string, opts Options) (Result, error) {
	args, err := r.BuildArgs(op, src, dst, opts)
	if err != nil {
		return Result{Binary: r.binary()}, err
	}
	return r.RunArgs(ctx, args...)
}

// RunWithProgress 执行 rclone 并解析 --use-json-log 日志中的进度与错误。
func (r *Runner) RunWithProgress(ctx context.Context, op Operation, src, dst string, opts Options) (Result, *ProgressTracker, error) {
	args, err := r.BuildArgs(op, src, dst, opts)
	if err != nil {
		return Result{Binary: r.binary()}, nil, err
	}
	res, err := r.RunArgs(ctx, args...)
	tracker := NewProgressTracker()
	_ = tracker.FeedBytes(res.Stderr)
	res.Stdout = []byte(FormatStats(tracker.Latest))
	return res, tracker, err
}
