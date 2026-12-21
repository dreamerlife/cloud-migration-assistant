package huawei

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

type fakeHuaweiProvider struct {
	region string
}

func (p *fakeHuaweiProvider) Name() cloud.ProviderKind { return cloud.ProviderHuawei }
func (p *fakeHuaweiProvider) Region() string             { return p.region }
func (p *fakeHuaweiProvider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderHuawei,
		Region:   p.region,
		Supplements: []cloud.Supplement{
			{Item: "memory_usage", Reason: "Telescope Agent 未安装", Fallback: cloud.FallbackHostCollect},
		},
	}
}
func (p *fakeHuaweiProvider) ListInstances(context.Context) ([]cloud.Instance, error) {
	return []cloud.Instance{{
		Provider: cloud.ProviderHuawei, ID: "ecs-hw-1", Name: "hw-app-1", Region: p.region,
		OSName: "EulerOS 2.0", VCPUs: 4, MemoryMB: 8192, PrivateIPs: []string{"10.20.0.10"},
	}}, nil
}
func (p *fakeHuaweiProvider) ListDisks(context.Context) ([]cloud.Disk, error) {
	return []cloud.Disk{{Provider: cloud.ProviderHuawei, ID: "vol-1", Name: "data-1", Region: p.region, SizeGB: 100}}, nil
}
func (p *fakeHuaweiProvider) ListVPCs(context.Context) ([]cloud.VPC, error) {
	return []cloud.VPC{{Provider: cloud.ProviderHuawei, ID: "vpc-hw-1", Name: "hw-vpc", Region: p.region, CIDR: "10.20.0.0/16"}}, nil
}
func (p *fakeHuaweiProvider) ListSubnets(context.Context) ([]cloud.Subnet, error) { return nil, nil }
func (p *fakeHuaweiProvider) ListSecurityGroups(context.Context) ([]cloud.SecurityGroup, error) {
	return nil, nil
}
func (p *fakeHuaweiProvider) ListLoadBalancers(context.Context) ([]cloud.LoadBalancer, error) {
	return nil, nil
}
func (p *fakeHuaweiProvider) ListEIPs(context.Context) ([]cloud.EIP, error) { return nil, nil }
func (p *fakeHuaweiProvider) ListBuckets(context.Context) ([]cloud.Bucket, error) {
	return []cloud.Bucket{{Provider: cloud.ProviderHuawei, Name: "obs-hw-bucket", Region: p.region, SizeBytes: 2048}}, nil
}
func (p *fakeHuaweiProvider) QueryMetrics(context.Context, cloud.MetricQuery) ([]cloud.MetricSeries, error) {
	return []cloud.MetricSeries{{
		ResourceID: "ecs-hw-1",
		Metric:     cloud.MetricCPU,
		Points:     []cloud.MetricPoint{{Timestamp: time.Unix(1700000000, 0), Value: 22.5}},
	}}, nil
}

func TestHuaweiSyncCollector_RedactsTokensAndReportsSupplements(t *testing.T) {
	var logs []string
	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: "HW-AK-SECRET", SecretKey: "HW-SK-SECRET",
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderHuawei: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				if opts.Logf != nil {
					opts.Logf("X-Auth-Token: MY-SUPER-SECRET-TOKEN\nAK=%s", creds.AccessKey)
				}
				return &fakeHuaweiProvider{region: creds.Region}, nil
			},
		},
		Logf: func(format string, args ...any) {
			logs = append(logs, format)
		},
	})

	req := executor.Request{Target: "huawei:cn-north-4", CredentialAlias: "hw-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 || res.Hosts[0].Source != "cloud_api" || res.Hosts[0].IP != "10.20.0.10" {
		t.Fatalf("unexpected host result: %+v", res.Hosts)
	}
	var doc map[string]any
	if err := json.Unmarshal(res.Hosts[0].PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	supps, _ := doc["supplements"].([]any)
	if len(supps) != 1 {
		t.Fatalf("expected 1 supplement (Telescope), got %+v", doc["supplements"])
	}
	for _, l := range logs {
		if strings.Contains(l, "MY-SUPER-SECRET-TOKEN") || strings.Contains(l, "HW-SK-SECRET") {
			t.Fatalf("sensitive token leaked in logs: %s", l)
		}
	}
}

func TestRedact_XAuthToken(t *testing.T) {
	in := "request failed: X-Auth-Token: eyJhbGciOiJ-SECRET\nnext=ok"
	out := cloud.Redact(in)
	if strings.Contains(out, "eyJhbGciOiJ-SECRET") || !strings.Contains(out, cloud.RedactedPlaceholder) {
		t.Fatalf("expected X-Auth-Token redacted, got %q", out)
	}
}
