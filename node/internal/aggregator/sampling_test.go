package aggregator

import (
	"testing"
	"time"
)

func TestAggregator_SamplingMetadataIsolatedByJobAndSource(t *testing.T) {
	base := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	now := base.Add(30 * time.Second)
	enq := &memEnqueuer{}
	agg := New(Options{
		Enqueuer:        enq,
		AllowedLateness: 30 * time.Second,
		Now:             func() time.Time { return now },
	})
	// Agent 样本（空 sampling_id/source）与无代理采样样本同一分钟、同一主机/指标不得混算。
	agg.Add(Sample{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Unix(), Value: 10})
	agg.AddBatch([]Sample{
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Unix(), Value: 20, SamplingID: "s1", Source: "ssh"},
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Unix(), Value: 30, SamplingID: "s1", Source: "ssh"},
		{HostIP: "10.0.0.1", Metric: MetricCPU, TS: base.Unix(), Value: 40, SamplingID: "s2", Source: "ssh"},
	})
	if _, _, err := agg.FlushAll(); err != nil {
		t.Fatalf("flush all: %v", err)
	}
	points := enq.allPoints()
	if len(points) != 3 {
		t.Fatalf("points = %d, want 3 (agent + s1 + s2)", len(points))
	}
	byKey := map[string]float64{}
	for _, point := range points {
		key := point.GetSamplingId() + "|" + point.GetSource()
		byKey[key] = point.GetAvg()
		if point.GetHostIp() != "10.0.0.1" || point.GetMetric() != MetricCPU || point.GetTs() != base.Unix() {
			t.Fatalf("unexpected point: %+v", point)
		}
	}
	if byKey["|agent"] != 10 {
		t.Fatalf("agent avg = %v, want 10", byKey["|agent"])
	}
	if byKey["s1|ssh"] != 25 {
		t.Fatalf("s1 avg = %v, want 25", byKey["s1|ssh"])
	}
	if byKey["s2|ssh"] != 40 {
		t.Fatalf("s2 avg = %v, want 40", byKey["s2|ssh"])
	}
}
