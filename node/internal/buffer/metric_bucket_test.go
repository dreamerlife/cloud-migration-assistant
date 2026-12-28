package buffer

import (
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

func metricBatchMessage(host, metric string, ts int64, avg, max float64) *nodev1.NodeMessage {
	return &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_MetricBatch{MetricBatch: &nodev1.MetricBatch{Points: []*nodev1.MetricPoint{{
			HostIp: host, Metric: metric, Ts: ts, Avg: avg, Max: max, Source: "agent",
		}}}},
	}
}

// 封口入队与桶状态、水位在同一事务提交；重启后可恢复，消息只入队一次。
func TestCommitMetricFlushPersistsBucketsMessageAndWatermarkAtomically(t *testing.T) {
	dir := t.TempDir()
	now := time.Date(2026, 12, 27, 10, 0, 30, 0, time.UTC)
	q, err := Open(dir, Options{Now: func() time.Time { return now }})
	if err != nil {
		t.Fatal(err)
	}
	key := MetricBucketKey{HostIP: "10.0.0.1", Metric: "cpu", BucketTS: time.Date(2026, 12, 27, 10, 0, 0, 0, time.UTC).Unix(), Source: "agent"}
	if err := q.SaveMetricBuckets([]MetricBucketState{{Key: key, Sum: 20, Max: 15, Count: 2}}, nil); err != nil {
		t.Fatalf("save open bucket: %v", err)
	}
	buckets, watermark, hasWatermark, err := q.LoadMetricState()
	if err != nil || len(buckets) != 1 || buckets[0].Sealed || buckets[0].Count != 2 || hasWatermark || watermark != 0 {
		t.Fatalf("open bucket state = %+v watermark=%d has=%v err=%v", buckets, watermark, hasWatermark, err)
	}
	notified := 0
	q.opts.OnEnqueue = func(uint64) { notified++ }

	sealed := MetricBucketState{Key: key, Sum: 20, Max: 15, Count: 2, Sealed: true}
	seqs, err := q.CommitMetricFlush([]MetricBucketState{sealed}, nil,
		[]*nodev1.NodeMessage{metricBatchMessage("10.0.0.1", "cpu", key.BucketTS, 10, 15)}, key.BucketTS, true)
	if err != nil || len(seqs) != 1 || seqs[0] != 1 {
		t.Fatalf("commit flush seqs=%v err=%v", seqs, err)
	}
	if notified != 1 {
		t.Fatalf("OnEnqueue notifications = %d, want 1", notified)
	}

	// 模拟进程异常退出后重启（不调用 Close 前清理；重新打开同一数据库）。
	if err := q.Close(); err != nil {
		t.Fatal(err)
	}
	q2, err := Open(dir, Options{Now: func() time.Time { return now }})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = q2.Close() }()
	pending, err := q2.Pending(10)
	if err != nil || len(pending) != 1 || pending[0].Seq != 1 {
		t.Fatalf("pending after reopen = %+v err=%v", pending, err)
	}
	if points := pending[0].Body.GetMetricBatch().GetPoints(); len(points) != 1 || points[0].GetAvg() != 10 {
		t.Fatalf("pending metric points lost: %+v", pending[0].Body)
	}
	buckets, watermark, hasWatermark, err = q2.LoadMetricState()
	if err != nil || watermark != key.BucketTS || !hasWatermark || len(buckets) != 1 || !buckets[0].Sealed {
		t.Fatalf("restored sealed state = %+v watermark=%d has=%v err=%v", buckets, watermark, hasWatermark, err)
	}
	// 重复封口同一分钟不会再次入队（已无打开的桶状态）。
	seqs, err = q2.CommitMetricFlush(nil, nil, nil, key.BucketTS, true)
	if err != nil || len(seqs) != 0 {
		t.Fatalf("empty commit seqs=%v err=%v", seqs, err)
	}
	if pending, _ := q2.Pending(10); len(pending) != 1 {
		t.Fatalf("duplicate message inserted: %d", len(pending))
	}
}

// 入队消息非法时事务整体回滚：桶状态与水位不变。
func TestCommitMetricFlushRejectsInvalidMessageWithoutStateChange(t *testing.T) {
	dir := t.TempDir()
	q, err := Open(dir, Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = q.Close() }()
	key := MetricBucketKey{HostIP: "10.0.0.2", Metric: "mem", BucketTS: 1000}
	if err := q.SaveMetricBuckets([]MetricBucketState{{Key: key, Sum: 5, Max: 5, Count: 1}}, nil); err != nil {
		t.Fatal(err)
	}
	bad := &nodev1.NodeMessage{Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{}}}
	if _, err := q.CommitMetricFlush([]MetricBucketState{{Key: key, Count: 1, Sealed: true}}, nil,
		[]*nodev1.NodeMessage{bad}, key.BucketTS, true); err == nil {
		t.Fatal("expected invalid queued message to be rejected")
	}
	buckets, watermark, hasWatermark, err := q.LoadMetricState()
	if err != nil || watermark != 0 || hasWatermark || len(buckets) != 1 || buckets[0].Sealed {
		t.Fatalf("state changed on rejected commit: %+v watermark=%d has=%v err=%v", buckets, watermark, hasWatermark, err)
	}
	if pending, _ := q.Pending(10); len(pending) != 0 {
		t.Fatalf("message inserted despite rejected commit: %d", len(pending))
	}
}

func TestDeleteMetricBucketsBeforeOnlyRemovesSealed(t *testing.T) {
	q, err := Open(t.TempDir(), Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = q.Close() }()
	oldSealed := MetricBucketKey{HostIP: "h", Metric: "cpu", BucketTS: 100}
	oldOpen := MetricBucketKey{HostIP: "h", Metric: "cpu", BucketTS: 200}
	keep := MetricBucketKey{HostIP: "h", Metric: "cpu", BucketTS: 900}
	if err := q.SaveMetricBuckets([]MetricBucketState{
		{Key: oldSealed, Count: 1, Sealed: true},
		{Key: oldOpen, Count: 1},
		{Key: keep, Count: 1, Sealed: true},
	}, nil); err != nil {
		t.Fatal(err)
	}
	if err := q.DeleteMetricBucketsBefore(500); err != nil {
		t.Fatal(err)
	}
	buckets, err := q.LoadMetricBucketsByHost("h")
	if err != nil {
		t.Fatal(err)
	}
	got := map[int64]bool{}
	for _, b := range buckets {
		got[b.Key.BucketTS] = true
	}
	if got[100] || !got[200] || !got[900] {
		t.Fatalf("unexpected remaining buckets: %v", got)
	}
}
