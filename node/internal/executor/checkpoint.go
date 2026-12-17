package executor

import (
	"sync"
	"time"
)

// Checkpoint 任务检查点：记录已成功完成并已入队上报的主机，用于任务中断后续跑，
// 避免重复采集已成功主机（T2-06、PRD D-08）。
type Checkpoint struct {
	TaskID    string    `json:"task_id"`
	Completed []string  `json:"completed"`
	UpdatedAt time.Time `json:"updated_at"`
}

// CheckpointStore 检查点持久化端口；buffer.Queue 通过 upload.db 的 task_checkpoint 表实现。
type CheckpointStore interface {
	LoadCheckpoint(taskID string) (Checkpoint, bool, error)
	SaveCheckpoint(checkpoint Checkpoint) error
	DeleteCheckpoint(taskID string) error
}

type checkpointTracker struct {
	store     CheckpointStore
	taskID    string
	mu        sync.Mutex
	completed []string
	seen      map[string]bool
	now       func() time.Time
	logf      func(format string, args ...any)
}

func newCheckpointTracker(store CheckpointStore, taskID string, completed []string,
	now func() time.Time, logf func(format string, args ...any)) *checkpointTracker {
	if store == nil || taskID == "" {
		return nil
	}
	tracker := &checkpointTracker{
		store: store, taskID: taskID, seen: map[string]bool{}, now: now, logf: logf,
	}
	for _, target := range completed {
		if !tracker.seen[target] {
			tracker.seen[target] = true
			tracker.completed = append(tracker.completed, target)
		}
	}
	return tracker
}

// markCompleted 在主机结果已入队后记录检查点；失败主机不记录，续跑时会重新尝试。
func (c *checkpointTracker) markCompleted(target string) {
	if c == nil || c.store == nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.seen[target] {
		return
	}
	c.seen[target] = true
	c.completed = append(c.completed, target)
	cp := Checkpoint{TaskID: c.taskID, Completed: append([]string(nil), c.completed...), UpdatedAt: c.now()}
	if err := c.store.SaveCheckpoint(cp); err != nil && c.logf != nil {
		c.logf("executor: save checkpoint %s: %v", c.taskID, err)
	}
}

func (c *checkpointTracker) delete() {
	if c == nil || c.store == nil {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if err := c.store.DeleteCheckpoint(c.taskID); err != nil && c.logf != nil {
		c.logf("executor: delete checkpoint %s: %v", c.taskID, err)
	}
}

// RetryTask 构造只包含失败主机的重试任务（按首次失败顺序去重）；调用方可设置新 TaskID。
func RetryTask(task Task, previous Summary) Task {
	next := task
	seen := map[string]bool{}
	targets := make([]string, 0, len(previous.Failures))
	for _, failure := range previous.Failures {
		if failure.Target == "" || seen[failure.Target] {
			continue
		}
		seen[failure.Target] = true
		targets = append(targets, failure.Target)
	}
	next.Targets = targets
	return next
}

// FailedTargets 返回失败主机列表（按首次失败顺序去重）。
func (s Summary) FailedTargets() []string {
	return RetryTask(Task{}, s).Targets
}
