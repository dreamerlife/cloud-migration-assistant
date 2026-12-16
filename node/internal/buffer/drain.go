package buffer

import (
	"context"
	"fmt"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// Sender 发送一条已分配序号的上报消息；session.Session 满足该接口。
type Sender interface {
	Send(seq uint64, body *nodev1.NodeMessage) error
}

// Drain 按序号顺序把队列中的消息发给控制台，返回本次发出的条数。
//
// 行为约定：
//   - 发送前先丢弃超过保留时长的消息；
//   - 每批最多 MaxInFlight 条，发出后等待控制台确认到该批最后一条；
//   - 等待超时（默认 30 秒）不视为失败，回到外层重新读取队列重发——
//     控制台按 (node_id, seq) 幂等入账，重发不会产生重复数据；
//   - 发送失败（连接已断开）立即返回，由调用方在下次握手成功后再次调用。
func (q *Queue) Drain(ctx context.Context, sender Sender) (int, error) {
	if sender == nil {
		return 0, fmt.Errorf("buffer: sender is required")
	}
	if _, err := q.PurgeExpired(); err != nil {
		return 0, err
	}
	sent := 0
	for {
		if err := ctx.Err(); err != nil {
			return sent, err
		}
		records, err := q.Pending(q.opts.MaxInFlight)
		if err != nil {
			return sent, err
		}
		if len(records) == 0 {
			return sent, nil
		}
		target := records[len(records)-1].Seq
		for _, record := range records {
			if err := sender.Send(record.Seq, record.Body); err != nil {
				return sent, err
			}
			sent++
		}
		if err := q.waitAcked(ctx, target); err != nil {
			return sent, err
		}
	}
}

// waitAcked 等待序号不大于 target 的消息全部被确认删除。
// 超时返回 nil，由调用方重新读取队列决定是否重发。
func (q *Queue) waitAcked(ctx context.Context, target uint64) error {
	deadline := time.NewTimer(q.opts.AckTimeout)
	defer deadline.Stop()
	ticker := time.NewTicker(q.opts.AckPollInterval)
	defer ticker.Stop()
	for {
		pending, err := q.hasPendingUpTo(target)
		if err != nil {
			return err
		}
		if !pending {
			return nil
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-deadline.C:
			return nil
		case <-ticker.C:
		}
	}
}

func (q *Queue) hasPendingUpTo(target uint64) (bool, error) {
	var exists int
	if err := q.db.QueryRow(`SELECT EXISTS (SELECT 1 FROM upload_queue WHERE seq <= ?)`, int64(target)).
		Scan(&exists); err != nil {
		return false, fmt.Errorf("buffer: check acknowledged: %w", err)
	}
	return exists == 1, nil
}
