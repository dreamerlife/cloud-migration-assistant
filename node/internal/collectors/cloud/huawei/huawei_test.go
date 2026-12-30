package huawei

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
	return m.handler(req, body)
}

func (m *mockTransport) count() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.requests)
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

func xmlResp(status int, body string) *http.Response {
	return &http.Response{
		StatusCode: status,
		Status:     fmt.Sprintf("%d %s", status, http.StatusText(status)),
		Header:     http.Header{"Content-Type": []string{"application/xml"}},
		Body:       io.NopCloser(strings.NewReader(body)),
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
		Provider:  cloud.ProviderHuawei,
		AccessKey: "HUAWEIAKTEST123",
		SecretKey: "HUAWEISKTESTSECRET",
		Region:    "cn-north-4",
		ProjectID: "proj-0001",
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
	if _, err := New(cloud.Credentials{Provider: cloud.ProviderHuawei}, cloud.Options{}); err == nil {
		t.Fatal("expected missing creds error")
	}
	creds := testCreds()
	creds.ProjectID = ""
	if _, err := New(creds, cloud.Options{}); err == nil {
		t.Fatal("expected missing project id error")
	}
	creds = testCreds()
	creds.Provider = cloud.ProviderAliyun
	if _, err := New(creds, cloud.Options{}); err == nil {
		t.Fatal("expected provider mismatch")
	}
	p, err := New(testCreds(), cloud.Options{Endpoints: map[string]string{"ecs": "https://ecs.example.com"}})
	if err != nil {
		t.Fatal(err)
	}
	if p.Name() != cloud.ProviderHuawei || p.Region() != "cn-north-4" {
		t.Fatal("metadata mismatch")
	}
}

func TestListInstancesPaginationAndMapping(t *testing.T) {
	var calls int32
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if !strings.Contains(req.URL.Path, "/cloudservers/detail") {
			t.Fatalf("unexpected path: %s", req.URL.Path)
		}
		if headerValue(req.Header, "Authorization") == "" && req.Header.Get("X-Auth-Token") == "" {
			t.Fatalf("missing auth header: %v", req.Header)
		}
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			servers := make([]map[string]any, 0, 100)
			for i := 0; i < 100; i++ {
				servers = append(servers, map[string]any{"id": fmt.Sprintf("s-%03d", i)})
			}
			return jsonResp(200, map[string]any{"count": 101, "servers": servers}), nil
		}
		return jsonResp(200, map[string]any{"count": 101, "servers": []map[string]any{{
			"id": "s-100", "name": "web-1", "status": "ACTIVE", "created": "2026-01-02T03:04:05Z",
			"OS-EXT-AZ:availability_zone": "cn-north-4a",
			"flavor":                      map[string]any{"id": "f1", "name": "s6.large.2", "vcpus": "2", "ram": "4096"},
			"image":                       map[string]any{"id": "img-1"},
			"metadata":                    map[string]any{"os_name": "EulerOS", "vpc_id": "vpc-1"},
			"addresses": map[string]any{
				"fixed":    []map[string]any{{"addr": "192.168.0.10", "version": "4", "OS-EXT-IPS:type": "fixed"}},
				"floating": []map[string]any{{"addr": "5.6.7.8", "version": "4", "OS-EXT-IPS:type": "floating"}},
			},
			"security_groups":    []map[string]any{{"id": "sg-1", "name": "default"}},
			"network_interfaces": []map[string]any{{"subnet_id": "sub-1", "ip_addresses": []string{"192.168.0.10"}}},
			"tags":               []string{"env=prod", "flag"},
		}}}), nil
	})
	insts, err := p.ListInstances(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(insts) != 101 || mt.count() != 2 {
		t.Fatalf("len=%d calls=%d", len(insts), mt.count())
	}
	last := insts[100]
	if last.ID != "s-100" || last.Name != "web-1" || last.Region != "cn-north-4" || last.Zone != "cn-north-4a" ||
		last.VCPUs != 2 || last.MemoryMB != 4096 || last.InstanceType != "s6.large.2" || last.VPCID != "vpc-1" ||
		last.SubnetID != "sub-1" || last.OSName != "EulerOS" || len(last.PrivateIPs) != 1 || last.PrivateIPs[0] != "192.168.0.10" ||
		len(last.PublicIPs) != 1 || last.PublicIPs[0] != "5.6.7.8" || len(last.SecurityGroupIDs) != 1 ||
		last.Tags["env"] != "prod" || last.Tags["flag"] != "" || last.CreatedAt.Year() != 2026 {
		t.Fatalf("mapping mismatch: %+v", last)
	}
}

func TestListDisksAndNetworkResources(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		switch {
		case strings.Contains(req.URL.Path, "/cloudvolumes/detail"):
			return jsonResp(200, map[string]any{"count": 1, "volumes": []map[string]any{{
				"id": "vol-1", "name": "data", "status": "available", "size": 100, "volume_type": "SSD",
				"availability_zone": "cn-north-4a", "created_at": "2026-01-01T00:00:00Z", "encrypted": true,
				"attachments": []map[string]any{{"server_id": "s-1", "id": "vol-1"}},
			}}}), nil
		case strings.Contains(req.URL.Path, "/vpcs"):
			return jsonResp(200, map[string]any{"vpcs": []map[string]any{{
				"id": "vpc-1", "name": "prod", "cidr": "10.0.0.0/16", "description": "d", "status": "OK",
				"created_at": "2026-01-01T00:00:00Z",
			}}}), nil
		case strings.Contains(req.URL.Path, "/subnets"):
			return jsonResp(200, map[string]any{"subnets": []map[string]any{{
				"id": "sub-1", "name": "sub", "vpc_id": "vpc-1", "cidr": "10.0.1.0/24",
				"availability_zone": "cn-north-4a", "status": "ACTIVE",
			}}}), nil
		case strings.Contains(req.URL.Path, "/security-groups"):
			return jsonResp(200, map[string]any{"security_groups": []map[string]any{{
				"id": "sg-1", "name": "default", "description": "desc", "vpc_id": "vpc-1",
			}}}), nil
		case strings.Contains(req.URL.Path, "/elb/loadbalancers"):
			return jsonResp(200, map[string]any{
				"loadbalancers": []map[string]any{{
					"id": "lb-1", "name": "web", "provider": "vlb", "provisioning_status": "ACTIVE",
					"vip_address": "192.168.1.10", "vip_subnet_cidr_id": "sub-1", "vpc_id": "vpc-1",
					"created_at": "2026-01-01T00:00:00Z",
					"publicips":  []map[string]any{{"publicip_id": "eip-1", "publicip_address": "1.2.3.4"}},
				}},
				"page_info": map[string]any{"next_marker": "", "current_count": 1},
			}), nil
		case strings.Contains(req.URL.Path, "/publicips"):
			return jsonResp(200, map[string]any{"publicips": []map[string]any{{
				"id": "eip-1", "public_ip_address": "1.2.3.4", "status": "ACTIVE", "type": "EIP",
				"bandwidth_size": 100, "create_time": "2026-01-01T00:00:00Z", "port_id": "port-1",
			}}}), nil
		default:
			t.Fatalf("unexpected path: %s", req.URL.Path)
			return nil, nil
		}
	})
	ctx := context.Background()
	disks, err := p.ListDisks(ctx)
	if err != nil || len(disks) != 1 || disks[0].ID != "vol-1" || disks[0].SizeGB != 100 || !disks[0].Encrypted || disks[0].InstanceID != "s-1" {
		t.Fatalf("disks=%+v err=%v", disks, err)
	}
	vpcs, err := p.ListVPCs(ctx)
	if err != nil || len(vpcs) != 1 || vpcs[0].ID != "vpc-1" || vpcs[0].Status != "OK" || vpcs[0].CreatedAt.Year() != 2026 {
		t.Fatalf("vpcs=%+v err=%v", vpcs, err)
	}
	subnets, err := p.ListSubnets(ctx)
	if err != nil || len(subnets) != 1 || subnets[0].ID != "sub-1" || subnets[0].Zone != "cn-north-4a" || subnets[0].VPCID != "vpc-1" {
		t.Fatalf("subnets=%+v err=%v", subnets, err)
	}
	sgs, err := p.ListSecurityGroups(ctx)
	if err != nil || len(sgs) != 1 || sgs[0].ID != "sg-1" || sgs[0].VPCID != "vpc-1" || sgs[0].Description != "desc" {
		t.Fatalf("sgs=%+v err=%v", sgs, err)
	}
	lbs, err := p.ListLoadBalancers(ctx)
	if err != nil || len(lbs) != 1 || lbs[0].ID != "lb-1" || lbs[0].Address != "192.168.1.10" || len(lbs[0].Addresses) != 1 || lbs[0].Addresses[0] != "1.2.3.4" {
		t.Fatalf("lbs=%+v err=%v", lbs, err)
	}
	eips, err := p.ListEIPs(ctx)
	if err != nil || len(eips) != 1 || eips[0].ID != "eip-1" || eips[0].Address != "1.2.3.4" || eips[0].BandwidthMbs != 100 || eips[0].Status != "ACTIVE" {
		t.Fatalf("eips=%+v err=%v", eips, err)
	}
}

func TestListBucketsAndStatError(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		host := req.URL.Host
		if strings.Contains(host, "obs-bucket-2.") || (strings.Contains(req.URL.RawQuery, "storageinfo") && strings.Contains(host, "obs-bucket-2")) {
			return xmlResp(403, `<Error><Code>AccessDenied</Code><Message>no storage permission</Message><RequestId>r1</RequestId></Error>`), nil
		}
		if strings.Contains(req.URL.RawQuery, "storageinfo") {
			if !strings.Contains(host, "obs-bucket-1") {
				t.Fatalf("unexpected host for storageinfo: %s", host)
			}
			return xmlResp(200, `<GetBucketStorageInfoResult><Location>cn-north-4</Location><Bucket>obs-bucket-1</Bucket><Size>2048</Size><ObjectNumber>20</ObjectNumber><Standard><Size>1500</Size><ObjectNumber>15</ObjectNumber></Standard><Warm><Size>548</Size><ObjectNumber>5</ObjectNumber></Warm><Cold><Size>0</Size><ObjectNumber>0</ObjectNumber></Cold></GetBucketStorageInfoResult>`), nil
		}
		return xmlResp(200, `<ListAllMyBucketsResult><Owner><ID>1</ID></Owner><Buckets>
<Bucket><Name>obs-bucket-1</Name><Location>cn-north-4</Location><CreationDate>2026-01-01T00:00:00Z</CreationDate></Bucket>
<Bucket><Name>obs-bucket-2</Name><Location>cn-north-4</Location><CreationDate>2026-01-02T00:00:00Z</CreationDate></Bucket>
</Buckets></ListAllMyBucketsResult>`), nil
	})
	buckets, err := p.ListBuckets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(buckets) != 2 {
		t.Fatalf("buckets=%+v", buckets)
	}
	if buckets[0].Name != "obs-bucket-1" || buckets[0].ObjectCount == nil || *buckets[0].ObjectCount != 20 || buckets[0].SizeBytes == nil || *buckets[0].SizeBytes != 2048 ||
		len(buckets[0].StorageClasses) != 2 || buckets[0].StorageClasses[0].Class != "Standard" {
		t.Fatalf("bucket0 mismatch: %+v", buckets[0])
	}
	if len(buckets[1].Notes) == 0 || strings.Contains(buckets[1].Notes[0], "AccessDenied") || !strings.Contains(buckets[1].Notes[0], "需客户导入补齐") {
		t.Fatalf("expected note on bucket2: %+v", buckets[1])
	}
}

func TestQueryMetrics(t *testing.T) {
	var gotDim, gotNamespace, gotMetric, gotPeriod string
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		q := req.URL.Query()
		gotNamespace = q.Get("namespace")
		gotMetric = q.Get("metric_name")
		gotDim = q.Get("dim.0")
		gotPeriod = q.Get("period")
		return jsonResp(200, map[string]any{
			"metric_name": gotMetric,
			"datapoints": []map[string]any{
				{"timestamp": 1700000000000, "average": 33.3},
				{"timestamp": 1700003600000},
			},
		}), nil
	})
	series, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{
		ResourceIDs:   []string{"s-1"},
		Metrics:       []cloud.MetricKind{cloud.MetricCPU},
		Start:         time.Unix(1700000000, 0),
		End:           time.Unix(1700086400, 0),
		PeriodSeconds: 3600,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(series) != 1 || series[0].MetricName != "cpu_util" || len(series[0].Points) != 1 || series[0].Points[0].Value != 33.3 {
		t.Fatalf("series=%+v", series)
	}
	if gotNamespace != "SYS.ECS" || gotMetric != "cpu_util" || gotDim != "instance_id,s-1" || gotPeriod == "" {
		t.Fatalf("request params mismatch: ns=%s metric=%s dim=%s period=%s", gotNamespace, gotMetric, gotDim, gotPeriod)
	}
	if calls != 1 {
		t.Fatalf("calls=%d", calls)
	}
	// period 枚举转换
	for _, sec := range []int{0, 60, 300, 1200, 3600, 14400, 86400, 12345} {
		if _, err := cesPeriod(sec); err != nil {
			t.Fatalf("cesPeriod(%d): %v", sec, err)
		}
	}
	// 非法时间段
	if _, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{ResourceIDs: []string{"s-1"}, Start: time.Unix(10, 0), End: time.Unix(5, 0)}); err == nil {
		t.Fatal("expected range error")
	}
}

func TestRetryThrottleAndErrorMapping(t *testing.T) {
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			return jsonResp(429, map[string]any{
				"error_code": "ces.0429", "error_message": "Too Many Requests HUAWEIAKTEST123",
			}), nil
		}
		return jsonResp(200, map[string]any{"vpcs": []any{}}), nil
	})
	if _, err := p.ListVPCs(context.Background()); err != nil {
		t.Fatalf("expected retry success: %v", err)
	}
	if calls != 2 {
		t.Fatalf("calls=%d", calls)
	}

	calls = 0
	p2, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(403, map[string]any{"error_code": "APIGW.0301", "error_message": "Incorrect authentication HUAWEISKTESTSECRET"}), nil
	})
	_, err := p2.ListVPCs(context.Background())
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || apiErr.Kind != cloud.KindAuth || calls != 1 {
		t.Fatalf("expected auth error no retry, calls=%d err=%v", calls, err)
	}
	if strings.Contains(err.Error(), "HUAWEISKTESTSECRET") {
		t.Fatalf("secret leaked: %v", err)
	}

	// 500 重试耗尽
	calls = 0
	p3, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(503, map[string]any{"error_code": "ServiceUnavailable", "error_message": "busy"}), nil
	})
	if _, err := p3.ListVPCs(context.Background()); err == nil || calls != 4 {
		t.Fatalf("expected 4 attempts, calls=%d err=%v", calls, err)
	}

	// 网络错误包装与脱敏
	p4, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return nil, errors.New("dial tcp failed sk=HUAWEISKTESTSECRET")
	})
	_, err = p4.ListVPCs(context.Background())
	if err == nil || strings.Contains(err.Error(), "HUAWEISKTESTSECRET") {
		t.Fatalf("network error mismatch: %v", err)
	}
}

func TestListBucketsObsErrorMapping(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return xmlResp(403, `<Error><Code>AccessDenied</Code><Message>denied</Message><RequestId>r</RequestId></Error>`), nil
	})
	_, err := p.ListBuckets(context.Background())
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || apiErr.Kind != cloud.KindAuth || apiErr.Provider != cloud.ProviderHuawei {
		t.Fatalf("expected OBS auth APIError, got %v", err)
	}
}

func TestCapabilitiesAndRateLimits(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return jsonResp(200, map[string]any{}), nil
	})
	caps := p.Capabilities()
	for _, r := range []cloud.ResourceKind{cloud.ResourceInstance, cloud.ResourceDisk, cloud.ResourceVPC, cloud.ResourceSubnet, cloud.ResourceSecurityGroup, cloud.ResourceLoadBalancer, cloud.ResourceEIP, cloud.ResourceBucket} {
		if !caps.Resources[r].Supported {
			t.Errorf("resource %s should be supported", r)
		}
	}
	if !caps.Metrics[cloud.MetricMemory].RequiresAgent || !caps.Metrics[cloud.MetricDisk].RequiresAgent {
		t.Fatal("huawei memory/disk should require agent")
	}
	if RateLimits[APIShowMetricData].QPS != 500.0/60.0 || !RateLimits[APIShowMetricData].Documented {
		t.Fatalf("CES rate mismatch: %+v", RateLimits[APIShowMetricData])
	}
	for api, spec := range RateLimits {
		if spec.QPS <= 0 || spec.Source == "" || spec.Note == "" {
			t.Errorf("incomplete rate spec for %s", api)
		}
		if _, ok := p.limiter.Spec(api); !ok {
			t.Errorf("rate limiter missing %s", api)
		}
	}
	for _, sup := range caps.Supplements {
		for _, banned := range []string{"PRD", "D-0", "T3-", "待实测", "已实测", "FAQ", "V1 标记"} {
			if strings.Contains(sup.Reason, banned) {
				t.Errorf("supplement %q reason contains development marker %q: %q", sup.Item, banned, sup.Reason)
			}
		}
	}
}
