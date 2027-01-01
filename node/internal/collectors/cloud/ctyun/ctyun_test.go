package ctyun

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ctyunsdk "github.com/ctyun-it/ctyun-sdk-go/ctyun-sdk-core"

	"cma/node/internal/collectors/cloud"
)

type roundTripFunc func(req *http.Request, body []byte) (*http.Response, error)

type mockTransport struct {
	mu       sync.Mutex
	requests []recordedRequest
	handler  roundTripFunc
}

type recordedRequest struct {
	Method string
	URL    string
	Header http.Header
	Body   string
}

func (m *mockTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	var body []byte
	if req.Body != nil {
		body, _ = io.ReadAll(req.Body)
		_ = req.Body.Close()
	}
	m.mu.Lock()
	m.requests = append(m.requests, recordedRequest{
		Method: req.Method,
		URL:    req.URL.String(),
		Header: req.Header.Clone(),
		Body:   string(body),
	})
	m.mu.Unlock()
	resp, err := m.handler(req, body)
	if resp != nil && resp.Request == nil {
		resp.Request = req
	}
	return resp, err
}

func (m *mockTransport) count() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.requests)
}

func (m *mockTransport) request(i int) recordedRequest {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.requests[i]
}

func headerValue(h http.Header, key string) string {
	for k, vals := range h {
		if strings.EqualFold(k, key) && len(vals) > 0 {
			return vals[0]
		}
	}
	return ""
}

func jsonResp(status int, v any) *http.Response {
	b, _ := json.Marshal(v)
	return &http.Response{
		StatusCode: status,
		Status:     fmt.Sprintf("%d %s", status, http.StatusText(status)),
		Header:     http.Header{"Content-Type": []string{"application/json"}},
		Body:       io.NopCloser(strings.NewReader(string(b))),
	}
}

func envelope(returnObj any) map[string]any {
	return map[string]any{
		"statusCode":  800,
		"errorCode":   "SUCCESS",
		"message":     "success",
		"description": "ok",
		"requestID":   "req-1",
		"returnObj":   returnObj,
	}
}

func fastOptions(rt http.RoundTripper) cloud.Options {
	var mu sync.Mutex
	now := time.Unix(1000000, 0)
	return cloud.Options{
		HTTPClient: &http.Client{Transport: rt},
		LimiterHooks: cloud.LimiterFactory{
			Now: func() time.Time { mu.Lock(); defer mu.Unlock(); return now },
			Sleep: func(ctx context.Context, d time.Duration) error {
				mu.Lock()
				now = now.Add(d)
				mu.Unlock()
				return ctx.Err()
			},
		},
		Retry: cloud.RetryPolicy{
			MaxRetries:  3,
			BaseBackoff: time.Millisecond,
			MaxBackoff:  2 * time.Millisecond,
			Sleep:       func(context.Context, time.Duration) error { return nil },
		},
	}
}

func testCreds() cloud.Credentials {
	return cloud.Credentials{
		Provider:  cloud.ProviderCtyun,
		AccessKey: strings.Repeat("A", 32),
		SecretKey: strings.Repeat("B", 32),
		Region:    "200000002401",
	}
}

func newTestProvider(t *testing.T, handler roundTripFunc) (*Provider, *mockTransport) {
	t.Helper()
	mt := &mockTransport{handler: handler}
	p, err := New(testCreds(), fastOptions(mt))
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	return p, mt
}

func TestNewValidation(t *testing.T) {
	if _, err := New(cloud.Credentials{Provider: cloud.ProviderCtyun}, cloud.Options{}); err == nil {
		t.Fatal("expected missing creds")
	}
	creds := testCreds()
	creds.Provider = cloud.ProviderAliyun
	if _, err := New(creds, cloud.Options{}); err == nil {
		t.Fatal("expected provider mismatch")
	}
	short := testCreds()
	short.AccessKey = "short-ak"
	short.SecretKey = "short-sk"
	if _, err := New(short, fastOptions(&mockTransport{handler: func(*http.Request, []byte) (*http.Response, error) {
		return jsonResp(200, envelope(nil)), nil
	}})); err == nil {
		t.Fatal("expected invalid credential format error")
	} else if strings.Contains(err.Error(), "short-ak") || strings.Contains(err.Error(), "short-sk") {
		t.Fatalf("credential leaked in error: %v", err)
	}
	p, err := New(testCreds(), fastOptions(&mockTransport{handler: func(*http.Request, []byte) (*http.Response, error) {
		return jsonResp(200, envelope(nil)), nil
	}}))
	if err != nil {
		t.Fatal(err)
	}
	if p.Name() != cloud.ProviderCtyun || p.Region() != "200000002401" {
		t.Fatal("metadata mismatch")
	}
}

func TestEOPSignMatchesOfficialSDK(t *testing.T) {
	ak := strings.Repeat("A", 32)
	sk := strings.Repeat("B", 32)
	cred, err := ctyunsdk.NewCredential(ak, sk)
	if err != nil {
		t.Fatal(err)
	}
	tim := time.Date(2026, 12, 15, 10, 20, 30, 0, cstZone)
	eopDate := tim.Format("20060102T150405Z")
	query := "a=1&b=two"
	body := []byte(`{"x":1}`)
	reqID := "req-123"
	want := ctyunsdk.GetSign(query, body, tim, reqID, *cred)
	got := eopSign(query, body, eopDate, reqID, ak, sk)
	if got != want {
		t.Fatalf("signature mismatch:\n got=%s\nwant=%s", got, want)
	}
	if !strings.HasPrefix(got, ak+" Headers=ctyun-eop-request-id;eop-date Signature=") {
		t.Fatalf("unexpected signature format: %s", got)
	}
}

func TestListInstancesPaginationAndMapping(t *testing.T) {
	var calls int32
	ak := testCreds().AccessKey
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if !strings.HasSuffix(req.URL.Path, "/v4/ecs/list-instances") {
			t.Fatalf("unexpected path: %s", req.URL.Path)
		}
		if headerValue(req.Header, "Eop-Authorization") == "" || headerValue(req.Header, "Eop-date") == "" || headerValue(req.Header, "ctyun-eop-request-id") == "" {
			t.Fatalf("missing EOP headers: %v", req.Header)
		}
		if !strings.HasPrefix(headerValue(req.Header, "Eop-Authorization"), ak+" Headers=ctyun-eop-request-id;eop-date Signature=") {
			t.Fatalf("unexpected authorization header")
		}
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			results := make([]map[string]any, 0, 50)
			for i := 0; i < 50; i++ {
				results = append(results, map[string]any{"instanceID": fmt.Sprintf("i-%03d", i)})
			}
			return jsonResp(200, envelope(map[string]any{
				"currentCount": 50, "totalCount": 51, "totalPage": 2, "results": results,
			})), nil
		}
		return jsonResp(200, envelope(map[string]any{
			"currentCount": 1, "totalCount": 51, "totalPage": 2,
			"results": []map[string]any{{
				"instanceID": "i-050", "instanceName": "web", "instanceStatus": "active", "azName": "az1",
				"createdTime": "2026-01-02T03:04:05Z", "vpcID": "vpc-1", "privateIP": "10.0.0.5", "floatingIp": "1.2.3.4",
				"fixedIpList": []string{"10.0.0.5", "10.0.0.6"}, "subnetIDList": []string{"subnet-1"},
				"flavor":          map[string]any{"flavorCPU": "4", "flavorRAM": 8192, "flavorName": "s4.large"},
				"image":           map[string]any{"imageID": "img-1", "imageName": "CentOS 7"},
				"secGroupList":    []map[string]any{{"securityGroupID": "sg-1", "securityGroupName": "default"}},
				"networkCardList": []map[string]any{{"IPv4Address": "10.0.0.5", "subnetID": "subnet-1"}},
			}},
		})), nil
	})
	insts, err := p.ListInstances(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(insts) != 51 || mt.count() != 2 {
		t.Fatalf("len=%d calls=%d", len(insts), mt.count())
	}
	last := insts[50]
	if last.ID != "i-050" || last.Name != "web" || last.VCPUs != 4 || last.MemoryMB != 8192 || last.InstanceType != "s4.large" ||
		last.OSName != "CentOS 7" || last.Zone != "az1" || last.VPCID != "vpc-1" || last.SubnetID != "subnet-1" ||
		len(last.PrivateIPs) != 2 || len(last.PublicIPs) != 1 || last.SecurityGroupIDs[0] != "sg-1" || last.CreatedAt.Year() != 2026 {
		t.Fatalf("mapping mismatch: %+v", last)
	}
}

func TestListDisksAndNetworkResources(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		switch {
		case strings.HasSuffix(req.URL.Path, "/v4/ebs/list-ebs"):
			return jsonResp(200, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"diskList": []map[string]any{{
					"diskID": "disk-1", "diskName": "data", "diskSize": 100, "diskType": "SSD",
					"diskStatus": "attached", "createTime": int64(1767225600000), "isEncrypt": true,
					"instanceID": "i-1", "azName": "az1", "provisionedIops": 3000,
				}},
			})), nil
		case strings.HasSuffix(req.URL.Path, "/v4/vpc/new-list"):
			return jsonResp(200, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"vpcs": []map[string]any{{"vpcID": "vpc-1", "name": "prod", "CIDR": "10.0.0.0/16", "description": "d"}},
			})), nil
		case strings.HasSuffix(req.URL.Path, "/v4/vpc/new-list-subnet"):
			return jsonResp(200, envelope(map[string]any{
				"totalPage": 1, "totalCount": 1, "currentCount": 1,
				"subnets": []map[string]any{{
					"subnetID": "subnet-1", "name": "sub", "vpcID": "vpc-1", "CIDR": "10.0.1.0/24",
					"availableIPCount": 250, "availabilityZones": []string{"az1"}, "createAt": "2026-01-01T00:00:00Z",
				}},
			})), nil
		case strings.HasSuffix(req.URL.Path, "/v4/vpc/new-query-security-groups"):
			return jsonResp(200, envelope(map[string]any{
				"securityGroups": []map[string]any{{
					"id": "sg-1", "securityGroupName": "default", "vpcID": "vpc-1",
					"description": "desc", "creationTime": "2026-01-01T00:00:00Z",
				}},
				"currentCount": 1, "totalCount": 1, "totalPage": 1,
			})), nil
		case strings.HasSuffix(req.URL.Path, "/v4/eip/list"):
			return jsonResp(200, envelope(map[string]any{
				"eips": []map[string]any{{
					"ID": "eip-1", "name": "e1", "eipAddress": "1.2.3.4", "associationID": "i-1",
					"associationType": "ECS", "bandwidth": "10", "status": "ACTIVE", "createdAt": "2026-01-01T00:00:00Z",
				}},
				"currentCount": 1, "totalCount": 1, "totalPage": 1,
			})), nil
		case strings.HasSuffix(req.URL.Path, "/v4/elb/list-loadbalancer"):
			return jsonResp(200, envelope([]map[string]any{{
				"ID": "lb-1", "name": "web", "azName": "az1", "vpcID": "vpc-1", "privateIpAddress": "10.0.0.8",
				"ipv6Address": "", "eipInfo": []map[string]any{{"eipID": "eip-1", "eipAddress": "1.2.3.4", "bandwidth": 10}},
			}})), nil
		default:
			t.Fatalf("unexpected path: %s", req.URL.Path)
			return nil, nil
		}
	})
	ctx := context.Background()
	disks, err := p.ListDisks(ctx)
	if err != nil || len(disks) != 1 || disks[0].ID != "disk-1" || disks[0].SizeGB != 100 || !disks[0].Encrypted || disks[0].InstanceID != "i-1" || disks[0].CreatedAt.Year() != 2026 {
		t.Fatalf("disks=%+v err=%v", disks, err)
	}
	vpcs, err := p.ListVPCs(ctx)
	if err != nil || len(vpcs) != 1 || vpcs[0].ID != "vpc-1" || vpcs[0].CIDR != "10.0.0.0/16" {
		t.Fatalf("vpcs=%+v err=%v", vpcs, err)
	}
	subnets, err := p.ListSubnets(ctx)
	if err != nil || len(subnets) != 1 || subnets[0].ID != "subnet-1" || subnets[0].AvailableIPs != 250 || subnets[0].Zone != "az1" {
		t.Fatalf("subnets=%+v err=%v", subnets, err)
	}
	sgs, err := p.ListSecurityGroups(ctx)
	if err != nil || len(sgs) != 1 || sgs[0].ID != "sg-1" || sgs[0].VPCID != "vpc-1" || sgs[0].Description != "desc" {
		t.Fatalf("sgs=%+v err=%v", sgs, err)
	}
	eips, err := p.ListEIPs(ctx)
	if err != nil || len(eips) != 1 || eips[0].ID != "eip-1" || eips[0].BandwidthMbs != 10 || eips[0].Status != "ACTIVE" {
		t.Fatalf("eips=%+v err=%v", eips, err)
	}
	lbs, err := p.ListLoadBalancers(ctx)
	if err != nil || len(lbs) != 1 || lbs[0].ID != "lb-1" || lbs[0].Address != "10.0.0.8" || len(lbs[0].Addresses) != 2 {
		t.Fatalf("lbs=%+v err=%v", lbs, err)
	}
}

func TestListBucketsZOS(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if !strings.HasSuffix(req.URL.Path, "/v4/oss/list-buckets") {
			t.Fatalf("unexpected path: %s", req.URL.Path)
		}
		if req.URL.Query().Get("regionID") != "200000002401" || req.URL.Query().Get("pageSize") != "50" {
			t.Fatalf("unexpected query: %s", req.URL.RawQuery)
		}
		return jsonResp(200, envelope(map[string]any{
			"bucketList": []map[string]any{{
				"bucket": "bucket-1", "regionID": "200000002401", "regionName": "长沙42",
				"storageType": "STANDARD", "creationDate": "2026-01-01T00:00:00Z",
			}},
			"bucketTotal": 1, "totalCount": 1, "currentCount": 1, "pageNo": 1, "pageSize": 50,
		})), nil
	})
	buckets, err := p.ListBuckets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(buckets) != 1 || buckets[0].Name != "bucket-1" || buckets[0].StorageClass != "STANDARD" || len(buckets[0].Notes) == 0 {
		t.Fatalf("buckets=%+v", buckets)
	}
}

func TestQueryMetrics(t *testing.T) {
	var gotBody map[string]any
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if !strings.HasSuffix(req.URL.Path, "/v4.2/monitor/query-history-metric-data") {
			t.Fatalf("unexpected path: %s", req.URL.Path)
		}
		_ = json.Unmarshal(body, &gotBody)
		return jsonResp(200, envelope(map[string]any{
			"itemList": []map[string]any{{
				"itemName": "cpu_util", "itemUnit": "%", "itemDesc": "CPU使用率",
				"itemData": []map[string]any{
					{"timestamp": 1700000000, "value": 12.5},
					{"timestamp": 1700003600000, "value": "13.5"},
				},
			}},
		})), nil
	})
	series, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{
		ResourceIDs:   []string{"i-1"},
		Metrics:       []cloud.MetricKind{cloud.MetricCPU},
		Start:         time.Unix(1700000000, 0),
		End:           time.Unix(1700086400, 0),
		PeriodSeconds: 3600,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(series) != 1 || series[0].MetricName != "cpu_util" || len(series[0].Points) != 2 || series[0].Points[0].Value != 12.5 || series[0].Points[1].Value != 13.5 {
		t.Fatalf("series=%+v", series)
	}
	if gotBody["service"] != "ecs" || gotBody["dimension"] != "ecs" || gotBody["period"].(float64) != 3600 {
		t.Fatalf("body mismatch: %v", gotBody)
	}
	if dims0, ok := gotBody["dimensions"].([]any); ok && len(dims0) == 1 {
		if dm, ok := dims0[0].(map[string]any); !ok || dm["name"] != "uuid" {
			t.Fatalf("dimension name mismatch: %v", gotBody["dimensions"])
		}
	} else {
		t.Fatalf("dimensions mismatch: %v", gotBody["dimensions"])
	}
	items, _ := gotBody["itemNameList"].([]any)
	if len(items) != 1 || items[0] != "cpu_util" {
		t.Fatalf("itemNameList mismatch: %v", gotBody["itemNameList"])
	}
	dims, _ := gotBody["dimensions"].([]any)
	if len(dims) != 1 {
		t.Fatalf("dimensions mismatch: %v", gotBody["dimensions"])
	}
	if mt.count() != 1 {
		t.Fatalf("calls=%d", mt.count())
	}
	if _, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{ResourceIDs: []string{"i-1"}, Start: time.Unix(10, 0), End: time.Unix(5, 0)}); err == nil {
		t.Fatal("expected range error")
	}
}

func TestEOPDateHeaderUsesCST(t *testing.T) {
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return jsonResp(200, envelope(map[string]any{"eips": []any{}, "totalPage": 1})), nil
	})
	fixed := time.Date(2026, 12, 15, 1, 2, 3, 0, time.UTC)
	p.eop.now = func() time.Time { return fixed }
	p.eop.reqID = func() string { return "fixed-req-id" }
	if _, err := p.ListEIPs(context.Background()); err != nil {
		t.Fatal(err)
	}
	r := mt.request(0)
	if got := headerValue(r.Header, "Eop-date"); got != "20261215T090203Z" {
		t.Fatalf("Eop-date=%q want CST 20261215T090203Z", got)
	}
	if got := headerValue(r.Header, "ctyun-eop-request-id"); got != "fixed-req-id" {
		t.Fatalf("request id=%q", got)
	}
	if !strings.Contains(headerValue(r.Header, "Eop-Authorization"), "Signature=") {
		t.Fatal("missing signature")
	}
}

func TestRetryAndErrorMapping(t *testing.T) {
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			return jsonResp(429, map[string]any{
				"statusCode": 900, "errorCode": "Openapi.FlowControl.Exceeded",
				"description": "flow limit " + testCreds().SecretKey, "requestID": "req-2",
			}), nil
		}
		return jsonResp(200, envelope(map[string]any{"vpcs": []any{}, "totalPage": 1})), nil
	})
	if _, err := p.ListVPCs(context.Background()); err != nil {
		t.Fatalf("expected retry success: %v", err)
	}
	if calls != 2 {
		t.Fatalf("calls=%d", calls)
	}

	// SDK 返回 statusCode=900 业务错误（不可重试）
	calls = 0
	p2, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(200, map[string]any{
			"statusCode": 900, "errorCode": "Openapi.Parameter.Error",
			"description": "bad param " + testCreds().AccessKey, "message": "bad",
		}), nil
	})
	_, err := p2.ListVPCs(context.Background())
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || apiErr.Retryable || calls != 1 {
		t.Fatalf("expected non-retryable APIError, calls=%d err=%v", calls, err)
	}
	if strings.Contains(err.Error(), testCreds().AccessKey) || strings.Contains(err.Error(), testCreds().SecretKey) {
		t.Fatalf("credential leaked in error: %v", err)
	}

	// 403 鉴权错误
	calls = 0
	p3, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(403, map[string]any{
			"statusCode": 900, "errorCode": "Openapi.Forbidden", "description": "denied",
		}), nil
	})
	_, err = p3.ListLoadBalancers(context.Background())
	if !errors.As(err, &apiErr) || apiErr.Kind != cloud.KindAuth || calls != 1 {
		t.Fatalf("expected auth error no retry, calls=%d err=%v", calls, err)
	}

	// 网络错误可重试且脱敏
	calls = 0
	p4, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return nil, errors.New("dial failed sk=" + testCreds().SecretKey)
	})
	_, err = p4.ListBuckets(context.Background())
	if err == nil || calls != 4 || strings.Contains(err.Error(), testCreds().SecretKey) {
		t.Fatalf("expected retried network error without secret, calls=%d err=%v", calls, err)
	}
}

func TestCapabilitiesAndRateLimits(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return jsonResp(200, envelope(map[string]any{})), nil
	})
	caps := p.Capabilities()
	if !caps.Resources[cloud.ResourceInstance].Supported || !caps.Resources[cloud.ResourceEIP].Supported || !caps.Resources[cloud.ResourceLoadBalancer].Supported {
		t.Fatal("expected resources supported")
	}
	if caps.Resources[cloud.ResourceBucket].Supported {
		t.Fatal("ctyun bucket stats should be marked incomplete")
	}
	if !caps.Metrics[cloud.MetricMemory].RequiresAgent || !caps.Metrics[cloud.MetricDisk].RequiresAgent {
		t.Fatal("ctyun memory/disk should require agent/vmtools")
	}
	if len(caps.Supplements) == 0 {
		t.Fatal("expected supplements")
	}
	for _, sup := range caps.Supplements {
		for _, banned := range []string{"PRD", "D-0", "T3-", "待实测", "已实测", "FAQ", "V1 标记"} {
			if strings.Contains(sup.Reason, banned) {
				t.Errorf("supplement %q reason contains development marker %q: %q", sup.Item, banned, sup.Reason)
			}
		}
	}
	for api, spec := range RateLimits {
		if spec.QPS <= 0 || spec.Source == "" || spec.Note == "" {
			t.Errorf("incomplete rate spec %s", api)
		}
		if _, ok := p.limiter.Spec(api); !ok {
			t.Errorf("missing limiter %s", api)
		}
	}
	if RateLimits[APIEcsListInstances].QPS != 10000.0/60.0 || !RateLimits[APIMonitorHistory].Documented {
		t.Fatal("documented ctyun rate limits mismatch")
	}
}
