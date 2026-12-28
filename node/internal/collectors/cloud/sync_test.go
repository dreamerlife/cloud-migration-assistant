package cloud

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"cma/node/internal/executor"
)

type fakeCredLookup struct {
	cred Credential
}

func (f fakeCredLookup) Lookup(string) (Credential, error) {
	return f.cred, nil
}

type syncFakeProvider struct {
	name   ProviderKind
	region string
}

func (p *syncFakeProvider) Name() ProviderKind { return p.name }
func (p *syncFakeProvider) Region() string     { return p.region }
func (p *syncFakeProvider) Capabilities() Capabilities {
	return Capabilities{
		Provider: p.name,
		Region:   p.region,
		Supplements: []Supplement{
			{Item: "memory_usage", Reason: "云监控 Agent 未安装", Fallback: FallbackHostCollect},
			{Item: "alb_nlb", Reason: "仅覆盖经典 SLB", Fallback: FallbackCustomerImport},
		},
	}
}
func (p *syncFakeProvider) ListInstances(context.Context) ([]Instance, error) {
	return []Instance{{
		Provider: p.name, ID: "i-abc", Name: "ecs-web-1", Region: p.region,
		OSName: "CentOS 7.9", VCPUs: 4, MemoryMB: 8192, PrivateIPs: []string{"10.0.1.5"},
	}}, nil
}
func (p *syncFakeProvider) ListDisks(context.Context) ([]Disk, error) {
	return []Disk{{Provider: p.name, ID: "d-1", Name: "sys", Region: p.region, SizeGB: 40}}, nil
}
func (p *syncFakeProvider) ListVPCs(context.Context) ([]VPC, error) {
	return []VPC{{Provider: p.name, ID: "vpc-1", Name: "main", Region: p.region, CIDR: "10.0.0.0/16"}}, nil
}
func (p *syncFakeProvider) ListSubnets(context.Context) ([]Subnet, error) { return nil, nil }
func (p *syncFakeProvider) ListSecurityGroups(context.Context) ([]SecurityGroup, error) {
	return nil, nil
}
func (p *syncFakeProvider) ListLoadBalancers(context.Context) ([]LoadBalancer, error) {
	return nil, nil
}
func (p *syncFakeProvider) ListEIPs(context.Context) ([]EIP, error) { return nil, nil }
func (p *syncFakeProvider) ListBuckets(context.Context) ([]Bucket, error) {
	return []Bucket{{Provider: p.name, Name: "my-bucket", Region: p.region, SizeBytes: Int64Ptr(1024)}}, nil
}
func (p *syncFakeProvider) QueryMetrics(context.Context, MetricQuery) ([]MetricSeries, error) {
	return []MetricSeries{{
		ResourceID: "i-abc",
		Metric:     MetricCPU,
		Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 15.5}},
	}}, nil
}

func TestSyncCollector_CollectAndRedactLogs(t *testing.T) {
	var logs []string
	collector := NewSyncCollector(SyncOptions{
		Credentials: fakeCredLookup{cred: Credential{Type: "cloud_ak_sk", AccessKey: "LTAI-SECRET-AK", SecretKey: "SUPER-SECRET-SK"}},
		Factories: map[ProviderKind]ProviderFactory{
			ProviderAliyun: func(creds Credentials, opts Options) (Provider, error) {
				if opts.Logf != nil {
					opts.Logf("access_key=%s", creds.AccessKey)
				}
				return &syncFakeProvider{name: creds.Provider, region: creds.Region}, nil
			},
		},
		Logf: func(format string, args ...any) {
			logs = append(logs, format)
		},
	})

	req := executor.Request{Target: "aliyun:cn-hangzhou", CredentialAlias: "ali-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 {
		t.Fatalf("expected 1 host, got %d", len(res.Hosts))
	}
	if len(res.Metrics) != 1 || res.Metrics[0].GetHostIp() != "10.0.1.5" ||
		res.Metrics[0].GetMetric() != "cpu" || res.Metrics[0].GetAvg() != 15.5 {
		t.Fatalf("expected 1 cloud metric point, got %+v", res.Metrics)
	}
	h := res.Hosts[0]
	if h.Source != "cloud_api" || h.IP != "10.0.1.5" || h.Hostname != "ecs-web-1" {
		t.Fatalf("unexpected host record: %+v", h)
	}
	var doc map[string]any
	if err := json.Unmarshal(h.PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	supps, _ := doc["supplements"].([]any)
	if len(supps) != 2 {
		t.Fatalf("expected 2 supplements, got %+v", doc["supplements"])
	}
	for _, l := range logs {
		if strings.Contains(l, "SUPER-SECRET-SK") {
			t.Fatalf("secret leaked in log: %s", l)
		}
	}
}

func TestSnapshotToHostRecords_SummaryRecordForEmptyRegion(t *testing.T) {
	now := time.Unix(1700000000, 0).UTC()
	snap := &Snapshot{
		Provider: ProviderAliyun,
		Region:   "cn-hangzhou",
		Disks:    []Disk{{ID: "d-1", Name: "sys"}},
		Capabilities: Capabilities{Supplements: []Supplement{
			{Item: "memory_usage", Reason: "未装云监控组件", Fallback: FallbackHostCollect},
		}},
	}
	records, err := SnapshotToHostRecords(snap, now)
	if err != nil {
		t.Fatalf("SnapshotToHostRecords: %v", err)
	}
	if len(records) != 1 || records[0].Source != "cloud_api" || records[0].IP != "" ||
		records[0].Hostname != "aliyun-cn-hangzhou-summary" {
		t.Fatalf("unexpected summary record: %+v", records)
	}
	var doc map[string]any
	if err := json.Unmarshal(records[0].PayloadJSON, &doc); err != nil {
		t.Fatal(err)
	}
	cloudMeta, _ := doc["cloud"].(map[string]any)
	if cloudMeta["summary"] != true {
		t.Fatalf("expected cloud.summary=true, got %+v", cloudMeta)
	}
	resources, _ := doc["cloud_resources"].(map[string]any)
	if disks, _ := resources["disks"].([]any); len(disks) != 1 {
		t.Fatalf("expected disk in summary payload: %+v", resources)
	}
	if supps, _ := doc["supplements"].([]any); len(supps) != 1 {
		t.Fatalf("expected supplement in summary payload: %+v", doc["supplements"])
	}
}

func TestSnapshotToHostRecords_EmptyResourceKindsSerializeAsArrays(t *testing.T) {
	now := time.Unix(1700000000, 0).UTC()
	snap := &Snapshot{
		Provider: ProviderAliyun,
		Region:   "cn-hangzhou",
		Instances: []Instance{{ID: "i-1", Name: "web", Region: "cn-hangzhou",
			PrivateIPs: []string{"10.0.0.5"}}},
		Errors: map[ResourceKind]string{ResourceVPC: "denied"},
	}
	records, err := SnapshotToHostRecords(snap, now)
	if err != nil {
		t.Fatalf("SnapshotToHostRecords: %v", err)
	}
	if len(records) != 1 {
		t.Fatalf("expected 1 record, got %d", len(records))
	}
	var doc map[string]any
	if err := json.Unmarshal(records[0].PayloadJSON, &doc); err != nil {
		t.Fatal(err)
	}
	resources, _ := doc["cloud_resources"].(map[string]any)
	disks, ok := resources["disks"].([]any)
	if !ok || len(disks) != 0 {
		t.Fatalf("expected empty disk array, got %#v", resources["disks"])
	}
	if resources["vpcs"] != nil {
		t.Fatalf("expected failed vpc collection to stay null, got %#v", resources["vpcs"])
	}
	cloudErrors, _ := doc["cloud_errors"].(map[string]any)
	if cloudErrors["vpc"] != "denied" {
		t.Fatalf("expected vpc error in payload, got %#v", doc["cloud_errors"])
	}
}

func TestParseCloudTargetAndProviderErrors(t *testing.T) {
	provider, region, err := ParseCloudTarget(" Aliyun:cn-hangzhou ")
	if err != nil || provider != ProviderAliyun || region != "cn-hangzhou" {
		t.Fatalf("ParseCloudTarget = %q %q %v", provider, region, err)
	}
	if _, _, err := ParseCloudTarget("aliyun"); err == nil {
		t.Fatal("expected error for target without region")
	}
	collector := NewSyncCollector(SyncOptions{Credentials: fakeCredLookup{
		cred: Credential{Type: "cloud_ak_sk", AccessKey: "ak", SecretKey: "sk"},
	}})
	if _, err := collector.Open(context.Background(), executor.Request{Target: "aliyun:cn-hangzhou"}); err == nil {
		t.Fatal("expected unsupported provider error")
	}
}

func TestSnapshotToMetricPoints(t *testing.T) {
	snap := &Snapshot{
		Instances: []Instance{
			{ID: "i-1", PrivateIPs: []string{"10.0.0.9"}},
			{ID: "i-no-ip"},
		},
		Metrics: []MetricSeries{
			{
				ResourceID: "i-1",
				Metric:     MetricMemory,
				Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 42.0}},
			},
			{
				ResourceID: "i-1",
				Metric:     MetricNetwork,
				MetricName: "networkin_rate",
				Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 100}},
			},
			{
				ResourceID: "i-1",
				Metric:     MetricNetwork,
				MetricName: "networkout_rate",
				Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 200}},
			},
			{
				ResourceID: "i-no-ip",
				Metric:     MetricMemory,
				Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 7}},
			},
		},
	}
	pts := SnapshotToMetricPoints(snap)
	byMetric := map[string]float64{}
	for _, pt := range pts {
		if pt.GetHostIp() != "10.0.0.9" {
			t.Fatalf("unexpected host ip: %+v", pt)
		}
		byMetric[pt.GetMetric()] = pt.GetAvg()
	}
	if len(pts) != 3 || byMetric["mem"] != 42 || byMetric["net_rx"] != 100 || byMetric["net_tx"] != 200 {
		t.Fatalf("unexpected metric points: %+v", pts)
	}
}

func TestSnapshotToMetricPointsNoIPSkips(t *testing.T) {
	snap := &Snapshot{
		Instances: []Instance{{ID: "i-2"}},
		Metrics: []MetricSeries{{
			ResourceID: "i-2",
			Metric:     MetricMemory,
			Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 1}},
		}},
	}
	if pts := SnapshotToMetricPoints(snap); len(pts) != 0 {
		t.Fatalf("expected no points for instance without IP, got %+v", pts)
	}
}

func TestBucketJSONDistinguishesUnknownStatsAndOmitsZeroCreatedAt(t *testing.T) {
	unknown := Bucket{Provider: ProviderCtyun, Name: "unknown-bucket", Region: "200000002401"}
	raw, err := json.Marshal(unknown)
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if _, ok := doc["object_count"]; ok {
		t.Fatalf("expected object_count omitted when unknown, got %#v", doc["object_count"])
	}
	if _, ok := doc["size_bytes"]; ok {
		t.Fatalf("expected size_bytes omitted when unknown, got %#v", doc["size_bytes"])
	}
	if _, ok := doc["created_at"]; ok {
		t.Fatalf("expected created_at omitted when zero, got %#v", doc["created_at"])
	}

	zero := Bucket{Provider: ProviderAliyun, Name: "empty-bucket", Region: "cn-hangzhou",
		ObjectCount: Int64Ptr(0), SizeBytes: Int64Ptr(0)}
	raw, err = json.Marshal(zero)
	if err != nil {
		t.Fatal(err)
	}
	doc = map[string]any{}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if doc["object_count"] != float64(0) || doc["size_bytes"] != float64(0) {
		t.Fatalf("expected real zero stats preserved, got %#v", doc)
	}
}
