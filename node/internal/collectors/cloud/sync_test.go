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
	return []Bucket{{Provider: p.name, Name: "my-bucket", Region: p.region, SizeBytes: 1024}}, nil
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

func TestSnapshotToMetricPoints(t *testing.T) {
	snap := &Snapshot{
		Instances: []Instance{{ID: "i-1", PrivateIPs: []string{"10.0.0.9"}}},
		Metrics: []MetricSeries{{
			ResourceID: "i-1",
			Metric:     MetricMemory,
			Points:     []MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 42.0}},
		}},
	}
	pts := SnapshotToMetricPoints(snap)
	if len(pts) != 1 || pts[0].GetHostIp() != "10.0.0.9" || pts[0].GetMetric() != "mem" {
		t.Fatalf("unexpected metric points: %+v", pts)
	}
}
