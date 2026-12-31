package cloud

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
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

// emptySyncProvider 用于验证空快照/实例失败时的同步失败判定与脱敏日志。
type emptySyncProvider struct {
	name      ProviderKind
	region    string
	instances []Instance
	failKind  ResourceKind
	errMsg    string
}

func (p *emptySyncProvider) Name() ProviderKind { return p.name }
func (p *emptySyncProvider) Region() string     { return p.region }
func (p *emptySyncProvider) Capabilities() Capabilities {
	return Capabilities{Provider: p.name, Region: p.region}
}
func (p *emptySyncProvider) fail(kind ResourceKind) error {
	if p.failKind == kind {
		return errors.New(p.errMsg)
	}
	return nil
}
func (p *emptySyncProvider) ListInstances(context.Context) ([]Instance, error) {
	if err := p.fail(ResourceInstance); err != nil {
		return nil, err
	}
	return p.instances, nil
}
func (p *emptySyncProvider) ListDisks(context.Context) ([]Disk, error) {
	return []Disk{}, p.fail(ResourceDisk)
}
func (p *emptySyncProvider) ListVPCs(context.Context) ([]VPC, error) {
	return []VPC{}, p.fail(ResourceVPC)
}
func (p *emptySyncProvider) ListSubnets(context.Context) ([]Subnet, error) {
	return []Subnet{}, p.fail(ResourceSubnet)
}
func (p *emptySyncProvider) ListSecurityGroups(context.Context) ([]SecurityGroup, error) {
	return []SecurityGroup{}, p.fail(ResourceSecurityGroup)
}
func (p *emptySyncProvider) ListLoadBalancers(context.Context) ([]LoadBalancer, error) {
	return []LoadBalancer{}, p.fail(ResourceLoadBalancer)
}
func (p *emptySyncProvider) ListEIPs(context.Context) ([]EIP, error) {
	return []EIP{}, p.fail(ResourceEIP)
}
func (p *emptySyncProvider) ListBuckets(context.Context) ([]Bucket, error) {
	return []Bucket{}, p.fail(ResourceBucket)
}
func (p *emptySyncProvider) QueryMetrics(context.Context, MetricQuery) ([]MetricSeries, error) {
	return nil, p.fail("metrics")
}

func TestSyncCollector_EmptySnapshotWithErrorFailsAndLogsRedactedKind(t *testing.T) {
	ak := "AK-SECRET-EMPTY-123"
	sk := "SK-SECRET-EMPTY-456"
	var logs []string
	collector := NewSyncCollector(SyncOptions{
		Credentials: fakeCredLookup{cred: Credential{Type: "cloud_ak_sk", AccessKey: ak, SecretKey: sk}},
		Factories: map[ProviderKind]ProviderFactory{
			ProviderCtyun: func(creds Credentials, opts Options) (Provider, error) {
				return &emptySyncProvider{name: creds.Provider, region: creds.Region, failKind: ResourceBucket,
					errMsg: "RegionNotOrdered for AK=" + ak + " SK=" + sk}, nil
			},
		},
		Logf: func(format string, args ...any) {
			logs = append(logs, fmt.Sprintf(format, args...))
		},
	})
	req := executor.Request{Target: "ctyun:200000002401", CredentialAlias: "ct-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err == nil {
		t.Fatal("expected empty snapshot with collection errors to fail")
	}
	if !strings.Contains(err.Error(), "empty snapshot") || !strings.Contains(err.Error(), "bucket=") {
		t.Fatalf("unexpected error: %v", err)
	}
	if strings.Contains(err.Error(), ak) || strings.Contains(err.Error(), sk) {
		t.Fatalf("credentials leaked in error: %v", err)
	}
	if len(res.Hosts) != 1 {
		t.Fatalf("expected summary host record retained with failed result, got %+v", res.Hosts)
	}
	joined := strings.Join(logs, "\n")
	if !strings.Contains(joined, "kind=bucket") || !strings.Contains(joined, "RegionNotOrdered") {
		t.Fatalf("expected per-kind error log, got: %s", joined)
	}
	if !strings.Contains(joined, "collected empty snapshot") {
		t.Fatalf("expected empty snapshot warning log, got: %s", joined)
	}
	if strings.Contains(joined, ak) || strings.Contains(joined, sk) {
		t.Fatalf("credentials leaked in logs: %s", joined)
	}
}

func TestSyncCollector_InstanceFailureFailsEvenWithPartialData(t *testing.T) {
	var logs []string
	collector := NewSyncCollector(SyncOptions{
		Credentials: fakeCredLookup{cred: Credential{Type: "cloud_ak_sk", AccessKey: "ak", SecretKey: "sk"}},
		Factories: map[ProviderKind]ProviderFactory{
			ProviderAliyun: func(creds Credentials, opts Options) (Provider, error) {
				return &emptySyncProvider{name: creds.Provider, region: creds.Region, instances: []Instance{{ID: "i-1"}},
					failKind: ResourceInstance, errMsg: "permission denied"}, nil
			},
		},
		Logf: func(format string, args ...any) { logs = append(logs, fmt.Sprintf(format, args...)) },
	})
	req := executor.Request{Target: "aliyun:cn-hangzhou", CredentialAlias: "ali-ro", PerfDays: 14}
	sess, _ := collector.Open(context.Background(), req)
	defer func() { _ = sess.Close() }()

	_, err := collector.Collect(context.Background(), req, sess, nil)
	if err == nil || !strings.Contains(err.Error(), "instance collection failed") {
		t.Fatalf("expected instance failure error, got %v", err)
	}
	if !strings.Contains(strings.Join(logs, "\n"), "kind=instance") {
		t.Fatalf("expected instance error log, got: %v", logs)
	}
}

func TestSyncCollector_PartialResourceErrorWithDataStillSucceeds(t *testing.T) {
	var logs []string
	collector := NewSyncCollector(SyncOptions{
		Credentials: fakeCredLookup{cred: Credential{Type: "cloud_ak_sk", AccessKey: "ak", SecretKey: "sk"}},
		Factories: map[ProviderKind]ProviderFactory{
			ProviderAliyun: func(creds Credentials, opts Options) (Provider, error) {
				return &emptySyncProvider{name: creds.Provider, region: creds.Region,
					instances: []Instance{{ID: "i-1", Name: "web", Region: creds.Region, PrivateIPs: []string{"10.0.0.5"}}},
					failKind:  ResourceBucket, errMsg: "not supported"}, nil
			},
		},
		Logf: func(format string, args ...any) { logs = append(logs, fmt.Sprintf(format, args...)) },
	})
	req := executor.Request{Target: "aliyun:cn-hangzhou", CredentialAlias: "ali-ro", PerfDays: 14}
	sess, _ := collector.Open(context.Background(), req)
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("partial resource error with instance data should not fail sync: %v", err)
	}
	if len(res.Hosts) != 1 {
		t.Fatalf("expected host record, got %+v", res.Hosts)
	}
	if !strings.Contains(strings.Join(logs, "\n"), "kind=bucket") {
		t.Fatalf("expected bucket error log, got: %v", logs)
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

func TestSnapshotToHostRecords_PublicIPsInCloudPayload(t *testing.T) {
	now := time.Unix(1700000000, 0).UTC()
	snap := &Snapshot{
		Provider: ProviderAliyun,
		Region:   "cn-hangzhou",
		Instances: []Instance{
			{ID: "i-pub", Name: "web-pub", Region: "cn-hangzhou",
				PrivateIPs: []string{"10.0.0.5"}, PublicIPs: []string{"47.1.2.3", "47.1.2.4"}},
			{ID: "i-priv", Name: "web-priv", Region: "cn-hangzhou",
				PrivateIPs: []string{"10.0.0.6"}},
		},
	}
	records, err := SnapshotToHostRecords(snap, now)
	if err != nil {
		t.Fatalf("SnapshotToHostRecords: %v", err)
	}
	if len(records) != 2 {
		t.Fatalf("expected 2 records, got %d", len(records))
	}
	var first map[string]any
	if err := json.Unmarshal(records[0].PayloadJSON, &first); err != nil {
		t.Fatal(err)
	}
	cloudMeta, _ := first["cloud"].(map[string]any)
	ips, _ := cloudMeta["public_ips"].([]any)
	if len(ips) != 2 || ips[0] != "47.1.2.3" || ips[1] != "47.1.2.4" {
		t.Fatalf("expected public_ips in cloud payload, got %#v", cloudMeta["public_ips"])
	}
	if records[0].IP != "10.0.0.5" {
		t.Fatalf("private IP must stay the record IP, got %s", records[0].IP)
	}
	var second map[string]any
	if err := json.Unmarshal(records[1].PayloadJSON, &second); err != nil {
		t.Fatal(err)
	}
	cloudMeta2, _ := second["cloud"].(map[string]any)
	if _, ok := cloudMeta2["public_ips"]; ok {
		t.Fatalf("expected public_ips omitted when empty, got %#v", cloudMeta2)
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
