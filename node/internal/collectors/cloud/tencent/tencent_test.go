package tencent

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

	monitor "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/monitor/v20180724"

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
		Provider:  cloud.ProviderTencent,
		AccessKey: "AKIDTENCENTTEST123",
		SecretKey: "SKTENCENTTESTSECRET",
		Region:    "ap-guangzhou",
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

func actionOf(req *http.Request, body []byte) string {
	if a := headerValue(req.Header, "X-TC-Action"); a != "" {
		return a
	}
	var m map[string]any
	if json.Unmarshal(body, &m) == nil {
		if a, ok := m["Action"].(string); ok {
			return a
		}
	}
	return ""
}

func TestNewValidation(t *testing.T) {
	if _, err := New(cloud.Credentials{Provider: cloud.ProviderTencent}, cloud.Options{}); err == nil {
		t.Fatal("expected missing creds error")
	}
	creds := testCreds()
	creds.Provider = cloud.ProviderAliyun
	if _, err := New(creds, cloud.Options{}); err == nil {
		t.Fatal("expected provider mismatch")
	}
	p, err := New(testCreds(), cloud.Options{Endpoints: map[string]string{"cos": "://bad"}})
	if err == nil || p != nil {
		t.Fatal("expected invalid COS endpoint error")
	}
	p2, err := New(testCreds(), cloud.Options{})
	if err != nil || p2.Name() != cloud.ProviderTencent || p2.Region() != "ap-guangzhou" {
		t.Fatalf("metadata mismatch: %v", err)
	}
}

func TestListInstancesPaginationAndMapping(t *testing.T) {
	var calls int32
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if actionOf(req, body) != "DescribeInstances" {
			t.Fatalf("unexpected action %q url=%s body=%s", actionOf(req, body), req.URL, body)
		}
		if v := headerValue(req.Header, "X-TC-Version"); v != "2017-03-12" {
			t.Fatalf("version not locked: %s", v)
		}
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			items := make([]map[string]any, 0, 100)
			for i := 0; i < 100; i++ {
				items = append(items, map[string]any{"InstanceId": fmt.Sprintf("ins-%03d", i)})
			}
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 101, "InstanceSet": items, "RequestId": "r"}}), nil
		}
		return jsonResp(200, map[string]any{"Response": map[string]any{
			"TotalCount": 101, "RequestId": "r",
			"InstanceSet": []map[string]any{{
				"InstanceId": "ins-100", "InstanceName": "web-1", "InstanceState": "RUNNING",
				"InstanceType": "S5.MEDIUM2", "CPU": 2, "Memory": 4, "OsName": "TencentOS",
				"CreatedTime":         "2026-01-02T03:04:05Z",
				"Placement":           map[string]any{"Zone": "ap-guangzhou-3"},
				"VirtualPrivateCloud": map[string]any{"VpcId": "vpc-1", "SubnetId": "subnet-1"},
				"PrivateIpAddresses":  []string{"10.0.0.5"},
				"PublicIpAddresses":   []string{"1.2.3.4"},
				"SecurityGroupIds":    []string{"sg-1"},
				"Tags":                []map[string]any{{"Key": "env", "Value": "prod"}},
			}},
		}}), nil
	})
	insts, err := p.ListInstances(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(insts) != 101 || mt.count() != 2 {
		t.Fatalf("len=%d calls=%d", len(insts), mt.count())
	}
	last := insts[100]
	if last.ID != "ins-100" || last.Name != "web-1" || last.VCPUs != 2 || last.MemoryMB != 4096 || last.Zone != "ap-guangzhou-3" ||
		last.VPCID != "vpc-1" || last.SubnetID != "subnet-1" || len(last.PrivateIPs) != 1 || len(last.PublicIPs) != 1 ||
		last.SecurityGroupIDs[0] != "sg-1" || last.Tags["env"] != "prod" || last.CreatedAt.Year() != 2026 {
		t.Fatalf("mapping mismatch: %+v", last)
	}
}

func TestListDisksAndNetworkResources(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		switch actionOf(req, body) {
		case "DescribeDisks":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "DiskSet": []map[string]any{{
				"DiskId": "disk-1", "DiskName": "data", "DiskSize": 50, "DiskType": "CLOUD_SSD",
				"DiskState": "ATTACHED", "InstanceId": "ins-1", "Encrypt": true, "CreateTime": "2026-01-01 00:00:00",
				"Placement": map[string]any{"Zone": "ap-guangzhou-3"},
			}}}}), nil
		case "DescribeVpcs":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "VpcSet": []map[string]any{{
				"VpcId": "vpc-1", "VpcName": "prod", "CidrBlock": "10.0.0.0/16", "IsDefault": false, "CreatedTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeSubnets":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "SubnetSet": []map[string]any{{
				"SubnetId": "subnet-1", "SubnetName": "sub", "VpcId": "vpc-1", "CidrBlock": "10.0.1.0/24",
				"Zone": "ap-guangzhou-3", "AvailableIpAddressCount": 250, "CreatedTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeSecurityGroups":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "SecurityGroupSet": []map[string]any{{
				"SecurityGroupId": "sg-1", "SecurityGroupName": "default", "SecurityGroupDesc": "desc", "CreatedTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeLoadBalancers":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "LoadBalancerSet": []map[string]any{{
				"LoadBalancerId": "lb-1", "LoadBalancerName": "web", "LoadBalancerType": "OPEN",
				"LoadBalancerVips": []string{"1.2.3.4"}, "Status": 1, "VpcId": "vpc-1", "SubnetId": "subnet-1", "CreateTime": "2026-01-01 00:00:00",
			}}}}), nil
		case "DescribeAddresses":
			return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 1, "RequestId": "r", "AddressSet": []map[string]any{{
				"AddressId": "eip-1", "AddressName": "e1", "AddressStatus": "BIND", "AddressIp": "1.2.3.4",
				"InstanceId": "ins-1", "InstanceType": "CVM", "Bandwidth": 10, "CreatedTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		default:
			t.Fatalf("unexpected action %q", actionOf(req, body))
			return nil, nil
		}
	})
	ctx := context.Background()
	disks, err := p.ListDisks(ctx)
	if err != nil || len(disks) != 1 || disks[0].ID != "disk-1" || disks[0].SizeGB != 50 || !disks[0].Encrypted || disks[0].Zone != "ap-guangzhou-3" {
		t.Fatalf("disks=%+v err=%v", disks, err)
	}
	vpcs, err := p.ListVPCs(ctx)
	if err != nil || len(vpcs) != 1 || vpcs[0].ID != "vpc-1" || vpcs[0].CIDR != "10.0.0.0/16" {
		t.Fatalf("vpcs=%+v err=%v", vpcs, err)
	}
	subnets, err := p.ListSubnets(ctx)
	if err != nil || len(subnets) != 1 || subnets[0].ID != "subnet-1" || subnets[0].AvailableIPs != 250 {
		t.Fatalf("subnets=%+v err=%v", subnets, err)
	}
	sgs, err := p.ListSecurityGroups(ctx)
	if err != nil || len(sgs) != 1 || sgs[0].ID != "sg-1" || sgs[0].Description != "desc" {
		t.Fatalf("sgs=%+v err=%v", sgs, err)
	}
	lbs, err := p.ListLoadBalancers(ctx)
	if err != nil || len(lbs) != 1 || lbs[0].ID != "lb-1" || lbs[0].Address != "1.2.3.4" || lbs[0].Status != "1" {
		t.Fatalf("lbs=%+v err=%v", lbs, err)
	}
	eips, err := p.ListEIPs(ctx)
	if err != nil || len(eips) != 1 || eips[0].ID != "eip-1" || eips[0].BandwidthMbs != 10 || eips[0].InstanceType != "CVM" {
		t.Fatalf("eips=%+v err=%v", eips, err)
	}
}

func TestListBucketsCos(t *testing.T) {
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if !strings.Contains(req.URL.Host, "service.cos.myqcloud.com") {
			t.Fatalf("unexpected host %s", req.URL.Host)
		}
		if headerValue(req.Header, "Authorization") == "" {
			t.Fatalf("missing COS Authorization header: %v", req.Header)
		}
		return xmlResp(200, `<ListAllMyBucketsResult><Owner><ID>1</ID></Owner><Buckets>
<Bucket><Name>mybucket-1250000000</Name><Location>ap-guangzhou</Location><CreationDate>2026-01-01T00:00:00Z</CreationDate></Bucket>
</Buckets></ListAllMyBucketsResult>`), nil
	})
	buckets, err := p.ListBuckets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(buckets) != 1 || buckets[0].Name != "mybucket-1250000000" || buckets[0].Location != "ap-guangzhou" ||
		len(buckets[0].Notes) == 0 || mt.count() != 1 {
		t.Fatalf("buckets=%+v", buckets)
	}
}

func TestQueryMetrics(t *testing.T) {
	var gotAction, gotVersion string
	var gotBody map[string]any
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		gotAction = actionOf(req, body)
		gotVersion = headerValue(req.Header, "X-TC-Version")
		_ = json.Unmarshal(body, &gotBody)
		return jsonResp(200, map[string]any{"Response": map[string]any{
			"Period": 3600, "MetricName": "BaseCpuUsage", "RequestId": "r",
			"DataPoints": []map[string]any{{
				"Dimensions": []map[string]any{{"Name": "InstanceId", "Value": "ins-1"}},
				"Timestamps": []float64{1700000000, 1700003600},
				"Values":     []float64{12.5, 20.0},
			}},
			"StartTime": "2023-11-14T00:00:00Z", "EndTime": "2023-11-15T00:00:00Z",
		}}), nil
	})
	series, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{
		ResourceIDs:   []string{"ins-1"},
		Metrics:       []cloud.MetricKind{cloud.MetricCPU},
		Start:         time.Unix(1700000000, 0),
		End:           time.Unix(1700086400, 0),
		PeriodSeconds: 3600,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(series) != 1 || series[0].MetricName != "BaseCpuUsage" || len(series[0].Points) != 2 || series[0].Points[1].Value != 20 {
		t.Fatalf("series=%+v", series)
	}
	if gotAction != "GetMonitorData" || gotVersion != "2018-07-24" {
		t.Fatalf("action/version mismatch: %s/%s", gotAction, gotVersion)
	}
	if gotBody["Namespace"] != "QCE/CVM" || gotBody["MetricName"] != "BaseCpuUsage" {
		t.Fatalf("body mismatch: %v", gotBody)
	}
	if _, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{ResourceIDs: []string{"ins-1"}, Start: time.Unix(10, 0), End: time.Unix(5, 0)}); err == nil {
		t.Fatal("expected range error")
	}
	if points := convertMonitorPoints(nil); points != nil {
		t.Fatal("nil response should yield nil points")
	}
	// 数据点数组长度不一致时跳过
	partial := convertMonitorPoints(&monitor.GetMonitorDataResponse{Response: &monitor.GetMonitorDataResponseParams{
		DataPoints: []*monitor.DataPoint{{
			Timestamps: []*float64{ptrF(1700000000), ptrF(1700003600)},
			Values:     []*float64{ptrF(1.5)},
		}},
	}})
	if len(partial) != 1 || partial[0].Value != 1.5 {
		t.Fatalf("partial points mismatch: %+v", partial)
	}
}

func ptrF(v float64) *float64 { return &v }

func TestRetryErrorsAndRedaction(t *testing.T) {
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			return jsonResp(200, map[string]any{"Response": map[string]any{
				"Error":     map[string]any{"Code": "RequestLimitExceeded", "Message": "rate limit AKIDTENCENTTEST123"},
				"RequestId": "r1",
			}}), nil
		}
		return jsonResp(200, map[string]any{"Response": map[string]any{"TotalCount": 0, "VpcSet": []any{}, "RequestId": "r2"}}), nil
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
		return jsonResp(200, map[string]any{"Response": map[string]any{
			"Error":     map[string]any{"Code": "AuthFailure.SignatureFailure", "Message": "bad sig SKTENCENTTESTSECRET"},
			"RequestId": "r3",
		}}), nil
	})
	_, err := p2.ListVPCs(context.Background())
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || apiErr.Kind != cloud.KindAuth || calls != 1 {
		t.Fatalf("expected auth error no retry, calls=%d err=%v", calls, err)
	}
	if strings.Contains(err.Error(), "SKTENCENTTESTSECRET") {
		t.Fatalf("secret leaked: %v", err)
	}

	calls = 0
	p3, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(200, map[string]any{"Response": map[string]any{
			"Error":     map[string]any{"Code": "InternalError", "Message": "boom"},
			"RequestId": "r4",
		}}), nil
	})
	if _, err := p3.ListVPCs(context.Background()); err == nil || calls != 4 {
		t.Fatalf("expected 4 attempts, calls=%d err=%v", calls, err)
	}

	p4, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return nil, errors.New("dial failed sk=SKTENCENTTESTSECRET")
	})
	_, err = p4.ListVPCs(context.Background())
	if err == nil || strings.Contains(err.Error(), "SKTENCENTTESTSECRET") {
		t.Fatalf("network error mismatch: %v", err)
	}
}

func TestListBucketsCosError(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return xmlResp(403, `<Error><Code>AccessDenied</Code><Message>denied</Message><RequestId>r</RequestId></Error>`), nil
	})
	_, err := p.ListBuckets(context.Background())
	if err == nil {
		t.Fatal("expected COS error")
	}
}

func TestCapabilitiesAndRateLimits(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return jsonResp(200, map[string]any{}), nil
	})
	caps := p.Capabilities()
	for _, r := range []cloud.ResourceKind{cloud.ResourceInstance, cloud.ResourceDisk, cloud.ResourceVPC, cloud.ResourceSubnet, cloud.ResourceSecurityGroup, cloud.ResourceLoadBalancer, cloud.ResourceEIP} {
		if !caps.Resources[r].Supported {
			t.Errorf("resource %s should be supported", r)
		}
	}
	if caps.Resources[cloud.ResourceBucket].Supported {
		t.Fatal("tencent bucket stats should be marked unsupported")
	}
	if !caps.Metrics[cloud.MetricMemory].RequiresAgent || !caps.Metrics[cloud.MetricDisk].RequiresAgent {
		t.Fatal("tencent memory/disk should require agent")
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
	if RateLimits[APIDescribeInstances].QPS != 40 || RateLimits[APIGetMonitorData].QPS != 50 {
		t.Fatal("rate limit values mismatch")
	}
}
