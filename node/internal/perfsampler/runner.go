package perfsampler

import (
	"context"
	"errors"
	"time"

	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/whitelist"
)

// auditedRunner 采样轮次的受控命令执行器：逐条精确校验白名单并生成关联任务/采样作业的审计条目。
type auditedRunner struct {
	session    executor.Session
	host       string
	operator   string
	taskID     string
	samplingID string
	now        func() time.Time
	entries    []*nodev1.AuditEntry
}

func (r *auditedRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check(r.session.OS(), command, sudo); err != nil {
		r.add(command, executor.AuditResultDenied)
		return executor.CommandResult{}, err
	}
	result, err := r.session.Exec(ctx, command, sudo)
	switch {
	case err == nil && result.ExitCode == 0:
		r.add(command, executor.AuditResultOK)
	case errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded):
		r.add(command, executor.AuditResultTimeout)
	default:
		r.add(command, executor.AuditResultError)
	}
	return result, err
}

func (r *auditedRunner) add(command, result string) {
	ts := time.Now().Unix()
	if r.now != nil {
		ts = r.now().Unix()
	}
	r.entries = append(r.entries, &nodev1.AuditEntry{
		Host:       r.host,
		Command:    command,
		Operator:   r.operator,
		Ts:         ts,
		Result:     result,
		TaskId:     r.taskID,
		SamplingId: r.samplingID,
	})
}
