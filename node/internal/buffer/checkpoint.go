package buffer

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"

	"cma/node/internal/executor"
)

// SaveCheckpoint 持久化任务检查点到 upload.db 的 task_checkpoint 表（T2-06）。
// 节点重启后按 task_id 读取检查点，跳过已成功主机实现中断续跑。
func (q *Queue) SaveCheckpoint(checkpoint executor.Checkpoint) error {
	if checkpoint.TaskID == "" {
		return errors.New("buffer: checkpoint task_id is required")
	}
	if checkpoint.UpdatedAt.IsZero() {
		checkpoint.UpdatedAt = q.opts.Now()
	}
	payload, err := json.Marshal(checkpoint)
	if err != nil {
		return fmt.Errorf("buffer: encode checkpoint: %w", err)
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	if _, err := q.db.Exec(`INSERT INTO task_checkpoint (task_id, payload, updated_at) VALUES (?, ?, ?)
		ON CONFLICT(task_id) DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at`,
		checkpoint.TaskID, payload, checkpoint.UpdatedAt.Unix()); err != nil {
		return fmt.Errorf("buffer: save checkpoint: %w", err)
	}
	return nil
}

// LoadCheckpoint 读取任务检查点；不存在返回 found=false。
func (q *Queue) LoadCheckpoint(taskID string) (executor.Checkpoint, bool, error) {
	if taskID == "" {
		return executor.Checkpoint{}, false, nil
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	var payload []byte
	err := q.db.QueryRow(`SELECT payload FROM task_checkpoint WHERE task_id = ?`, taskID).Scan(&payload)
	if errors.Is(err, sql.ErrNoRows) {
		return executor.Checkpoint{}, false, nil
	}
	if err != nil {
		return executor.Checkpoint{}, false, fmt.Errorf("buffer: load checkpoint: %w", err)
	}
	var checkpoint executor.Checkpoint
	if err := json.Unmarshal(payload, &checkpoint); err != nil {
		return executor.Checkpoint{}, false, fmt.Errorf("buffer: decode checkpoint: %w", err)
	}
	return checkpoint, true, nil
}

// DeleteCheckpoint 删除任务检查点（任务完成/失败后清理）。
func (q *Queue) DeleteCheckpoint(taskID string) error {
	if taskID == "" {
		return nil
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	if _, err := q.db.Exec(`DELETE FROM task_checkpoint WHERE task_id = ?`, taskID); err != nil {
		return fmt.Errorf("buffer: delete checkpoint: %w", err)
	}
	return nil
}
