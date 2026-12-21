package tencent

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"cma/node/internal/collectors/cloud"
	"cma/node/internal/executor"
)

type fakeCredLookup struct {
	cred cloud.Credential
}

func (f fakeCredLookup) Lookup(string) (cloud.Credential, error) {
	return f.cred, nil
}

type fakeTencentProvider struct {
	region string
}

func (p *fakeTencentProvider) Name() cloud.ProviderKind { return cloud.ProviderTencent }
func (p *fakeTencentProvider) Region() string             { return p.region }
func (p *fakeTencentProvider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderTencent,
		Region:   p.region,
		Supplements: []cloud.Supplement{
			{Item: "对象存储桶对象数、容量、存储类型", Reason: "COS 无直接获取桶大小的 API", Fallback: cloud.FallbackCustomerImport},
			{Item: "内存/磁盘使用率监控", Reason: "MemUsage/CvmDiskUsage 依赖 CVM 监控组件", Fallback: cloud.FallbackHostCollect},
		},
	}
}
func (p *fakeTencentProvider) ListInstances(context.Context) ([]cloud.Instance, error) {
	return []cloud.Instance{{
		Provider: cloud.ProviderTencent, ID: "ins-tc-1", Name: "tc-web-1", Region: p.region,
		OSName: "TencentOS Server 3.1", VCPUs: 4, MemoryMB: 8192, PrivateIPs: []string{"10.30.0.5"},
	}}, nil
}
func (p *fakeTencentProvider) ListDisks(context.Context) ([]cloud.Disk, error) {
	return []cloud.Disk{{Provider: cloud.ProviderTencent, ID: "disk-tc-1", Name: "sys", Region: p.region, SizeGB: 50}}, nil
}
func (p *fakeTencentProvider) ListVPCs(context.Context) ([]cloud.VPC, error) {
	return []cloud.VPC{{Provider: cloud.ProviderTencent, ID: "vpc-tc-1", Name: "tc-vpc", Region: p.region, CIDR: "10.30.0.0/16"}}, nil
}
func (p *fakeTencentProvider) ListSubnets(context.Context) ([]cloud.Subnet, error) { return nil, nil }
func (p *fakeTencentProvider) ListSecurityGroups(context.Context) ([]cloud.SecurityGroup, error) {
	return nil, nil
}
func (p *fakeTencentProvider) ListLoadBalancers(context.Context) ([]cloud.LoadBalancer, error) {
	return nil, nil
}
func (p *fakeTencentProvider) ListEIPs(context.Context) ([]cloud.EIP, error) { return nil, nil }
func (p *fakeTencentProvider) ListBuckets(context.Context) ([]cloud.Bucket, error) {
	return []cloud.Bucket{{Provider: cloud.ProviderTencent, Name: "cos-b1-1250000", Region: p.region}}, nil
}
func (p *fakeTencentProvider) QueryMetrics(context.Context, cloud.MetricQuery) ([]cloud.MetricSeries, error) {
	return []cloud.MetricSeries{{
		ResourceID: "ins-tc-1",
		Metric:     cloud.MetricCPU,
		MetricName: "BaseCpuUsage",
		Points:     []cloud.MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 18.2}},
	}}, nil
}

func TestTencentSyncCollector_COSSupplementsAndRedaction(t *testing.T) {
	var logs []string
	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: "AKID-SECRET", SecretKey: "TC-SK-SECRET",
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderTencent: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				if opts.Logf != nil {
					opts.Logf("AccessKeyId=%s", creds.AccessKey)
				}
				return &fakeTencentProvider{region: creds.Region}, nil
			},
		},
		Logf: func(format string, args ...any) {
			logs = append(logs, format)
		},
	})

	req := executor.Request{Target: "tencent:ap-guangzhou", CredentialAlias: "tc-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 || res.Hosts[0].Source != "cloud_api" || res.Hosts[0].IP != "10.30.0.5" {
		t.Fatalf("unexpected host result: %+v", res.Hosts)
	}
	var doc map[string]any
	if err := json.Unmarshal(res.Hosts[0].PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	supps, _ := doc["supplements"].([]any)
	if len(supps) != 2 {
		t.Fatalf("expected 2 supplements (COS customer_import + monitor host_collect), got %+v", doc["supplements"])
	}
	foundCustomerImport := false
	foundHostCollect := false
	for _, raw := range supps {
		m, _ := raw.(map[string]any)
		switch m["fallback"] {
		case "customer_import":
			foundCustomerImport = true
		case "host_collect":
			foundHostCollect = true
		}
	}
	if !foundCustomerImport || !foundHostCollect {
		t.Fatalf("missing expected fallbacks in %+v", supps)
	}
	for _, l := range logs {
		if strings.Contains(l, "TC-SK-SECRET") || strings.Contains(l, "AKID-SECRET") {
			t.Fatalf("secret leaked in logs: %s", l)
		}
	}
}
