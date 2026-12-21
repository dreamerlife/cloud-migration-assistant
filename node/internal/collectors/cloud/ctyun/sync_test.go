package ctyun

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
				"totalCount": 1,
				"results": []map[string]any{{
					"instanceID":   "ct-ecs-1",
					"instanceName": "ct-app-1",
					"privateIP":    "10.40.0.10",
					"osType":       1,
					"flavor":       map[string]any{"flavorCPU": 4, "flavorRAM": 8},
				}},
			})), nil
		case strings.Contains(p, "/v4/ebs/list-ebs"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"diskList": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/vpc/new-list-subnet"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"subnets": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/vpc/new-list"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"vpcs": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/vpc/new-query-security-groups"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"securityGroups": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/elb/list-loadbalancer"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"elbs": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/eip/list"):
			return jsonResp(http.StatusOK, envelope(map[string]any{"eips": []any{}, "totalCount": 0})), nil
		case strings.Contains(p, "/v4/oss/list-buckets"):
			return jsonResp(http.StatusForbidden, map[string]any{
				"statusCode": 900,
				"errorCode":  "RegionNotOrdered",
				"message":    "ZOS not ordered for AK=" + ak + " SK=" + sk,
				"requestID":  "req-zos-1",
			}), nil
		case strings.Contains(p, "/v4/monitor/query-history-metric-data") || strings.Contains(p, "/v4/monitor/query-metric") || strings.Contains(p, "monitor"):
			var body map[string]any
			_ = json.Unmarshal(rawBody, &body)
			if dims, ok := body["dimensions"].([]any); ok && len(dims) > 0 {
				if dm, ok := dims[0].(map[string]any); ok && dm["name"] == "uuid" {
					sawUUIDDim = true
				}
			}
			return jsonResp(http.StatusOK, envelope(map[string]any{
				"result": []map[string]any{{
					"itemList": []map[string]any{{
						"samplingTime": time.Unix(1700000000, 0).UnixMilli(),
						"value":        12.5,
					}},
				}},
			})), nil
		default:
			return jsonResp(http.StatusOK, envelope(map[string]any{})), nil
		}
	})}

	collector := cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: fakeCredLookup{cred: cloud.Credential{
			Type: "cloud_ak_sk", AccessKey: ak, SecretKey: sk,
		}},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderCtyun: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				fOpts := fastOptions(mt)
				fOpts.Logf = opts.Logf
				return New(creds, fOpts)
			},
		},
		Logf: func(format string, args ...any) {
			logs = append(logs, fmt.Sprintf(format, args...))
		},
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
		t.Logf("note: monitor endpoint path was not hit with uuid dim (mock matched default or no monitor items)")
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
	supps, _ := doc["supplements"].([]any)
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
		t.Fatalf("expected both customer_import and host_collect supplements, got %+v", supps)
	}
}
