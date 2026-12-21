package tencent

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

type fakeTencentProvider struct {
	region string
}

func (p *fakeTencentProvider) Name() cloud.ProviderKind { return cloud.ProviderTencent }
func (p *fakeTencentProvider) Region() string           { return p.region }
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

func TestTencentSyncCollector_EndToEndWithMockTransport(t *testing.T) {
	var logs []string
	mt := &mockTransport{handler: func(req *http.Request, body []byte) (*http.Response, error) {
		action := actionOf(req, body)
		switch action {
		case "DescribeInstances":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"InstanceSet": []map[string]any{{
					"InstanceId": "ins-tc-1", "InstanceName": "tc-web-1", "InstanceState": "RUNNING",
					"CPU": 4, "Memory": 8, "OsName": "TencentOS Server 3.1",
					"Placement":           map[string]any{"Zone": "ap-guangzhou-3"},
					"VirtualPrivateCloud": map[string]any{"VpcId": "vpc-tc-1", "SubnetId": "subnet-tc-1"},
					"PrivateIpAddresses":  []string{"10.30.0.5"},
					"SecurityGroupIds":    []string{"sg-tc-1"},
				}},
			}}), nil
		case "DescribeDisks":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"DiskSet": []map[string]any{{"DiskId": "disk-tc-1", "DiskName": "sys", "DiskSize": 50,
					"DiskType": "CLOUD_SSD", "DiskState": "ATTACHED", "InstanceId": "ins-tc-1"}},
			}}), nil
		case "DescribeVpcs":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"VpcSet": []map[string]any{{"VpcId": "vpc-tc-1", "VpcName": "tc-vpc", "CidrBlock": "10.30.0.0/16"}},
			}}), nil
		case "DescribeSubnets":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"SubnetSet": []map[string]any{{"SubnetId": "subnet-tc-1", "SubnetName": "sub",
					"VpcId": "vpc-tc-1", "CidrBlock": "10.30.1.0/24", "Zone": "ap-guangzhou-3"}},
			}}), nil
		case "DescribeSecurityGroups":
			// 模拟鉴权错误响应携带敏感值：脱敏后进入 cloud_errors，不得泄露到 payload/日志
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"Error": map[string]any{"Code": "AuthFailure.SignatureFailure",
					"Message": "bad Authorization: TC3-HMAC-SHA256 CREDENTIAL-SECRET AKID-END2END SK=TC-SK-END2END"},
				"RequestId": "r",
			}}), nil
		case "DescribeLoadBalancers":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"LoadBalancerSet": []map[string]any{{"LoadBalancerId": "lb-tc-1", "LoadBalancerName": "web",
					"LoadBalancerType": "OPEN", "LoadBalancerVips": []string{"1.2.3.4"}, "Status": 1}},
			}}), nil
		case "DescribeAddresses":
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"TotalCount": 1, "RequestId": "r",
				"AddressSet": []map[string]any{{"AddressId": "eip-tc-1", "AddressName": "e1",
					"AddressStatus": "BIND", "AddressIp": "1.2.3.4", "Bandwidth": 10}},
			}}), nil
		case "GetMonitorData":
			var reqBody map[string]any
			_ = json.Unmarshal(body, &reqBody)
			metricName, _ := reqBody["MetricName"].(string)
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"Period": 3600, "MetricName": metricName, "RequestId": "r",
				"DataPoints": []map[string]any{{
					"Dimensions": []map[string]any{{"Name": "InstanceId", "Value": "ins-tc-1"}},
					"Timestamps": []float64{1700000000},
					"Values":     []float64{21.5},
				}},
			}}), nil
		default:
			if strings.Contains(req.URL.Host, "cos.myqcloud.com") {
				return xmlResp(200, `<ListAllMyBucketsResult><Owner><ID>1</ID></Owner><Buckets>
<Bucket><Name>cos-tc-bucket-1250000</Name><Location>ap-guangzhou</Location><CreationDate>2026-01-01T00:00:00Z</CreationDate></Bucket>
</Buckets></ListAllMyBucketsResult>`), nil
			}
			t.Fatalf("unexpected request: %s %s", req.Method, req.URL.String())
			return nil, nil
		}
	}}
	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: "AKID-END2END", SecretKey: "TC-SK-END2END",
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderTencent: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return New(creds, opts)
			},
		},
		ProviderOptions: fastOptions(mt),
		Logf:            func(format string, args ...any) { logs = append(logs, fmt.Sprintf(format, args...)) },
	})
	req := executor.Request{Target: "tencent:ap-guangzhou", CredentialAlias: "tc-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 || res.Hosts[0].IP != "10.30.0.5" || res.Hosts[0].Source != "cloud_api" {
		t.Fatalf("unexpected hosts: %+v", res.Hosts)
	}
	payload := string(res.Hosts[0].PayloadJSON)
	for _, leaked := range []string{"CREDENTIAL-SECRET", "AKID-END2END", "TC-SK-END2END"} {
		if strings.Contains(payload, leaked) {
			t.Fatalf("sensitive value %q leaked into host payload: %s", leaked, payload)
		}
	}
	var doc map[string]any
	if err := json.Unmarshal(res.Hosts[0].PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	resources, _ := doc["cloud_resources"].(map[string]any)
	for _, key := range []string{"disks", "vpcs", "subnets", "load_balancers", "eips", "buckets"} {
		items, _ := resources[key].([]any)
		if len(items) != 1 {
			t.Fatalf("expected 1 %s, got %+v", key, resources[key])
		}
	}
	supps, _ := doc["supplements"].([]any)
	foundCustomerImport, foundHostCollect := false, false
	for _, raw := range supps {
		m, _ := raw.(map[string]any)
		if m["fallback"] == "customer_import" {
			foundCustomerImport = true
		}
		if m["fallback"] == "host_collect" {
			foundHostCollect = true
		}
	}
	if !foundCustomerImport || !foundHostCollect {
		t.Fatalf("expected COS customer_import + monitor host_collect supplements, got %+v", supps)
	}
	cloudErrs, _ := doc["cloud_errors"].(map[string]any)
	if _, ok := cloudErrs["security_group"]; !ok {
		t.Fatalf("expected security_group error in payload, got %+v", cloudErrs)
	}
	if len(res.Metrics) == 0 {
		t.Fatal("expected monitor metric points from sync")
	}
	foundCPU := false
	for _, m := range res.Metrics {
		if m.GetHostIp() != "10.30.0.5" {
			t.Fatalf("unexpected metric host: %+v", m)
		}
		if m.GetMetric() == "cpu" {
			foundCPU = true
		}
	}
	if !foundCPU {
		t.Fatalf("expected BaseCpuUsage mapped to cpu metric, got %+v", res.Metrics)
	}
	for _, l := range logs {
		for _, leaked := range []string{"CREDENTIAL-SECRET", "AKID-END2END", "TC-SK-END2END"} {
			if strings.Contains(l, leaked) {
				t.Fatalf("sensitive value %q leaked in logs: %s", leaked, l)
			}
		}
	}
}
