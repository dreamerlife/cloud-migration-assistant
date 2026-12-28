package main

import (
	"testing"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/buffer"
	nodev1 "cma/node/internal/pb/nodev1"
)

// 采集节点异常退出后重启：未封口分钟桶从 upload.db 恢复并封口上报，不丢失、不重复；
// 已封口分钟桶与水位跨重启保留，断线补采与已封口桶按观测指纹合并，避免统计失真。
func TestAggregatorPersistedRestartRecoveryAndIdempotentBackfill(t *testing.T) {
	dir := t.TempDir()
	base := time.Date(2026, 12, 27, 10, 0, 0, 0, time.UTC)
	cur := base.Add(30 * time.Second)
	now := func() time.Time { return cur }
	openQueue := func() *buffer.Queue {
		q, err := buffer.Open(dir, buffer.Options{Now: now})
		if err != nil {
			t.Fatalf("open buffer: %v", err)
		}
		return q
	}
	newAgg := func(q *buffer.Queue) *aggregator.Aggregator {
		return aggregator.New(aggregator.Options{
			Enqueuer:        q,
			Store:           queueAggregatorStore{queue: q},
			AllowedLateness: 30 * time.Second,
			MaxLateDrop:     90 * time.Minute,
			Now:             now,
		})
	}
	host := "10.0.0.7"
	point := func(ts time.Time, metric string, v float64) *nodev1.MetricPoint {
		return &nodev1.MetricPoint{HostIp: host, Metric: metric, Ts: ts.Unix(), Avg: v, Max: v}
	}

	// 1) 实时样本进入开放分钟桶（未封口）。
	q1 := openQueue()
	agg1 := newAgg(q1)
	agg1.Consume(host, []*nodev1.MetricPoint{
		point(base.Add(10*time.Second), "cpu", 10),
		point(base.Add(10*time.Second), "mem", 40),
		point(base.Add(20*time.Second), "cpu", 30),
	})
	// Agent 未收到 Ack 重发同一批样本：按观测指纹幂等去重，不重复计入。
	agg1.Consume(host, []*nodev1.MetricPoint{point(base.Add(10*time.Second), "cpu", 10)})
	if got := agg1.Stats().DuplicateDropped; got != 1 {
		t.Fatalf("DuplicateDropped = %d, want 1", got)
	}
	if got := agg1.Stats().OpenBuckets; got != 2 {
		t.Fatalf("OpenBuckets = %d, want 2 (cpu/mem)", got)
	}

	// 2) 异常退出（不调用 FlushAll），重启后从 upload.db 恢复未封口桶。
	if err := q1.Close(); err != nil {
		t.Fatal(err)
	}
	cur = base.Add(2 * time.Minute)
	q2 := openQueue()
	agg2 := newAgg(q2)
	if got := agg2.Stats().OpenBuckets; got != 2 {
		t.Fatalf("restored OpenBuckets = %d, want 2", got)
	}
	// 重启后的实时样本进入新的分钟桶（与恢复桶共存）。
	agg2.Consume(host, []*nodev1.MetricPoint{point(base.Add(65*time.Second), "cpu", 50)})
	pts, batches, err := agg2.FlushExpired(cur)
	if err != nil {
		t.Fatalf("flush expired after restart: %v", err)
	}
	if pts != 2 || batches != 1 {
		t.Fatalf("restored buckets flushed pts=%d batches=%d, want 2/1", pts, batches)
	}
	pending, err := q2.Pending(10)
	if err != nil || len(pending) != 1 || pending[0].Seq != 1 {
		t.Fatalf("pending after restart flush = %d err=%v", len(pending), err)
	}
	byMetric := map[string]*nodev1.MetricPoint{}
	for _, p := range pending[0].Body.GetMetricBatch().GetPoints() {
		byMetric[p.GetMetric()] = p
	}
	if p := byMetric["cpu"]; p == nil || p.GetAvg() != 20 || p.GetMax() != 30 || p.GetTs() != base.Unix() {
		t.Fatalf("restored cpu bucket = %+v, want avg=20 max=30", p)
	}
	if p := byMetric["mem"]; p == nil || p.GetAvg() != 40 {
		t.Fatalf("restored mem bucket = %+v", p)
	}

	// 3) 已封口入队后再次异常退出（消息尚未被控制台 Ack）：重启后消息仍在队列、只发一次，
	//    且不会把已封口分钟桶当作开放桶重复封口。
	if err := q2.Close(); err != nil {
		t.Fatal(err)
	}
	q3 := openQueue()
	agg3 := newAgg(q3)
	if got := agg3.Stats().OpenBuckets; got != 1 {
		t.Fatalf("OpenBuckets after second restart = %d, want 1 (10:01)", got)
	}
	cur = base.Add(3 * time.Minute)
	pts, _, err = agg3.FlushExpired(cur)
	if err != nil || pts != 1 {
		t.Fatalf("flush 10:01 bucket pts=%d err=%v, want 1", pts, err)
	}
	if pending, _ := q3.Pending(10); len(pending) != 2 || pending[1].Seq != 2 {
		t.Fatalf("unexpected pending after second flush: %d", len(pending))
	}
	// 重启恢复后再次调用 FlushExpired 不重复封口已入队的 10:00 分钟桶。
	if pts, _, err := agg3.FlushExpired(cur); err != nil || pts != 0 {
		t.Fatalf("duplicate flush pts=%d err=%v", pts, err)
	}

	// 4) 断线补采命中已封口的 10:00 分钟桶：与已入库累计值合并（avg=(10+30+50)/3=30, max=50）。
	backfill := []*nodev1.MetricPoint{point(base.Add(30*time.Second), "cpu", 50)}
	pts, batches, err = agg3.Backfill(host, backfill)
	if err != nil || pts != 1 || batches != 1 {
		t.Fatalf("merged backfill pts=%d batches=%d err=%v, want 1/1", pts, batches, err)
	}
	pending, _ = q3.Pending(10)
	if len(pending) != 3 || pending[2].Seq != 3 {
		t.Fatalf("merged backfill not enqueued once: pending=%d", len(pending))
	}
	merged := pending[2].Body.GetMetricBatch().GetPoints()
	if len(merged) != 1 || merged[0].GetAvg() != 30 || merged[0].GetMax() != 50 || merged[0].GetTs() != base.Unix() {
		t.Fatalf("merged backfill point = %+v, want avg=30 max=50", merged)
	}
	// 同一条补采样本重放（Ack 丢失重发 / 重启后重放）：按指纹幂等，不重复计数也不再入队。
	if pts, _, err := agg3.Backfill(host, backfill); err != nil || pts != 0 {
		t.Fatalf("duplicate backfill pts=%d err=%v, want 0", pts, err)
	}
	if pending, _ := q3.Pending(10); len(pending) != 3 {
		t.Fatalf("duplicate backfill enqueued again: %d", len(pending))
	}

	// 5) Ack 按序号清理；再次重启后恢复水位与已封口桶状态，补采去重仍生效。
	if _, err := q3.Ack(1); err != nil {
		t.Fatal(err)
	}
	if pending, _ := q3.Pending(10); len(pending) != 2 || pending[0].Seq != 2 {
		t.Fatalf("ack prefix failed: %d", len(pending))
	}
	if err := q3.Close(); err != nil {
		t.Fatal(err)
	}
	q4 := openQueue()
	defer func() { _ = q4.Close() }()
	agg4 := newAgg(q4)
	if got := agg4.Stats().OpenBuckets; got != 0 {
		t.Fatalf("OpenBuckets after final restart = %d, want 0", got)
	}
	if pts, _, err := agg4.Backfill(host, backfill); err != nil || pts != 0 {
		t.Fatalf("duplicate backfill after restart pts=%d err=%v, want 0", pts, err)
	}
	if agg4.Stats().DuplicateDropped != 1 {
		t.Fatalf("DuplicateDropped after restart = %d, want 1", agg4.Stats().DuplicateDropped)
	}
	// 水位跨重启保留：故障前迟到样本（10:00 分钟）在正常 Consume 路径被拒绝，而不是重新打开桶。
	agg4.Consume(host, []*nodev1.MetricPoint{point(base.Add(40*time.Second), "disk_used", 50)})
	if agg4.Stats().LateDropped != 1 || agg4.Stats().OpenBuckets != 0 {
		t.Fatalf("watermark not restored: late=%d open=%d", agg4.Stats().LateDropped, agg4.Stats().OpenBuckets)
	}
}
