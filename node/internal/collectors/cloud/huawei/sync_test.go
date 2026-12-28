package huawei

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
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
func (p *fakeHuaweiProvider) Region() string           { return p.region }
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
	return []cloud.Bucket{{Provider: cloud.ProviderHuawei, Name: "obs-hw-bucket", Region: p.region, SizeBytes: cloud.Int64Ptr(2048)}}, nil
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
	in := "request failed: X-Auth-Token: eyJhbGciOiJ-SECRET\r\nnext=ok"
	out := cloud.Redact(in)
	if strings.Contains(out, "eyJhbGciOiJ-SECRET") || !strings.Contains(out, cloud.RedactedPlaceholder) {
		t.Fatalf("expected X-Auth-Token header redacted, got %q", out)
	}
	query := "https://ces.cn-north-4.myhuaweicloud.com/?x-auth-token=QUERY-SECRET&namespace=SYS.ECS"
	out = cloud.Redact(query)
	if strings.Contains(out, "QUERY-SECRET") || !strings.Contains(out, "namespace=SYS.ECS") {
		t.Fatalf("expected X-Auth-Token query redacted, got %q", out)
	}
}

func TestHuaweiSyncCollector_EndToEndWithMockTransport(t *testing.T) {
	var logs []string
	mt := &mockTransport{handler: func(req *http.Request, body []byte) (*http.Response, error) {
		path := req.URL.Path
		switch {
		case strings.Contains(path, "/cloudservers/detail"):
			return jsonResp(200, map[string]any{"count": 1, "servers": []map[string]any{{
				"id": "s-1", "name": "hw-app-1", "status": "ACTIVE",
				"OS-EXT-AZ:availability_zone": "cn-north-4a",
				"flavor":                      map[string]any{"name": "s6.large.2", "vcpus": "4", "ram": "8192"},
				"metadata":                    map[string]any{"os_name": "EulerOS 2.0"},
				"addresses": map[string]any{"fixed": []map[string]any{
					{"addr": "10.20.0.10", "version": "4", "OS-EXT-IPS:type": "fixed"}}},
				"security_groups":    []map[string]any{{"id": "sg-1", "name": "default"}},
				"network_interfaces": []map[string]any{{"subnet_id": "sub-1"}},
			}}}), nil
		case strings.Contains(path, "/cloudvolumes/detail"):
			return jsonResp(200, map[string]any{"count": 1, "volumes": []map[string]any{{
				"id": "vol-1", "name": "data", "status": "available", "size": 100, "volume_type": "SSD",
			}}}), nil
		case strings.Contains(path, "/vpcs"):
			return jsonResp(200, map[string]any{"vpcs": []map[string]any{{
				"id": "vpc-hw-1", "name": "hw-vpc", "cidr": "10.20.0.0/16", "status": "OK",
			}}}), nil
		case strings.Contains(path, "/subnets"):
			return jsonResp(200, map[string]any{"subnets": []map[string]any{{
				"id": "sub-1", "name": "sub", "vpc_id": "vpc-hw-1", "cidr": "10.20.1.0/24",
			}}}), nil
		case strings.Contains(path, "/security-groups"):
			return jsonResp(403, map[string]any{"error_code": "APIGW.0301",
				"error_message": "denied X-Auth-Token: SECRET-TOKEN-VALUE sk=HW-SK-END2END"}), nil
		case strings.Contains(path, "/elb/loadbalancers"):
			return jsonResp(200, map[string]any{"loadbalancers": []map[string]any{{
				"id": "lb-1", "name": "web", "provisioning_status": "ACTIVE", "vip_address": "10.20.1.10",
			}}, "page_info": map[string]any{"next_marker": "", "current_count": 1}}), nil
		case strings.Contains(path, "/publicips"):
			if !strings.Contains(req.URL.Host, "vpc.") {
				t.Fatalf("huawei EIP must use vpc endpoint, got %s", req.URL.Host)
			}
			return jsonResp(200, map[string]any{"publicips": []map[string]any{{
				"id": "eip-1", "public_ip_address": "1.2.3.4", "status": "ACTIVE", "bandwidth_size": 100,
			}}}), nil
		case strings.Contains(req.URL.RawQuery, "storageinfo"):
			return xmlResp(200, `<GetBucketStorageInfoResult><Location>cn-north-4</Location><Bucket>obs-hw-bucket</Bucket><Size>2048</Size><ObjectNumber>20</ObjectNumber></GetBucketStorageInfoResult>`), nil
		case strings.Contains(req.URL.Host, "obs."):
			return xmlResp(200, `<ListAllMyBucketsResult><Owner><ID>1</ID></Owner><Buckets><Bucket><Name>obs-hw-bucket</Name><Location>cn-north-4</Location></Bucket></Buckets></ListAllMyBucketsResult>`), nil
		case req.URL.Query().Get("metric_name") != "":
			return jsonResp(200, map[string]any{"metric_name": req.URL.Query().Get("metric_name"),
				"datapoints": []map[string]any{{"timestamp": 1700000000000, "average": 12.5}}}), nil
		default:
			t.Fatalf("unexpected request: %s %s", req.Method, req.URL.String())
			return nil, nil
		}
	}}
	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: "HW-AK-END2END", SecretKey: "HW-SK-END2END",
			ProjectID: "proj-0001",
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderHuawei: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return New(creds, opts)
			},
		},
		ProviderOptions: fastOptions(mt),
		Logf:            func(format string, args ...any) { logs = append(logs, fmt.Sprintf(format, args...)) },
	})
	req := executor.Request{Target: "huawei:cn-north-4", CredentialAlias: "hw-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 || res.Hosts[0].IP != "10.20.0.10" || res.Hosts[0].Source != "cloud_api" {
		t.Fatalf("unexpected hosts: %+v", res.Hosts)
	}
	payload := string(res.Hosts[0].PayloadJSON)
	for _, leaked := range []string{"SECRET-TOKEN-VALUE", "HW-SK-END2END", "HW-AK-END2END"} {
		if strings.Contains(payload, leaked) {
			t.Fatalf("sensitive value %q leaked into host payload: %s", leaked, payload)
		}
	}
	var doc map[string]any
	if err := json.Unmarshal(res.Hosts[0].PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	resources, _ := doc["cloud_resources"].(map[string]any)
	if disks, _ := resources["disks"].([]any); len(disks) != 1 {
		t.Fatalf("expected 1 disk, got %+v", resources["disks"])
	}
	if vpcs, _ := resources["vpcs"].([]any); len(vpcs) != 1 {
		t.Fatalf("expected 1 vpc, got %+v", resources["vpcs"])
	}
	if lbs, _ := resources["load_balancers"].([]any); len(lbs) != 1 {
		t.Fatalf("expected 1 load balancer, got %+v", resources["load_balancers"])
	}
	if eips, _ := resources["eips"].([]any); len(eips) != 1 {
		t.Fatalf("expected 1 eip, got %+v", resources["eips"])
	}
	buckets, _ := resources["buckets"].([]any)
	if len(buckets) != 1 {
		t.Fatalf("expected 1 bucket, got %+v", resources["buckets"])
	}
	bucket, _ := buckets[0].(map[string]any)
	if bucket["object_count"] == nil && bucket["objectCount"] == nil {
		t.Fatalf("expected OBS bucket stats in payload: %+v", bucket)
	}
	supps, _ := doc["supplements"].([]any)
	if len(supps) == 0 {
		t.Fatalf("expected ADR-13 supplements, got %+v", doc["supplements"])
	}
	cloudErrs, _ := doc["cloud_errors"].(map[string]any)
	if _, ok := cloudErrs["security_group"]; !ok {
		t.Fatalf("expected security_group error in payload, got %+v", cloudErrs)
	}
	if len(res.Metrics) == 0 {
		t.Fatal("expected CES metric points from sync")
	}
	for _, m := range res.Metrics {
		if m.GetHostIp() != "10.20.0.10" {
			t.Fatalf("unexpected metric host: %+v", m)
		}
	}
	for _, l := range logs {
		for _, leaked := range []string{"SECRET-TOKEN-VALUE", "HW-SK-END2END", "HW-AK-END2END"} {
			if strings.Contains(l, leaked) {
				t.Fatalf("sensitive value %q leaked in logs: %s", leaked, l)
			}
		}
	}
}
