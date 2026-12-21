package ctyun

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"testing"

	"cma/node/internal/collectors/cloud"
	"cma/node/internal/executor"
)

type fakeCredLookup struct {
	cred cloud.Credential
}

func (f fakeCredLookup) Lookup(string) (cloud.Credential, error) {
	return f.cred, nil
}

// TestCtyunSyncCollector_ZOSRegionNotOrderedAndRedaction 端到端验证天翼云同步（真实 ctyun.New + mock Transport）：
// 资源池实例/云盘/VPC/子网/安全组/ELB/EIP 与 14 天监控入库，ZOS 未开通（RegionNotOrdered）仅记入错误与缺失项不中断其他资源，
// 监控维度键为 uuid，错误与日志中的 AK/SK 完全脱敏。
func TestCtyunSyncCollector_ZOSRegionNotOrderedAndRedaction(t *testing.T) {
	ak := strings.Repeat("A", 32)
	sk := strings.Repeat("B", 32)
	var logs []string
	var sawUUIDDim bool

	mt := &mockTransport{handler: roundTripFunc(func(req *http.Request, rawBody []byte) (*http.Response, error) {
		p := req.URL.Path
		switch {
		case strings.Contains(p, "/v4/ecs/list-instances"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"currentCount": 1, "totalCount": 1, "totalPage": 1,
				"results": []map[string]any{{
					"instanceID": "ct-ecs-1", "instanceName": "ct-app-1", "instanceStatus": "active",
					"azName": "az1", "vpcID": "vpc-ct-1", "privateIP": "10.40.0.10",
					"flavor":          map[string]any{"flavorCPU": "4", "flavorRAM": 8192, "flavorName": "s4.large"},
					"image":           map[string]any{"imageName": "CentOS 7.9"},
					"secGroupList":    []map[string]any{{"securityGroupID": "sg-ct-1", "securityGroupName": "default"}},
					"networkCardList": []map[string]any{{"subnetID": "subnet-ct-1", "IPv4Address": "10.40.0.10"}},
				}},
			})), nil
		case strings.Contains(p, "/v4/ebs/list-ebs"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"diskList": []map[string]any{{
					"diskID": "disk-ct-1", "diskName": "data", "diskSize": 100, "diskType": "SSD",
					"diskStatus": "attached", "instanceID": "ct-ecs-1", "azName": "az1",
				}},
			})), nil
		case strings.Contains(p, "/v4/vpc/new-list-subnet"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"subnets": []map[string]any{{
					"subnetID": "subnet-ct-1", "name": "sub", "vpcID": "vpc-ct-1", "CIDR": "10.40.1.0/24",
					"availableIPCount": 250, "availabilityZones": []string{"az1"},
				}},
			})), nil
		case strings.Contains(p, "/v4/vpc/new-list"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"vpcs": []map[string]any{{"vpcID": "vpc-ct-1", "name": "ct-vpc", "CIDR": "10.40.0.0/16"}},
			})), nil
		case strings.Contains(p, "/v4/vpc/new-query-security-groups"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"securityGroups": []map[string]any{{"id": "sg-ct-1", "securityGroupName": "default",
					"vpcID": "vpc-ct-1", "description": "desc"}},
				"currentCount": 1, "totalCount": 1, "totalPage": 1,
			})), nil
		case strings.Contains(p, "/v4/elb/list-loadbalancer"):
			return jsonResp(http.StatusOK, envelope([]map[string]any{{
				"ID": "lb-ct-1", "name": "web", "azName": "az1", "vpcID": "vpc-ct-1",
				"privateIpAddress": "10.40.0.20",
				"eipInfo":          []map[string]any{{"eipID": "eip-ct-1", "eipAddress": "1.2.3.4", "bandwidth": 10}},
			}})), nil
		case strings.Contains(p, "/v4/eip/list"):
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"eips": []map[string]any{{
					"ID": "eip-ct-1", "name": "e1", "eipAddress": "1.2.3.4", "associationID": "ct-ecs-1",
					"associationType": "ECS", "bandwidth": "10", "status": "ACTIVE",
				}},
				"currentCount": 1, "totalCount": 1, "totalPage": 1,
			})), nil
		case strings.Contains(p, "/v4/oss/list-buckets"):
			// 资源池未开通 ZOS：返回 RegionNotOrdered，错误信息含 AK/SK 用于验证脱敏
			return jsonResp(http.StatusForbidden, map[string]any{
				"statusCode": 900,
				"errorCode":  "RegionNotOrdered",
				"message":    "ZOS not ordered for AK=" + ak + " SK=" + sk,
				"requestID":  "req-zos-1",
			}), nil
		case strings.Contains(p, "/v4.2/monitor/query-history-metric-data"):
			var body map[string]any
			_ = json.Unmarshal(rawBody, &body)
			if dims, ok := body["dimensions"].([]any); ok && len(dims) > 0 {
				if dm, ok := dims[0].(map[string]any); ok && dm["name"] == "uuid" {
					sawUUIDDim = true
				}
			}
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"itemList": []map[string]any{{
					"itemName": "cpu_util", "itemUnit": "%",
					"itemData": []map[string]any{{"timestamp": 1700000000, "value": 12.5}},
				}},
			})), nil
		default:
			t.Fatalf("unexpected request: %s %s", req.Method, req.URL.String())
			return nil, nil
		}
	})}

	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: ak, SecretKey: sk,
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderCtyun: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return New(creds, opts)
			},
		},
		ProviderOptions: fastOptions(mt),
		Logf:            func(format string, args ...any) { logs = append(logs, fmt.Sprintf(format, args...)) },
	})

	req := executor.Request{Target: "ctyun:200000001790", CredentialAlias: "ct-ro", PerfDays: 14}
	sess, err := collector.Open(context.Background(), req)
	if err != nil {
		t.Fatalf("Open failed: %v", err)
	}
	defer func() { _ = sess.Close() }()

	res, err := collector.Collect(context.Background(), req, sess, nil)
	if err != nil {
		t.Fatalf("Collect failed: %v", err)
	}
	if len(res.Hosts) != 1 || res.Hosts[0].Source != "cloud_api" || res.Hosts[0].IP != "10.40.0.10" {
		t.Fatalf("unexpected host result: %+v", res.Hosts)
	}
	if !sawUUIDDim {
		t.Fatal("expected monitor query with uuid dimension")
	}
	if len(res.Metrics) == 0 {
		t.Fatal("expected monitor metric points from sync")
	}
	foundCPU := false
	for _, m := range res.Metrics {
		if m.GetHostIp() != "10.40.0.10" {
			t.Fatalf("unexpected metric host: %+v", m)
		}
		if m.GetMetric() == "cpu" {
			foundCPU = true
		}
	}
	if !foundCPU {
		t.Fatalf("expected cpu metric, got %+v", res.Metrics)
	}

	payloadStr := string(res.Hosts[0].PayloadJSON)
	if strings.Contains(payloadStr, ak) || strings.Contains(payloadStr, sk) {
		t.Fatalf("credentials leaked into host payload: %s", payloadStr)
	}
	for _, l := range logs {
		if strings.Contains(l, ak) || strings.Contains(l, sk) {
			t.Fatalf("credentials leaked into logs: %s", l)
		}
	}

	var doc map[string]any
	if err := json.Unmarshal(res.Hosts[0].PayloadJSON, &doc); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	resources, _ := doc["cloud_resources"].(map[string]any)
	for _, key := range []string{"disks", "vpcs", "subnets", "security_groups", "load_balancers", "eips"} {
		items, _ := resources[key].([]any)
		if len(items) != 1 {
			t.Fatalf("expected 1 %s, got %+v", key, resources[key])
		}
	}
	cloudErrs, _ := doc["cloud_errors"].(map[string]any)
	if _, ok := cloudErrs["bucket"]; !ok {
		t.Fatalf("expected bucket error for unordered ZOS, got %+v", cloudErrs)
	}
	supps, _ := doc["supplements"].([]any)
	foundCustomerImport, foundHostCollect := false, false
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
		t.Fatalf("expected both customer_import and host_collect supplements, got %+v", supps)
	}
}
