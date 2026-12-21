package aggregator

import (
	"context"
	"errors"
	"fmt"
	"math"
	"sync"
	"testing"
	"time"

	"cma/node/internal/buffer"
	nodev1 "cma/node/internal/pb/nodev1"
)

type memEnqueuer struct {
	mu      sync.Mutex
	seq     uint64
	msgs    []*nodev1.NodeMessage
	failAt  int // > 0 时第 failAt 次 Enqueue 返回错误
	calls   int
	failErr error
}

func (m *memEnqueuer) Enqueue(msg *nodev1.NodeMessage) (uint64, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.calls++
	if m.failAt > 0 && m.calls == m.failAt {
		return 0, m.failErr
	}
	m.seq++
	m.msgs = append(m.msgs, msg)
	return m.seq, nil
}

func (m *memEnqueuer) allPoints() []*nodev1.MetricPoint {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []*nodev1.MetricPoint
	for _, msg := range m.msgs {
		out = append(out, msg.GetMetricBatch().GetPoints()...)
	}
	return out
}

func (m *memEnqueuer) batchSizes() []int {
	m.mu.Lock()
	defer m.mu.Unlock()
	sizes := make([]int, 0, len(m.msgs))
	for _, msg := range m.msgs {
		sizes = append(sizes, len(msg.GetMetricBatch().GetPoints()))
	}
	return sizes
}

func almostEqual(a, b, eps float64) bool {
	return math.Abs(a-b) <= eps
}

func TestAggregator_MultiSampleSingleSampleAndAllNineMetrics(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	now := base.Add(30 * time.Second)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:        enq,
		AllowedLateness: 30 * time.Second,
		Now:             func() time.Time { return now },
	})

	// 模拟 Agent 10s 采样（6 个样本）覆盖全部 9 类指标，并加入主机 B 无代理 60s 单样本。
	vals := []float64{10.5, 25.0, 42.3, 18.7, 65.2, 30.3}
	var sum, maxV float64
	for i, v := range vals {
		sum += v
		if i == 0 || v > maxV {
			maxV = v
		}
		for _, m := range StandardMetrics() {
			agg.Add(Sample{
				HostIP: "10.0.0.1",
				Metric: m,
				TS:     base.Add(time.Duration(i*10) * time.Second).Unix(),
				Value:  v,
			})
		}
	}
	expectedAvg := sum / float64(len(vals))

	// 单样本（无代理 60s）
	agg.Add(Sample{HostIP: "10.0.0.2", Metric: MetricCPU, TS: base.Add(59 * time.Second).Unix(), Value: 37.5})

	// 12:01:29 仍处于 30s 宽限期内，不应刷出。
	pts, batches, err := agg.FlushExpired(base.Add(89 * time.Second))
	if err != nil {
		t.Fatalf("flush expired: %v", err)
	}
	if pts != 0 || batches != 0 {
		t.Fatalf("expected 0 flushed during grace period, got pts=%d batches=%d", pts, batches)
	}

	// 12:01:30 宽限期满，恰好封口刷出 10 个点（9 + 1）。
	pts, batches, err = agg.FlushExpired(base.Add(90 * time.Second))
	if err != nil {
		t.Fatalf("flush expired: %v", err)
	}
	if pts != 10 || batches != 1 {
		t.Fatalf("expected 10 pts / 1 batch, got pts=%d batches=%d", pts, batches)
	}

	got := enq.allPoints()
	if len(got) != 10 {
		t.Fatalf("expected 10 points, got %d", len(got))
	}
	for _, p := range got {
		if p.GetTs() != base.Unix() {
			t.Fatalf("expected UTC minute aligned ts=%d, got %d", base.Unix(), p.GetTs())
		}
		if p.GetHostIp() == "10.0.0.1" {
			if !almostEqual(p.GetAvg(), expectedAvg, 1e-12) || !almostEqual(p.GetMax(), maxV, 1e-12) {
				t.Fatalf("metric %s mismatch: avg=%v max=%v want avg=%v max=%v", p.GetMetric(), p.GetAvg(), p.GetMax(), expectedAvg, maxV)
			}
		} else if p.GetHostIp() == "10.0.0.2" {
			if p.GetAvg() != 37.5 || p.GetMax() != 37.5 {
				t.Fatalf("single sample mismatch: %+v", p)
			}
		}
	}
}

func TestAggregator_EmptyBucket(t *testing.T) {
	enq := &memEnqueuer{}
	agg := New(Options{Enqueuer: enq})

	pts, batches, err := agg.FlushExpired(time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC))
	if err != nil || pts != 0 || batches != 0 {
		t.Fatalf("expected empty expired flush, got pts=%d batches=%d err=%v", pts, batches, err)
	}
	pts, batches, err = agg.FlushAll()
	if err != nil || pts != 0 || batches != 0 {
		t.Fatalf("expected empty flush all, got pts=%d batches=%d err=%v", pts, batches, err)
	}
	if len(enq.allPoints()) != 0 {
		t.Fatalf("expected no enqueued messages")
	}
}

func TestAggregator_OutOfOrderCrossMinuteAndLateSamples(t *testing.T) {
	m0 := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	m1 := m0.Add(time.Minute)
	now := m1.Add(15 * time.Second)

	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:        enq,
		AllowedLateness: 30 * time.Second,
		MaxLateDrop:     5 * time.Minute,
		Now:             func() time.Time { return now },
	})

	// 乱序 + 跨分钟边界（:59 归 m0，:00 归 m1）
	agg.AddBatch([]Sample{
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m1.Unix(), Value: 80},
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m0.Add(59 * time.Second).Unix(), Value: 40},
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m0.Add(10 * time.Second).Unix(), Value: 20},
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m1.Add(50 * time.Second).Unix(), Value: 60},
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m0.Add(0).Unix(), Value: 30},
		// 远早于 MaxLateDrop（5m）的历史样本，首次 flush 前即应丢弃
		{HostIP: "10.0.0.1", Metric: MetricMem, TS: m0.Add(-6 * time.Minute).Unix(), Value: 99},
		// 非法样本
		{HostIP: "", Metric: MetricCPU, TS: m0.Unix(), Value: 1},
		{HostIP: "10.0.0.1", Metric: "unknown_metric", TS: m0.Unix(), Value: 1},
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: m0.Unix(), Value: math.NaN()},
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: m0.Unix(), Value: math.Inf(1)},
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: 0, Value: 1},
	})

	// 刷新 m0（now = m1 + 30s），m1 仍保持打开。
	now = m1.Add(30 * time.Second)
	pts, _, err := agg.FlushExpired(now)
	if err != nil {
		t.Fatalf("flush m0: %v", err)
	}
	if pts != 1 {
		t.Fatalf("expected only m0 flushed, got %d", pts)
	}

	// m0 封口后到达的迟到样本应被丢弃。
	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricMem, TS: m0.Add(30 * time.Second).Unix(), Value: 100})

	// 优雅关闭刷新 m1。
	pts, _, err = agg.FlushAll()
	if err != nil {
		t.Fatalf("flush all m1: %v", err)
	}
	if pts != 1 {
		t.Fatalf("expected m1 flushed, got %d", pts)
	}

	got := enq.allPoints()
	if len(got) != 2 {
		t.Fatalf("expected 2 points, got %d", len(got))
	}
	// m0: (20 + 30 + 40)/3 = 30, max = 40
	if got[0].GetTs() != m0.Unix() || !almostEqual(got[0].GetAvg(), 30, 1e-12) || got[0].GetMax() != 40 {
		t.Fatalf("unexpected m0 point: %+v", got[0])
	}
	// m1: (60 + 80)/2 = 70, max = 80
	if got[1].GetTs() != m1.Unix() || !almostEqual(got[1].GetAvg(), 70, 1e-12) || got[1].GetMax() != 80 {
		t.Fatalf("unexpected m1 point: %+v", got[1])
	}

	st := agg.Stats()
	if st.LateDropped != 2 {
		t.Fatalf("expected LateDropped=2, got %d", st.LateDropped)
	}
	if st.InvalidDropped != 5 {
		t.Fatalf("expected InvalidDropped=5, got %d", st.InvalidDropped)
	}
}

func TestAggregator_MaxOpenBucketsEviction(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	now := base.Add(3 * time.Minute)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:       enq,
		MaxOpenBuckets: 2,
		MaxLateDrop:    10 * time.Minute,
		Now:            func() time.Time { return now },
	})

	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Unix(), Value: 10})
	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Add(time.Minute).Unix(), Value: 20})
	// 第 3 个桶触发淘汰最早的 base 桶。
	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Add(2 * time.Minute).Unix(), Value: 30})

	st := agg.Stats()
	if st.OpenBuckets != 2 {
		t.Fatalf("expected OpenBuckets=2, got %d", st.OpenBuckets)
	}
	if st.EvictedBuckets != 1 {
		t.Fatalf("expected EvictedBuckets=1, got %d", st.EvictedBuckets)
	}
	evic := enq.allPoints()
	if len(evic) != 1 || evic[0].GetTs() != base.Unix() {
		t.Fatalf("expected evicted base bucket, got %+v", evic)
	}
}

func TestAggregator_EvictionSameMinuteKeepsAcceptingSamples(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:       enq,
		MaxOpenBuckets: 2,
		MaxLateDrop:    10 * time.Minute,
		Now:            func() time.Time { return base.Add(30 * time.Second) },
	})

	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Add(5 * time.Second).Unix(), Value: 10})
	agg.Add(Sample{HostIP: "10.0.0.2", Metric: MetricCPU, TS: base.Add(6 * time.Second).Unix(), Value: 20})
	// 第 3 个同分钟桶触发淘汰当前分钟的两个桶，但新样本仍应被接纳，不能误判为迟到。
	agg.Add(Sample{HostIP: "10.0.0.3", Metric: MetricCPU, TS: base.Add(7 * time.Second).Unix(), Value: 30})
	agg.Add(Sample{HostIP: "10.0.0.4", Metric: MetricCPU, TS: base.Add(8 * time.Second).Unix(), Value: 40})

	st := agg.Stats()
	if st.LateDropped != 0 {
		t.Fatalf("expected LateDropped=0, got %d", st.LateDropped)
	}
	if st.Accepted != 4 {
		t.Fatalf("expected Accepted=4, got %d", st.Accepted)
	}
	if st.EvictedBuckets != 2 {
		t.Fatalf("expected EvictedBuckets=2, got %d", st.EvictedBuckets)
	}
	if st.OpenBuckets != 2 {
		t.Fatalf("expected OpenBuckets=2, got %d", st.OpenBuckets)
	}
	if evicted := enq.allPoints(); len(evicted) != 2 {
		t.Fatalf("expected 2 evicted points, got %d", len(evicted))
	}
}

func TestAggregator_PendingRetryIsBounded(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	enq := &memEnqueuer{failAt: 1, failErr: errors.New("disk full")}
	agg := New(Options{
		Enqueuer:              enq,
		MaxBatchPoints:        2,
		MaxPendingRetryPoints: 2,
		MaxLateDrop:           10 * time.Minute,
		Now:                   func() time.Time { return base.Add(30 * time.Second) },
	})
	for i, host := range []string{"10.0.0.1", "10.0.0.2", "10.0.0.3"} {
		agg.Add(Sample{HostIP: host, Metric: MetricCPU, TS: base.Add(time.Duration(i) * time.Second).Unix(), Value: float64(i + 1)})
	}

	if _, _, err := agg.FlushAll(); err == nil {
		t.Fatalf("expected first flush enqueue error")
	}
	st := agg.Stats()
	if st.PendingRetry != 2 || st.RetryDropped != 1 {
		t.Fatalf("expected PendingRetry=2 RetryDropped=1, got %d/%d", st.PendingRetry, st.RetryDropped)
	}

	pts, batches, err := agg.FlushAll()
	if err != nil {
		t.Fatalf("retry flush failed: %v", err)
	}
	if pts != 2 || batches != 1 {
		t.Fatalf("expected 2 pts / 1 batch after retry, got pts=%d batches=%d", pts, batches)
	}
	if got := enq.allPoints(); len(got) != 2 {
		t.Fatalf("expected only bounded retry points enqueued, got %d", len(got))
	}
}

func TestAggregator_BatchSplit5000AndRetryOnEnqueueFailure(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	enq := &memEnqueuer{failAt: 2, failErr: errors.New("transient sqlite error")}
	agg := New(Options{
		Enqueuer:       enq,
		MaxBatchPoints: 5000,
		MaxLateDrop:    10 * time.Minute,
		Now:            func() time.Time { return base.Add(30 * time.Second) },
	})

	// 12,345 个不同主机指标点 -> 应拆为 5000 / 5000 / 2345。
	const total = 12345
	for i := 0; i < total; i++ {
		agg.Add(Sample{
			HostIP: fmt.Sprintf("10.1.%d.%d", i/256, i%256),
			Metric: MetricCPU,
			TS:     base.Unix(),
			Value:  float64(i % 100),
		})
	}

	// 首次 Flush：第 1 批（5000）成功，第 2 批失败，剩余 7345 点保存在 pendingRetry。
	pts, batches, err := agg.FlushAll()
	if err == nil {
		t.Fatalf("expected transient enqueue error")
	}
	if pts != 5000 || batches != 1 {
		t.Fatalf("expected first batch flushed, got pts=%d batches=%d", pts, batches)
	}
	if agg.Stats().PendingRetry != total-5000 {
		t.Fatalf("expected PendingRetry=%d, got %d", total-5000, agg.Stats().PendingRetry)
	}

	// 重试 Flush：剩余 7345 点拆为 5000 + 2345 全部成功入队，不丢不重。
	pts, batches, err = agg.FlushAll()
	if err != nil {
		t.Fatalf("retry flush failed: %v", err)
	}
	if pts != total-5000 || batches != 2 {
		t.Fatalf("expected retry 7345 pts / 2 batches, got pts=%d batches=%d", pts, batches)
	}

	sizes := enq.batchSizes()
	if len(sizes) != 3 || sizes[0] != 5000 || sizes[1] != 5000 || sizes[2] != 2345 {
		t.Fatalf("unexpected batch sizes: %v", sizes)
	}
	for _, sz := range sizes {
		if sz > DefaultMaxBatchPoints {
			t.Fatalf("batch size %d exceeds %d", sz, DefaultMaxBatchPoints)
		}
	}
	if len(enq.allPoints()) != total {
		t.Fatalf("expected %d total points, got %d", total, len(enq.allPoints()))
	}
}

func TestAggregator_SQLiteBufferPersistenceAndRestart(t *testing.T) {
	dir := t.TempDir()
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	now := base.Add(30 * time.Second)

	q, err := buffer.Open(dir, buffer.Options{Now: func() time.Time { return now }})
	if err != nil {
		t.Fatalf("open buffer: %v", err)
	}

	agg := New(Options{
		Enqueuer:        q,
		MaxBatchPoints:  5000,
		AllowedLateness: 30 * time.Second,
		Now:             func() time.Time { return now },
	})

	// 模拟 6000 个独立点写入同一分钟桶（Agent MetricSink Consume 入口）。
	const total = 6000
	batch := make([]*nodev1.MetricPoint, 0, total)
	for i := 0; i < total; i++ {
		batch = append(batch, &nodev1.MetricPoint{
			HostIp: fmt.Sprintf("10.2.%d.%d", i/256, i%256),
			Metric: MetricNetRX,
			Ts:     base.Add(time.Duration(i%60) * time.Second).Unix(),
			Avg:    float64(i),
			Max:    float64(i + 10),
		})
	}
	agg.Consume("", batch)

	pts, batches, err := agg.FlushAll()
	if err != nil {
		t.Fatalf("flush all to sqlite: %v", err)
	}
	if pts != total || batches != 2 {
		t.Fatalf("expected 6000 pts / 2 batches, got pts=%d batches=%d", pts, batches)
	}

	// 关闭队列模拟节点断连/重启。
	if err := q.Close(); err != nil {
		t.Fatalf("close buffer: %v", err)
	}

	q2, err := buffer.Open(dir, buffer.Options{Now: func() time.Time { return now }})
	if err != nil {
		t.Fatalf("reopen buffer: %v", err)
	}
	defer func() { _ = q2.Close() }()

	records, err := q2.Pending(10)
	if err != nil {
		t.Fatalf("read pending after restart: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("expected 2 pending batches after restart, got %d", len(records))
	}
	if records[0].Seq != 1 || records[1].Seq != 2 {
		t.Fatalf("expected persistent monotonic seq 1,2 got %d,%d", records[0].Seq, records[1].Seq)
	}
	gotTotal := len(records[0].Body.GetMetricBatch().GetPoints()) + len(records[1].Body.GetMetricBatch().GetPoints())
	if gotTotal != total {
		t.Fatalf("expected %d persisted points, got %d", total, gotTotal)
	}
	if len(records[0].Body.GetMetricBatch().GetPoints()) != 5000 || len(records[1].Body.GetMetricBatch().GetPoints()) != 1000 {
		t.Fatalf("unexpected split sizes: %d, %d", len(records[0].Body.GetMetricBatch().GetPoints()), len(records[1].Body.GetMetricBatch().GetPoints()))
	}

	// 校验恢复后重发新批 seq 严格递增不重复。
	seq3, err := q2.Enqueue(&nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_MetricBatch{
			MetricBatch: &nodev1.MetricBatch{Points: []*nodev1.MetricPoint{{HostIp: "10.2.0.1", Metric: MetricCPU, Ts: base.Unix(), Avg: 5, Max: 5}}},
		},
	})
	if err != nil || seq3 != 3 {
		t.Fatalf("expected seq=3 after restart, got seq=%d err=%v", seq3, err)
	}
}

func TestAggregator_RunFlushesOnShutdown(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:      enq,
		FlushInterval: 50 * time.Millisecond,
		Now:           func() time.Time { return base.Add(10 * time.Second) },
	})
	agg.Add(Sample{HostIP: "10.0.0.9", Metric: MetricDiskUsed, TS: base.Add(5 * time.Second).Unix(), Value: 72.5})

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		agg.Run(ctx)
	}()
	cancel()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatalf("aggregator Run did not exit on cancel")
	}
	got := enq.allPoints()
	if len(got) != 1 || got[0].GetAvg() != 72.5 || got[0].GetMax() != 72.5 {
		t.Fatalf("expected graceful shutdown flush, got %+v", got)
	}
}

func TestSplitMetricBatches_ClampsAbove5000(t *testing.T) {
	if batches := SplitMetricBatches(nil, 100); batches != nil {
		t.Fatalf("expected nil for empty input")
	}
	pts := make([]*nodev1.MetricPoint, 5001)
	for i := range pts {
		pts[i] = &nodev1.MetricPoint{HostIp: "10.0.0.1", Metric: MetricCPU, Ts: 60, Avg: float64(i), Max: float64(i)}
	}
	batches := SplitMetricBatches(pts, 99999)
	if len(batches) != 2 || len(batches[0]) != 5000 || len(batches[1]) != 1 {
		t.Fatalf("expected clamp to 5000, got %d batches (%d, %d)", len(batches), len(batches[0]), len(batches[1]))
	}
}

func TestAggregator_BackfillWithin90MinutesAndDropsOlder(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	now := base.Add(65 * time.Minute) // 断网恢复并稍晚于最后采样点
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:        enq,
		AllowedLateness: 30 * time.Second,
		MaxLateDrop:     90 * time.Minute,
		Now:             func() time.Time { return now },
	})

	// 先推进水位到 11:03，模拟正常窗口已经封口。
	if _, _, err := agg.FlushExpired(now); err != nil {
		t.Fatalf("flush expired: %v", err)
	}

	// 模拟 50 分钟断网补采（10:10..10:59 共 50 分钟），以及 1 條 2 小时前超期样本（09:00 前）。
	var pts []*nodev1.MetricPoint
	for m := 10; m < 60; m++ {
		pts = append(pts, &nodev1.MetricPoint{
			HostIp: "10.0.0.5",
			Metric: MetricCPU,
			Ts:     base.Add(time.Duration(m) * time.Minute).Unix(),
			Avg:    float64(m),
			Max:    float64(m + 5),
		})
	}
	// 超出 90 分钟回溯上限（now - 100m）
	pts = append(pts, &nodev1.MetricPoint{
		HostIp: "10.0.0.5",
		Metric: MetricCPU,
		Ts:     now.Add(-100 * time.Minute).Unix(),
		Avg:    99,
		Max:    99,
	})

	flushed, batches, err := agg.Backfill("10.0.0.5", pts)
	if err != nil {
		t.Fatalf("backfill failed: %v", err)
	}
	if flushed != 50 || batches != 1 {
		t.Fatalf("expected 50 backfilled points in 1 batch, got %d / %d", flushed, batches)
	}
	if agg.Stats().LateDropped != 1 {
		t.Fatalf("expected 1 late-dropped (>90m), got %d", agg.Stats().LateDropped)
	}
	got := enq.allPoints()
	if got[0].GetTs() != base.Add(10*time.Minute).Unix() || got[len(got)-1].GetTs() != base.Add(59*time.Minute).Unix() {
		t.Fatalf("unexpected backfill timestamp range")
	}
}

func TestAggregator_BackfillMergesOpenBucketAndEmitsSealed(t *testing.T) {
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC)
	now := base.Add(30 * time.Second)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:    enq,
		MaxLateDrop: 90 * time.Minute,
		Now:         func() time.Time { return now },
	})

	// 正常实时样本进入开放分钟桶。
	agg.Add(Sample{HostIP: "10.0.0.6", Metric: MetricCPU, TS: base.Add(5 * time.Second).Unix(), Value: 10})
	// 同分钟补采样本应合入开放桶，不立即入队也不产生重复点。
	flushed, batches, err := agg.Backfill("10.0.0.6", []*nodev1.MetricPoint{{
		HostIp: "10.0.0.6", Metric: MetricCPU, Ts: base.Add(20 * time.Second).Unix(), Avg: 30, Max: 30,
	}})
	if err != nil {
		t.Fatalf("backfill open bucket: %v", err)
	}
	if flushed != 0 || batches != 0 || len(enq.allPoints()) != 0 {
		t.Fatalf("expected open bucket merge without immediate enqueue, got %d/%d/%d",
			flushed, batches, len(enq.allPoints()))
	}
	if _, _, err := agg.FlushExpired(base.Add(90 * time.Second)); err != nil {
		t.Fatalf("flush open bucket: %v", err)
	}
	got := enq.allPoints()
	if len(got) != 1 || !almostEqual(got[0].GetAvg(), 20, 1e-12) || got[0].GetMax() != 30 {
		t.Fatalf("expected merged open bucket avg=20 max=30, got %+v", got)
	}

	// 水位已推进到 base 分钟；该分钟的迟到补采走封口桶直接补报。
	now = base.Add(2 * time.Minute)
	flushed, batches, err = agg.Backfill("10.0.0.6", []*nodev1.MetricPoint{{
		HostIp: "10.0.0.6", Metric: MetricCPU, Ts: base.Add(30 * time.Second).Unix(), Avg: 50, Max: 55,
	}})
	if err != nil {
		t.Fatalf("backfill sealed bucket: %v", err)
	}
	if flushed != 1 || batches != 1 {
		t.Fatalf("expected sealed backfill point emitted, got %d/%d", flushed, batches)
	}
	if got := enq.allPoints(); len(got) != 2 || got[1].GetAvg() != 50 || got[1].GetMax() != 55 {
		t.Fatalf("unexpected sealed backfill point: %+v", got)
	}
}
