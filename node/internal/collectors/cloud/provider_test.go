package cloud

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestNormalizeMetricQuery(t *testing.T) {
	now := time.Now()
	q, err := NormalizeMetricQuery(MetricQuery{End: now})
	if err != nil {
		t.Fatal(err)
	}
	if q.PeriodSeconds != DefaultPeriodSeconds || len(q.Metrics) != 4 {
		t.Fatalf("defaults not applied: %+v", q)
	}
	if !q.Start.Equal(now.Add(-14 * 24 * time.Hour)) {
		t.Fatalf("start should be 14 days earlier: %v", q.Start)
	}
	if _, err := NormalizeMetricQuery(MetricQuery{Start: now, End: now.Add(-time.Hour)}); err == nil {
		t.Fatal("expected error for start >= end")
	}
	z, err := NormalizeMetricQuery(MetricQuery{})
	if err != nil || z.End.IsZero() {
		t.Fatalf("zero query should get default end: %+v err=%v", z, err)
	}
}

func TestParseTimeAndDerefHelpers(t *testing.T) {
	if ParseCommonTime("") != (time.Time{}) {
		t.Fatal("empty time should be zero")
	}
	if ParseCommonTime("bad") != (time.Time{}) {
		t.Fatal("bad time should be zero")
	}
	if got := ParseCommonTime("2026-12-01T01:02:03Z"); got.Year() != 2026 || got.Hour() != 1 {
		t.Fatalf("unexpected parsed time: %v", got)
	}
	var sp *string
	var ip *int32
	var lp *int64
	var up *uint64
	var bp *bool
	if DerefString(sp) != "" || DerefInt32(ip) != 0 || DerefInt64(lp) != 0 || DerefUint64(up) != 0 || DerefBool(bp) {
		t.Fatal("nil deref helpers should return zero values")
	}
	s := "x"
	i32 := int32(3)
	i64 := int64(4)
	u64 := uint64(5)
	b := true
	if DerefString(&s) != "x" || DerefInt32(&i32) != 3 || DerefInt64(&i64) != 4 || DerefUint64(&u64) != 5 || !DerefBool(&b) {
		t.Fatal("deref helpers mismatch")
	}
}

// fakeProvider 用于测试 CollectAll 的容错与指标行为。
type fakeProvider struct {
	instances []Instance
	failOn    ResourceKind
	metrics   []MetricSeries
	query     MetricQuery
}

func (f *fakeProvider) Name() ProviderKind { return ProviderAliyun }
func (f *fakeProvider) Region() string     { return "cn-test" }
func (f *fakeProvider) Capabilities() Capabilities {
	return Capabilities{Provider: ProviderAliyun, Region: "cn-test"}
}
func (f *fakeProvider) err(kind ResourceKind) error {
	if f.failOn == kind {
		return errors.New("boom " + string(kind))
	}
	return nil
}
func (f *fakeProvider) ListInstances(context.Context) ([]Instance, error) {
	if err := f.err(ResourceInstance); err != nil {
		return nil, err
	}
	return f.instances, nil
}
func (f *fakeProvider) ListDisks(context.Context) ([]Disk, error) {
	if err := f.err(ResourceDisk); err != nil {
		return nil, err
	}
	return []Disk{{ID: "d-1"}}, nil
}
func (f *fakeProvider) ListVPCs(context.Context) ([]VPC, error) {
	if err := f.err(ResourceVPC); err != nil {
		return nil, err
	}
	return []VPC{{ID: "v-1"}}, nil
}
func (f *fakeProvider) ListSubnets(context.Context) ([]Subnet, error) {
	if err := f.err(ResourceSubnet); err != nil {
		return nil, err
	}
	return []Subnet{{ID: "s-1"}}, nil
}
func (f *fakeProvider) ListSecurityGroups(context.Context) ([]SecurityGroup, error) {
	if err := f.err(ResourceSecurityGroup); err != nil {
		return nil, err
	}
	return []SecurityGroup{{ID: "g-1"}}, nil
}
func (f *fakeProvider) ListLoadBalancers(context.Context) ([]LoadBalancer, error) {
	if err := f.err(ResourceLoadBalancer); err != nil {
		return nil, err
	}
	return []LoadBalancer{{ID: "lb-1"}}, nil
}
func (f *fakeProvider) ListEIPs(context.Context) ([]EIP, error) {
	if err := f.err(ResourceEIP); err != nil {
		return nil, err
	}
	return []EIP{{ID: "e-1"}}, nil
}
func (f *fakeProvider) ListBuckets(context.Context) ([]Bucket, error) {
	if err := f.err(ResourceBucket); err != nil {
		return nil, err
	}
	return []Bucket{{Name: "b-1"}}, nil
}
func (f *fakeProvider) QueryMetrics(_ context.Context, q MetricQuery) ([]MetricSeries, error) {
	f.query = q
	if err := f.err("metrics"); err != nil {
		return nil, err
	}
	return f.metrics, nil
}

func TestCollectAllSuccess(t *testing.T) {
	fp := &fakeProvider{
		instances: []Instance{{ID: "i-1"}},
		metrics:   []MetricSeries{{ResourceID: "i-1", Metric: MetricCPU}},
	}
	snap := CollectAll(context.Background(), fp, MetricQuery{})
	if len(snap.Errors) != 0 {
		t.Fatalf("unexpected errors: %v", snap.Errors)
	}
	if len(snap.Instances) != 1 || len(snap.Disks) != 1 || len(snap.VPCs) != 1 || len(snap.Subnets) != 1 ||
		len(snap.SecurityGroups) != 1 || len(snap.LoadBalancers) != 1 || len(snap.EIPs) != 1 || len(snap.Buckets) != 1 ||
		len(snap.Metrics) != 1 {
		t.Fatalf("incomplete snapshot: %+v", snap)
	}
	if len(fp.query.ResourceIDs) != 1 || fp.query.ResourceIDs[0] != "i-1" {
		t.Fatalf("ResourceIDs should default to instance ids: %v", fp.query.ResourceIDs)
	}
	if snap.Provider != ProviderAliyun || snap.Region != "cn-test" {
		t.Fatalf("snapshot metadata mismatch: %+v", snap)
	}
}

func TestCollectAllPartialErrorsAndNoInstances(t *testing.T) {
	for _, kind := range []ResourceKind{ResourceInstance, ResourceDisk, ResourceVPC, ResourceSubnet, ResourceSecurityGroup, ResourceLoadBalancer, ResourceEIP, ResourceBucket, "metrics"} {
		fp := &fakeProvider{failOn: kind, instances: []Instance{{ID: "i-1"}}}
		snap := CollectAll(context.Background(), fp, MetricQuery{})
		if _, ok := snap.Errors[kind]; !ok {
			t.Errorf("expected error for %s, got %v", kind, snap.Errors)
		}
	}
	fp := &fakeProvider{}
	snap := CollectAll(context.Background(), fp, MetricQuery{})
	if _, ok := snap.Errors["metrics"]; ok {
		t.Fatal("empty instance list should skip metrics without error")
	}
	if len(snap.Metrics) != 0 {
		t.Fatal("unexpected metrics")
	}
}
