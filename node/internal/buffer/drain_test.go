package buffer

import (
	"context"
	"errors"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// fakeSender 记录发送顺序，可选在发送时确认、发送失败或拒绝确认。
type fakeSender struct {
	queue   *Queue
	sent    []uint64
	bodies  []string
	ack     bool
	failAt  int // 第几次发送（从 1 起）返回错误，0 表示不失败
	failErr error
}

func (f *fakeSender) Send(seq uint64, body *nodev1.NodeMessage) error {
	f.sent = append(f.sent, seq)
	f.bodies = append(f.bodies, body.GetTaskEvent().GetTaskId())
	if f.failAt > 0 && len(f.sent) == f.failAt {
		return f.failErr
	}
	if f.ack && f.queue != nil {
		if _, err := f.queue.Ack(seq); err != nil {
			return err
		}
	}
	return nil
}

func TestDrainSendsInOrderAndEmptiesQueue(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{MaxInFlight: 2})
	for _, id := range []string{"a", "b", "c", "d", "e"} {
		if _, err := queue.Enqueue(taskEvent(id)); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}
	sender := &fakeSender{queue: queue, ack: true}

	sent, err := queue.Drain(context.Background(), sender)
	if err != nil {
		t.Fatalf("Drain: %v", err)
	}
	if sent != 5 {
		t.Fatalf("sent = %d, want 5", sent)
	}
	for i, seq := range sender.sent {
		if seq != uint64(i+1) {
			t.Fatalf("发送顺序错误：%v", sender.sent)
		}
	}
	if got := sender.bodies; got[0] != "a" || got[4] != "e" {
		t.Fatalf("消息内容顺序错误：%v", got)
	}
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 0 {
		t.Fatalf("确认后队列应清空，实际 %d 条", len(records))
	}
}

func TestDrainOnEmptyQueue(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	sent, err := queue.Drain(context.Background(), &fakeSender{queue: queue, ack: true})
	if err != nil || sent != 0 {
		t.Fatalf("Drain = (%d, %v)", sent, err)
	}
}

func TestDrainStopsOnSendError(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{MaxInFlight: 5})
	for i := 0; i < 3; i++ {
		if _, err := queue.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}
	sender := &fakeSender{queue: queue, ack: true, failAt: 2, failErr: errors.New("session is not connected")}

	sent, err := queue.Drain(context.Background(), sender)
	if !errors.Is(err, sender.failErr) {
		t.Fatalf("err = %v, want %v", err, sender.failErr)
	}
	if sent != 1 {
		t.Fatalf("sent = %d, want 1", sent)
	}
	// 第一条已确认删除，后两条留给下次握手后续传。
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 2 || records[0].Seq != 2 {
		t.Fatalf("剩余 %+v", records)
	}
}

func TestDrainResendsWhenAckTimesOut(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{
		MaxInFlight:     2,
		AckTimeout:      20 * time.Millisecond,
		AckPollInterval: 5 * time.Millisecond,
	})
	for i := 0; i < 2; i++ {
		if _, err := queue.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}
	sender := &fakeSender{} // 控制台不确认

	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancel()
	sent, err := queue.Drain(ctx, sender)
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("err = %v, want context.DeadlineExceeded", err)
	}
	if sent < 4 {
		t.Fatalf("超时后应重发，sent = %d", sent)
	}
	// 重发不会丢消息：队列内容原样保留，等待下次握手。
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("未确认的消息必须保留，实际 %d 条", len(records))
	}
}

func TestDrainRequiresSender(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	if _, err := queue.Drain(context.Background(), nil); err == nil {
		t.Fatal("sender 为空应报错")
	}
}

func TestDrainPurgesExpiredBeforeSending(t *testing.T) {
	now := time.Date(2026, 12, 16, 0, 0, 0, 0, time.UTC)
	queue := openQueue(t, t.TempDir(), Options{Now: func() time.Time { return now }})
	if _, err := queue.Enqueue(taskEvent("old")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	now = now.Add(8 * 24 * time.Hour)
	if _, err := queue.Enqueue(taskEvent("fresh")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	sender := &fakeSender{queue: queue, ack: true}

	sent, err := queue.Drain(context.Background(), sender)
	if err != nil {
		t.Fatalf("Drain: %v", err)
	}
	if sent != 1 || sender.bodies[0] != "fresh" {
		t.Fatalf("过期消息不应发送：sent=%d bodies=%v", sent, sender.bodies)
	}
}

// TestOffline24HoursThenResumeDeliversEverything 覆盖 T1-10 完成标准：
// 断网 24 小时期间缓存的消息，恢复后按序号完整、不重复地送达。
func TestOffline24HoursThenResumeDeliversEverything(t *testing.T) {
	dir := t.TempDir()
	start := time.Date(2026, 12, 16, 0, 0, 0, 0, time.UTC)
	now := start
	const total = 48 // 每 30 分钟一条，覆盖 24 小时

	offline := openQueue(t, dir, Options{Now: func() time.Time { return now }})
	for i := 0; i < total; i++ {
		if _, err := offline.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
		now = now.Add(30 * time.Minute)
	}
	if err := offline.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	// 节点重启后恢复连接：24 小时内的消息都在 7 天保留期内，一条都不能丢。
	resumed := openQueue(t, dir, Options{Now: func() time.Time { return now }})
	dropped, err := resumed.PurgeExpired()
	if err != nil {
		t.Fatalf("PurgeExpired: %v", err)
	}
	if dropped != 0 {
		t.Fatalf("24 小时内的消息不应被丢弃，实际丢弃 %d 条", dropped)
	}

	sender := &fakeSender{queue: resumed, ack: true}
	sent, err := resumed.Drain(context.Background(), sender)
	if err != nil {
		t.Fatalf("Drain: %v", err)
	}
	if sent != total {
		t.Fatalf("sent = %d, want %d", sent, total)
	}
	for i, seq := range sender.sent {
		if seq != uint64(i+1) {
			t.Fatalf("第 %d 条序号 = %d，顺序或内容不完整", i, seq)
		}
	}
	stats, err := resumed.Stats()
	if err != nil {
		t.Fatalf("Stats: %v", err)
	}
	if stats.Pending != 0 || stats.LastSeq != total || stats.DroppedTotal != 0 {
		t.Fatalf("stats = %+v", stats)
	}
}
