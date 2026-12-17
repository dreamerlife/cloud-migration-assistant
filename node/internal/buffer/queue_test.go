package buffer

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// taskEvent 构造一条合法的业务上报消息。
func taskEvent(taskID string) *nodev1.NodeMessage {
	return &nodev1.NodeMessage{Body: &nodev1.NodeMessage_TaskEvent{
		TaskEvent: &nodev1.TaskEvent{TaskId: taskID, Status: "running", Percent: 10},
	}}
}

func openQueue(t *testing.T, dir string, opts Options) *Queue {
	t.Helper()
	queue, err := Open(dir, opts)
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	t.Cleanup(func() { _ = queue.Close() })
	return queue
}

func TestEnqueueAssignsMonotonicSeq(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	for want := uint64(1); want <= 3; want++ {
		seq, err := queue.Enqueue(taskEvent("task"))
		if err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
		if seq != want {
			t.Fatalf("seq = %d, want %d", seq, want)
		}
	}
}

// OnEnqueue 在消息成功入队后回调（唤醒在线会话续传协程，T2-07）；校验失败不入队也不回调。
func TestEnqueueNotifiesAfterCommitOnly(t *testing.T) {
	var notified []uint64
	queue := openQueue(t, t.TempDir(), Options{OnEnqueue: func(seq uint64) {
		notified = append(notified, seq)
	}})

	if _, err := queue.Enqueue(taskEvent("task-a")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	if _, err := queue.Enqueue(&nodev1.NodeMessage{}); err == nil {
		t.Fatal("expected validation error for empty message")
	}
	if _, err := queue.Enqueue(taskEvent("task-b")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	if len(notified) != 2 || notified[0] != 1 || notified[1] != 2 {
		t.Fatalf("notified = %v, want [1 2]", notified)
	}
}

func TestSeqSurvivesReopenAndQueueDrain(t *testing.T) {
	dir := t.TempDir()
	first := openQueue(t, dir, Options{})
	for i := 0; i < 3; i++ {
		if _, err := first.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}
	if _, err := first.Ack(3); err != nil {
		t.Fatalf("Ack: %v", err)
	}
	if err := first.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	// 重启后队列已清空，但序号水位必须继续递增，否则控制台会按重复序号静默丢弃。
	second := openQueue(t, dir, Options{})
	if seq := second.Next(); seq != 4 {
		t.Fatalf("Next after reopen = %d, want 4", seq)
	}
	seq, err := second.Enqueue(taskEvent("after-restart"))
	if err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	if seq != 5 {
		t.Fatalf("seq after reopen = %d, want 5", seq)
	}
}

func TestNextDoesNotEnqueue(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	if seq := queue.Next(); seq != 1 {
		t.Fatalf("Next = %d, want 1", seq)
	}
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 0 {
		t.Fatalf("Next 不应写入队列，实际 %d 条", len(records))
	}
}

func TestPendingReturnsAscendingRecords(t *testing.T) {
	now := time.Date(2026, 12, 16, 0, 0, 0, 0, time.UTC)
	queue := openQueue(t, t.TempDir(), Options{Now: func() time.Time { return now }})

	for _, id := range []string{"a", "b", "c"} {
		if _, err := queue.Enqueue(taskEvent(id)); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
		now = now.Add(time.Minute)
	}

	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 3 {
		t.Fatalf("len = %d, want 3", len(records))
	}
	for i, record := range records {
		if record.Seq != uint64(i+1) {
			t.Fatalf("records[%d].Seq = %d, want %d", i, record.Seq, i+1)
		}
		if got := record.Body.GetTaskEvent().GetTaskId(); got != []string{"a", "b", "c"}[i] {
			t.Fatalf("records[%d] task = %q", i, got)
		}
		if !record.CreatedAt.Equal(time.Date(2026, 12, 16, 0, i, 0, 0, time.UTC)) {
			t.Fatalf("records[%d].CreatedAt = %s", i, record.CreatedAt)
		}
	}

	limited, err := queue.Pending(2)
	if err != nil {
		t.Fatalf("Pending(2): %v", err)
	}
	if len(limited) != 2 || limited[0].Seq != 1 || limited[1].Seq != 2 {
		t.Fatalf("limit 未生效：%+v", limited)
	}
}

func TestPendingDefaultsToMaxInFlight(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{MaxInFlight: 2})
	for i := 0; i < 5; i++ {
		if _, err := queue.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}

	records, err := queue.Pending(0)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("len = %d, want 2（默认取续传窗口）", len(records))
	}
}

func TestAckDeletesPrefix(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})
	for i := 0; i < 5; i++ {
		if _, err := queue.Enqueue(taskEvent("task")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
	}

	deleted, err := queue.Ack(3)
	if err != nil {
		t.Fatalf("Ack: %v", err)
	}
	if deleted != 3 {
		t.Fatalf("deleted = %d, want 3", deleted)
	}
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 2 || records[0].Seq != 4 {
		t.Fatalf("剩余 %+v", records)
	}

	// 重复确认与更小的序号都是幂等空操作。
	if deleted, err = queue.Ack(3); err != nil || deleted != 0 {
		t.Fatalf("重复 Ack = (%d, %v)", deleted, err)
	}
	if deleted, err = queue.Ack(0); err != nil || deleted != 0 {
		t.Fatalf("Ack(0) = (%d, %v)", deleted, err)
	}
}

func TestPurgeExpiredDropsAndCounts(t *testing.T) {
	now := time.Date(2026, 12, 16, 0, 0, 0, 0, time.UTC)
	var logs []string
	queue := openQueue(t, t.TempDir(), Options{
		Now:  func() time.Time { return now },
		Logf: func(format string, args ...any) { logs = append(logs, format) },
	})

	// 前两条入队于 8 天前，第三条入队于 1 天前。
	for i := 0; i < 2; i++ {
		if _, err := queue.Enqueue(taskEvent("old")); err != nil {
			t.Fatalf("Enqueue: %v", err)
		}
		now = now.Add(time.Hour)
	}
	now = now.Add(7 * 24 * time.Hour)
	if _, err := queue.Enqueue(taskEvent("fresh")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}

	dropped, err := queue.PurgeExpired()
	if err != nil {
		t.Fatalf("PurgeExpired: %v", err)
	}
	if dropped != 2 {
		t.Fatalf("dropped = %d, want 2", dropped)
	}
	if len(logs) != 1 {
		t.Fatalf("应记录一次丢弃日志，实际 %d 条", len(logs))
	}

	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 1 || records[0].Seq != 3 {
		t.Fatalf("剩余 %+v", records)
	}

	stats, err := queue.Stats()
	if err != nil {
		t.Fatalf("Stats: %v", err)
	}
	if stats.DroppedTotal != 2 || stats.Pending != 1 || stats.LastSeq != 3 {
		t.Fatalf("stats = %+v", stats)
	}

	// 再次清理没有可丢弃的消息，也不重复计数。
	if dropped, err = queue.PurgeExpired(); err != nil || dropped != 0 {
		t.Fatalf("再次 PurgeExpired = (%d, %v)", dropped, err)
	}
}

func TestStatsOnEmptyQueue(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	stats, err := queue.Stats()
	if err != nil {
		t.Fatalf("Stats: %v", err)
	}
	if stats.Pending != 0 || stats.LastSeq != 0 || stats.DroppedTotal != 0 {
		t.Fatalf("stats = %+v", stats)
	}
	if !stats.OldestAt.IsZero() || !stats.NewestAt.IsZero() {
		t.Fatalf("空队列不应有时间范围：%+v", stats)
	}
}

func TestEnqueueRejectsNonUploadMessages(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	cases := map[string]*nodev1.NodeMessage{
		"nil":       nil,
		"空消息":       {},
		"hello":     {Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{NodeId: "n"}}},
		"heartbeat": {Body: &nodev1.NodeMessage_Heartbeat{Heartbeat: &nodev1.Heartbeat{Ts: 1}}},
		"certRenew": {Body: &nodev1.NodeMessage_CertRenewRequest{CertRenewRequest: &nodev1.CertRenewRequest{CsrPem: "x"}}},
	}
	for name, body := range cases {
		if _, err := queue.Enqueue(body); err == nil {
			t.Fatalf("%s 应被拒绝", name)
		}
	}

	// 被拒绝的消息不消耗序号。
	seq, err := queue.Enqueue(taskEvent("task"))
	if err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	if seq != 1 {
		t.Fatalf("seq = %d, want 1（被拒绝的消息不消耗序号）", seq)
	}
}

func TestEnqueueIgnoresCallerProvidedSeq(t *testing.T) {
	queue := openQueue(t, t.TempDir(), Options{})

	body := taskEvent("task")
	body.Seq = 99
	seq, err := queue.Enqueue(body)
	if err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	records, err := queue.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 1 || records[0].Seq != seq || records[0].Body.GetSeq() != 0 {
		t.Fatalf("队列必须自行分配序号：%+v", records)
	}
}

func TestOpenRequiresDataDirectory(t *testing.T) {
	if _, err := Open("", Options{}); err == nil {
		t.Fatal("空目录应报错")
	}
}

func TestOpenCreatesDatabaseFile(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "nested", "data")
	queue := openQueue(t, dir, Options{})
	if _, err := queue.Enqueue(taskEvent("task")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	reopened, err := Open(dir, Options{})
	if err != nil {
		t.Fatalf("重复打开同一目录应成功：%v", err)
	}
	defer func() { _ = reopened.Close() }()
	records, err := reopened.Pending(10)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(records) != 1 {
		t.Fatalf("重新打开后应看到已有消息，实际 %d 条", len(records))
	}
}

func TestOperationsAfterCloseReturnErrors(t *testing.T) {
	var logs []string
	queue, err := Open(t.TempDir(), Options{
		Logf: func(format string, args ...any) { logs = append(logs, format) },
	})
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	if _, err := queue.Enqueue(taskEvent("task")); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	if err := queue.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	// 序号分配失败必须返回 0（session 会拒绝 seq = 0 的上报）并留下日志。
	if seq := queue.Next(); seq != 0 {
		t.Fatalf("关闭后 Next = %d, want 0", seq)
	}
	if len(logs) == 0 {
		t.Fatal("序号分配失败应记录日志")
	}
	if _, err := queue.Enqueue(taskEvent("task")); err == nil {
		t.Fatal("关闭后 Enqueue 应报错")
	}
	if _, err := queue.Pending(1); err == nil {
		t.Fatal("关闭后 Pending 应报错")
	}
	if _, err := queue.Ack(1); err == nil {
		t.Fatal("关闭后 Ack 应报错")
	}
	if _, err := queue.PurgeExpired(); err == nil {
		t.Fatal("关闭后 PurgeExpired 应报错")
	}
	if _, err := queue.Stats(); err == nil {
		t.Fatal("关闭后 Stats 应报错")
	}
}

func TestOpenRejectsNonDirectoryPath(t *testing.T) {
	path := filepath.Join(t.TempDir(), "not-a-directory")
	if err := os.WriteFile(path, []byte("x"), 0o600); err != nil {
		t.Fatalf("WriteFile: %v", err)
	}
	if _, err := Open(path, Options{}); err == nil {
		t.Fatal("数据目录是普通文件时应报错")
	}
}
