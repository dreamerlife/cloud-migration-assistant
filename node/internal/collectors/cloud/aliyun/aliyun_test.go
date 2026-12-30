package aliyun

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

func (m *mockTransport) last() recordedRequest {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.requests[len(m.requests)-1]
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
		Provider:  cloud.ProviderAliyun,
		AccessKey: "AKIDTESTALIYUN123456",
		SecretKey: "SKTESTALIYUNSECRET",
		Region:    "cn-hangzhou",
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

// actionOf 从阿里云 RPC 请求中提取 Action（兼容 query / 表单 / JSON body）。
func headerValue(h http.Header, key string) string {
	for k, vals := range h {
		if strings.EqualFold(k, key) && len(vals) > 0 {
			return vals[0]
		}
	}
	return ""
}

func actionOf(req *http.Request, body []byte) string {
	if a := req.URL.Query().Get("Action"); a != "" {
		return a
	}
	if a := headerValue(req.Header, "x-acs-action"); a != "" {
		return a
	}
	var m map[string]any
	if json.Unmarshal(body, &m) == nil {
		if a, ok := m["Action"].(string); ok {
			return a
		}
	}
	vals, _ := urlParseQuery(string(body))
	if a := vals.Get("Action"); a != "" {
		return a
	}
	return ""
}

func urlParseQuery(raw string) (interface{ Get(string) string }, error) {
	type q map[string][]string
	m := q{}
	for _, part := range strings.Split(raw, "&") {
		k, v, ok := strings.Cut(part, "=")
		if !ok {
			continue
		}
		m[k] = append(m[k], v)
	}
	return queryWrap(m), nil
}

type queryWrap map[string][]string

func (q queryWrap) Get(k string) string {
	if len(q[k]) == 0 {
		return ""
	}
	return q[k][0]
}

func TestNewValidation(t *testing.T) {
	if _, err := New(cloud.Credentials{Provider: cloud.ProviderAliyun}, cloud.Options{}); err == nil {
		t.Fatal("expected missing credential error")
	}
	creds := testCreds()
	creds.Provider = cloud.ProviderTencent
	if _, err := New(creds, cloud.Options{}); err == nil {
		t.Fatal("expected provider mismatch error")
	}
	p, err := New(testCreds(), cloud.Options{Endpoints: map[string]string{"ecs": "https://example.com"}})
	if err != nil {
		t.Fatal(err)
	}
	if p.Name() != cloud.ProviderAliyun || p.Region() != "cn-hangzhou" {
		t.Fatal("metadata mismatch")
	}
	if p.Capabilities().Provider != cloud.ProviderAliyun {
		t.Fatal("capabilities mismatch")
	}
}

func TestListInstancesPaginationAndMapping(t *testing.T) {
	var calls int32
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if actionOf(req, body) != "DescribeInstances" {
			t.Fatalf("unexpected action %q method=%s url=%s headers=%v body=%s", actionOf(req, body), req.Method, req.URL, req.Header, body)
		}
		if !strings.Contains(req.URL.String(), "Version=2014-05-26") && !strings.Contains(string(body), "2014-05-26") && headerValue(req.Header, "x-acs-version") != "2014-05-26" {
			t.Fatalf("version not locked: %s %s headers=%v", req.URL, body, req.Header)
		}
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			items := make([]map[string]any, 0, 100)
			for i := 0; i < 100; i++ {
				items = append(items, map[string]any{"InstanceId": fmt.Sprintf("i-%03d", i)})
			}
			return jsonResp(200, map[string]any{"TotalCount": 101, "PageNumber": 1, "PageSize": 100, "Instances": map[string]any{"Instance": items}}), nil
		}
		return jsonResp(200, map[string]any{
			"TotalCount": 101, "PageNumber": 2, "PageSize": 100,
			"Instances": map[string]any{"Instance": []map[string]any{{
				"InstanceId": "i-100", "InstanceName": "web", "Status": "Running", "Cpu": 4, "Memory": 8192,
				"InstanceType": "ecs.c6.xlarge", "OSName": "CentOS 7", "ZoneId": "cn-hangzhou-a",
				"CreationTime": "2026-01-02T03:04:05Z",
				"VpcAttributes": map[string]any{
					"VpcId": "vpc-1", "VSwitchId": "vsw-1",
					"PrivateIpAddress": map[string]any{"IpAddress": []string{"10.0.0.5"}},
				},
				"EipAddress":       map[string]any{"IpAddress": "47.1.2.3"},
				"SecurityGroupIds": map[string]any{"SecurityGroupId": []string{"sg-1"}},
				"Tags":             map[string]any{"Tag": []map[string]any{{"TagKey": "env", "TagValue": "prod"}}},
			}}},
		}), nil
	})
	insts, err := p.ListInstances(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(insts) != 101 || mt.count() != 2 {
		t.Fatalf("len=%d calls=%d", len(insts), mt.count())
	}
	last := insts[100]
	if last.ID != "i-100" || last.Name != "web" || last.VCPUs != 4 || last.MemoryMB != 8192 || last.Zone != "cn-hangzhou-a" ||
		last.VPCID != "vpc-1" || last.SubnetID != "vsw-1" || len(last.PrivateIPs) != 1 || last.PrivateIPs[0] != "10.0.0.5" ||
		len(last.PublicIPs) != 1 || last.PublicIPs[0] != "47.1.2.3" || len(last.SecurityGroupIDs) != 1 ||
		last.Tags["env"] != "prod" || last.CreatedAt.Year() != 2026 {
		t.Fatalf("mapping mismatch: %+v", last)
	}
	// 请求签名头应存在且不包含明文 SK。
	r := mt.last()
	if headerValue(r.Header, "Authorization") == "" && !strings.Contains(r.URL, "Signature=") && !strings.Contains(r.Body, "Signature=") {
		t.Fatalf("missing signature in request: %+v", r)
	}
}

func TestListDisksAndNetworkResources(t *testing.T) {
	handler := func(req *http.Request, body []byte) (*http.Response, error) {
		switch actionOf(req, body) {
		case "DescribeDisks":
			return jsonResp(200, map[string]any{"TotalCount": 1, "Disks": map[string]any{"Disk": []map[string]any{{
				"DiskId": "d-1", "DiskName": "sys", "ZoneId": "z1", "Status": "In_use", "Type": "cloud_essd",
				"InstanceId": "i-1", "Size": 40, "Encrypted": true, "CreationTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeVpcs":
			return jsonResp(200, map[string]any{"TotalCount": 1, "Vpcs": map[string]any{"Vpc": []map[string]any{{
				"VpcId": "vpc-1", "VpcName": "prod", "CidrBlock": "10.0.0.0/16", "Status": "Available",
				"IsDefault": false, "CreationTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeVSwitches":
			return jsonResp(200, map[string]any{"TotalCount": 1, "VSwitches": map[string]any{"VSwitch": []map[string]any{{
				"VSwitchId": "vsw-1", "VSwitchName": "sub1", "VpcId": "vpc-1", "CidrBlock": "10.0.1.0/24",
				"ZoneId": "z1", "Status": "Available", "AvailableIpAddressCount": 250, "CreationTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeSecurityGroups":
			return jsonResp(200, map[string]any{"TotalCount": 1, "SecurityGroups": map[string]any{"SecurityGroup": []map[string]any{{
				"SecurityGroupId": "sg-1", "SecurityGroupName": "default", "VpcId": "vpc-1",
				"Description": "desc", "CreationTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeLoadBalancers":
			return jsonResp(200, map[string]any{"TotalCount": 1, "LoadBalancers": map[string]any{"LoadBalancer": []map[string]any{{
				"LoadBalancerId": "lb-1", "LoadBalancerName": "web", "AddressType": "internet",
				"LoadBalancerStatus": "active", "Address": "1.2.3.4", "VpcId": "vpc-1", "VSwitchId": "vsw-1",
				"CreateTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		case "DescribeEipAddresses":
			return jsonResp(200, map[string]any{"TotalCount": 1, "EipAddresses": map[string]any{"EipAddress": []map[string]any{{
				"AllocationId": "eip-1", "Name": "e1", "IpAddress": "47.1.2.3", "Status": "Available",
				"InstanceId": "i-1", "InstanceType": "EcsInstance", "Bandwidth": "10", "AllocationTime": "2026-01-01T00:00:00Z",
			}}}}), nil
		default:
			return jsonResp(400, map[string]any{"Code": "UnknownAction", "Message": actionOf(req, body)}), nil
		}
	}
	p, _ := newTestProvider(t, handler)
	ctx := context.Background()

	disks, err := p.ListDisks(ctx)
	if err != nil || len(disks) != 1 || disks[0].ID != "d-1" || disks[0].SizeGB != 40 || !disks[0].Encrypted || disks[0].InstanceID != "i-1" {
		t.Fatalf("disks=%+v err=%v", disks, err)
	}
	vpcs, err := p.ListVPCs(ctx)
	if err != nil || len(vpcs) != 1 || vpcs[0].ID != "vpc-1" || vpcs[0].CIDR != "10.0.0.0/16" {
		t.Fatalf("vpcs=%+v err=%v", vpcs, err)
	}
	subnets, err := p.ListSubnets(ctx)
	if err != nil || len(subnets) != 1 || subnets[0].ID != "vsw-1" || subnets[0].AvailableIPs != 250 || subnets[0].Zone != "z1" {
		t.Fatalf("subnets=%+v err=%v", subnets, err)
	}
	sgs, err := p.ListSecurityGroups(ctx)
	if err != nil || len(sgs) != 1 || sgs[0].ID != "sg-1" || sgs[0].VPCID != "vpc-1" {
		t.Fatalf("sgs=%+v err=%v", sgs, err)
	}
	lbs, err := p.ListLoadBalancers(ctx)
	if err != nil || len(lbs) != 1 || lbs[0].ID != "lb-1" || lbs[0].Address != "1.2.3.4" || lbs[0].Type != "internet" {
		t.Fatalf("lbs=%+v err=%v", lbs, err)
	}
	eips, err := p.ListEIPs(ctx)
	if err != nil || len(eips) != 1 || eips[0].ID != "eip-1" || eips[0].BandwidthMbs != 10 || eips[0].InstanceID != "i-1" {
		t.Fatalf("eips=%+v err=%v", eips, err)
	}
}

func TestListBucketsAndStatError(t *testing.T) {
	var statCalls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		host := req.URL.Host
		if strings.HasPrefix(host, "bucket2.") && req.URL.Query().Has("stat") {
			atomic.AddInt32(&statCalls, 1)
			return xmlResp(403, `<Error><Code>AccessDenied</Code><Message>no stat permission</Message><RequestId>r</RequestId></Error>`), nil
		}
		if strings.HasPrefix(host, "bucket1.") && req.URL.Query().Has("stat") {
			return xmlResp(200, `<BucketStat><Storage>1000</Storage><ObjectCount>10</ObjectCount><StandardStorage>800</StandardStorage><StandardObjectCount>8</StandardObjectCount><InfrequentAccessStorage>200</InfrequentAccessStorage><InfrequentAccessObjectCount>2</InfrequentAccessObjectCount><ArchiveStorage>0</ArchiveStorage><ArchiveObjectCount>0</ArchiveObjectCount><ColdArchiveStorage>0</ColdArchiveStorage><ColdArchiveObjectCount>0</ColdArchiveObjectCount></BucketStat>`), nil
		}
		return xmlResp(200, `<ListAllMyBucketsResult><Owner><ID>1</ID></Owner><Buckets>
<Bucket><Name>bucket1</Name><Location>oss-cn-hangzhou</Location><StorageClass>Standard</StorageClass><CreationDate>2026-01-01T00:00:00Z</CreationDate></Bucket>
<Bucket><Name>bucket2</Name><Location>oss-cn-hangzhou</Location><StorageClass>IA</StorageClass><CreationDate>2026-01-02T00:00:00Z</CreationDate></Bucket>
</Buckets></ListAllMyBucketsResult>`), nil
	})
	buckets, err := p.ListBuckets(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(buckets) != 2 {
		t.Fatalf("buckets=%+v", buckets)
	}
	if buckets[0].Name != "bucket1" || buckets[0].ObjectCount == nil || *buckets[0].ObjectCount != 10 || buckets[0].SizeBytes == nil || *buckets[0].SizeBytes != 1000 || len(buckets[0].StorageClasses) != 2 || buckets[0].StorageClasses[0].Class != "Standard" {
		t.Fatalf("bucket bucket1 mismatch: %+v", buckets[0])
	}
	if len(buckets[1].Notes) == 0 || strings.Contains(buckets[1].Notes[0], "AccessDenied") || !strings.Contains(buckets[1].Notes[0], "需客户导入补齐") {
		t.Fatalf("expected stat failure note on b2: %+v", buckets[1])
	}
	if statCalls != 1 {
		t.Fatalf("statCalls=%d", statCalls)
	}
}

func TestQueryMetricsAndPagination(t *testing.T) {
	var firstCMS sync.Once
	p, mt := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		if actionOf(req, body) != "DescribeMetricList" {
			t.Fatalf("unexpected action %q", actionOf(req, body))
		}
		// 第一次调用返回 NextToken 触发分页。
		first := false
		firstCMS.Do(func() { first = true })
		if first {
			return jsonResp(200, map[string]any{
				"Success": true, "Code": "200", "NextToken": "tok2",
				"Datapoints": `[{"timestamp":1700000000000,"Average":12.5}]`,
			}), nil
		}
		return jsonResp(200, map[string]any{
			"Success": true, "Code": "200", "NextToken": "",
			"Datapoints": `[{"timestamp":1700000600000,"Maximum":42.0},{"timestamp":1700001200000}]`,
		}), nil
	})
	q := cloud.MetricQuery{
		ResourceIDs: []string{"i-1"},
		Metrics:     []cloud.MetricKind{cloud.MetricCPU},
		Start:       time.Unix(1700000000, 0),
		End:         time.Unix(1700086400, 0),
	}
	series, err := p.QueryMetrics(context.Background(), q)
	if err != nil {
		t.Fatal(err)
	}
	if len(series) != 1 || series[0].MetricName != "cpu_total" || len(series[0].Points) != 2 {
		t.Fatalf("series=%+v", series)
	}
	if series[0].Points[0].Value != 12.5 || series[0].Points[1].Value != 42.0 {
		t.Fatalf("points=%+v", series[0].Points)
	}
	if mt.count() != 2 {
		t.Fatalf("expected 2 CMS calls (pagination), got %d", mt.count())
	}
	// 非法时间段
	if _, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{Start: time.Unix(10, 0), End: time.Unix(5, 0)}); err == nil {
		t.Fatal("expected invalid range error")
	}
}

func TestMetricsBadDatapointsJSON(t *testing.T) {
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return jsonResp(200, map[string]any{"Success": true, "Code": "200", "Datapoints": "not-json"}), nil
	})
	_, err := p.QueryMetrics(context.Background(), cloud.MetricQuery{
		ResourceIDs: []string{"i-1"}, Metrics: []cloud.MetricKind{cloud.MetricCPU},
		Start: time.Unix(1700000000, 0), End: time.Unix(1700003600, 0), PeriodSeconds: 100,
	})
	if err == nil {
		t.Fatal("expected decode error")
	}
}

func TestRetryOnThrottleAndAuthError(t *testing.T) {
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		n := atomic.AddInt32(&calls, 1)
		if n == 1 {
			return jsonResp(429, map[string]any{
				"Code": "Throttling.User", "Message": "throttled for AKIDTESTALIYUN123456", "RequestId": "r1",
			}), nil
		}
		return jsonResp(200, map[string]any{"TotalCount": 0, "Vpcs": map[string]any{"Vpc": []any{}}}), nil
	})
	if _, err := p.ListVPCs(context.Background()); err != nil {
		t.Fatalf("expected retry success, got %v", err)
	}
	if calls != 2 {
		t.Fatalf("expected 2 attempts, got %d", calls)
	}

	calls = 0
	p2, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(403, map[string]any{"Code": "Forbidden.RAM", "Message": "no permission", "RequestId": "r2"}), nil
	})
	_, err := p2.ListVPCs(context.Background())
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || apiErr.Kind != cloud.KindAuth || apiErr.Retryable {
		t.Fatalf("expected auth APIError, got %v", err)
	}
	if calls != 1 {
		t.Fatalf("auth error must not retry, calls=%d", calls)
	}
	// 重试期间日志不得包含 AK/SK。
	var logs []string
	p3, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return nil, errors.New("dial tcp: connection refused for SKTESTALIYUNSECRET")
	})
	p3.log = cloud.NewCredentialsLogger(func(format string, args ...any) { logs = append(logs, fmt.Sprint(args...)) }, testCreds())
	if _, err := p3.ListVPCs(context.Background()); err == nil {
		t.Fatal("expected network error")
	}
	for _, l := range logs {
		if strings.Contains(l, "AKIDTESTALIYUN123456") || strings.Contains(l, "SKTESTALIYUNSECRET") {
			t.Fatalf("secret in log: %s", l)
		}
	}
	_ = p3
}

func TestRetryExhaustedAndNetworkError(t *testing.T) {
	var calls int32
	p, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		atomic.AddInt32(&calls, 1)
		return jsonResp(500, map[string]any{"Code": "InternalError", "Message": "boom", "RequestId": "r"}), nil
	})
	_, err := p.ListVPCs(context.Background())
	if err == nil || calls != 4 {
		t.Fatalf("expected 4 attempts (1+3 retries), calls=%d err=%v", calls, err)
	}
	var apiErr *cloud.APIError
	if !errors.As(err, &apiErr) || !apiErr.Retryable {
		t.Fatalf("expected retryable APIError, got %v", err)
	}

	p2, _ := newTestProvider(t, func(req *http.Request, body []byte) (*http.Response, error) {
		return nil, fmt.Errorf("dial failed sk=SKTESTALIYUNSECRET")
	})
	_, err = p2.ListVPCs(context.Background())
	if err == nil {
		t.Fatal("expected network error")
	}
	if strings.Contains(err.Error(), "SKTESTALIYUNSECRET") {
		t.Fatalf("secret leaked in error: %v", err)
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
		t.Fatal("aliyun memory/disk should require agent")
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
			t.Errorf("incomplete rate spec for %s: %+v", api, spec)
		}
	}
	if !RateLimits[APIDescribeInstances].Documented || RateLimits[APIDescribeInstances].QPS != 1000.0/60.0 {
		t.Fatal("DescribeInstances rate mismatch")
	}
	if RateLimits[APIDescribeMetricList].QPS != 50 {
		t.Fatal("CMS rate mismatch")
	}
	// 所有受限 API 均已登记限流。
	all := p.limiter.Specs()
	for _, api := range []string{APIDescribeInstances, APIDescribeDisks, APIDescribeSecurityGroups, APIDescribeVpcs, APIDescribeVSwitches, APIDescribeEipAddresses, APIDescribeLoadBalancers, APIDescribeMetricList, APIOSSListBuckets, APIOSSGetBucketStat} {
		if _, ok := all[api]; !ok {
			t.Errorf("missing rate limit for %s", api)
		}
	}
}
