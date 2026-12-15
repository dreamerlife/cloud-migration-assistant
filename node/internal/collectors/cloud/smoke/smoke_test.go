// Package smoke 提供默认跳过（需 CMA_CLOUD_REAL_TEST=1）的四云只读 API 实测冒烟测试。
// 凭据仅从环境变量读取，输出摘要已脱敏，不打印任何密钥或签名。
package smoke_test

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"testing"
	"time"

	"cma/node/internal/collectors/cloud"
	"cma/node/internal/collectors/cloud/aliyun"
	"cma/node/internal/collectors/cloud/ctyun"
	"cma/node/internal/collectors/cloud/huawei"
	"cma/node/internal/collectors/cloud/tencent"
)

type opResult struct {
	OK    bool   `json:"ok"`
	Count int    `json:"count,omitempty"`
	Error string `json:"error,omitempty"`
	MS    int64  `json:"ms"`
}

type smokeResult struct {
	Provider     cloud.ProviderKind     `json:"provider"`
	Region       string                 `json:"region"`
	Capabilities cloud.Capabilities     `json:"capabilities"`
	Resources    map[string]opResult    `json:"resources"`
	Metrics      map[string]interface{} `json:"metrics,omitempty"`
	MetricError  string                 `json:"metric_error,omitempty"`
	Reachable    bool                   `json:"reachable"`
}

func timed(fn func() (int, error)) opResult {
	start := time.Now()
	n, err := fn()
	res := opResult{OK: err == nil, Count: n, MS: time.Since(start).Milliseconds()}
	if err != nil {
		res.Error = err.Error()
	}
	return res
}

func runProvider(t *testing.T, kind cloud.ProviderKind, p cloud.Provider, creds cloud.Credentials) smokeResult {
	t.Helper()
	res := smokeResult{
		Provider:     kind,
		Region:       p.Region(),
		Capabilities: p.Capabilities(),
		Resources:    map[string]opResult{},
		Reachable:    true,
	}
	call := func(name string, fn func() (int, error)) {
		r := timed(fn)
		if r.Error != "" {
			r.Error = cloud.Redact(r.Error, creds.AccessKey, creds.SecretKey)
		}
		res.Resources[name] = r
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Minute)
	defer cancel()

	var instances []cloud.Instance
	call("instances", func() (int, error) {
		v, err := p.ListInstances(ctx)
		instances = v
		return len(v), err
	})
	call("disks", func() (int, error) {
		v, err := p.ListDisks(ctx)
		return len(v), err
	})
	call("vpcs", func() (int, error) {
		v, err := p.ListVPCs(ctx)
		return len(v), err
	})
	call("subnets", func() (int, error) {
		v, err := p.ListSubnets(ctx)
		return len(v), err
	})
	call("security_groups", func() (int, error) {
		v, err := p.ListSecurityGroups(ctx)
		return len(v), err
	})
	call("load_balancers", func() (int, error) {
		v, err := p.ListLoadBalancers(ctx)
		return len(v), err
	})
	call("eips", func() (int, error) {
		v, err := p.ListEIPs(ctx)
		return len(v), err
	})
	call("buckets", func() (int, error) {
		v, err := p.ListBuckets(ctx)
		return len(v), err
	})
	allOK := true
	for _, r := range res.Resources {
		if !r.OK {
			allOK = false
		}
	}
	if !allOK {
		res.Reachable = false
	}

	// 监控指标：取前 2 个实例做近 14 天查询；无实例时用占位实例 ID 验证监控 API 可用性。
	res.Metrics = map[string]interface{}{}
	{
		ids := []string{"cma-nonexistent-instance-0000"}
		target := "synthetic"
		if len(instances) > 0 {
			ids = []string{instances[0].ID}
			if len(instances) > 1 {
				ids = append(ids, instances[1].ID)
			}
			target = "instance"
		}
		q := cloud.MetricQuery{
			ResourceIDs:   ids,
			Metrics:       []cloud.MetricKind{cloud.MetricCPU, cloud.MetricMemory, cloud.MetricDisk, cloud.MetricNetwork},
			Start:         time.Now().Add(-14 * 24 * time.Hour),
			End:           time.Now(),
			PeriodSeconds: 3600,
		}
		start := time.Now()
		series, err := p.QueryMetrics(ctx, q)
		if err != nil {
			res.MetricError = cloud.Redact(err.Error(), creds.AccessKey, creds.SecretKey)
			perMetric := map[string]map[string]interface{}{}
			for _, mk := range q.Metrics {
				mq := q
				mq.Metrics = []cloud.MetricKind{mk}
				ss, merr := p.QueryMetrics(ctx, mq)
				entry := map[string]interface{}{}
				if merr != nil {
					entry["error"] = cloud.Redact(merr.Error(), creds.AccessKey, creds.SecretKey)
				} else {
					entry["series"] = len(ss)
					pts := 0
					for _, one := range ss {
						pts += len(one.Points)
					}
					entry["points"] = pts
				}
				perMetric[string(mk)] = entry
			}
			res.Metrics = map[string]interface{}{
				"target":              target,
				"requested_instances": len(ids),
				"per_metric":          perMetric,
				"ms":                  time.Since(start).Milliseconds(),
			}
		} else {
			byMetric := map[string]map[string]interface{}{}
			for _, s := range series {
				key := string(s.Metric) + ":" + s.MetricName
				if _, ok := byMetric[key]; !ok {
					byMetric[key] = map[string]interface{}{"series": 0, "points": 0, "unit": s.Unit}
				}
				m := byMetric[key]
				m["series"] = m["series"].(int) + 1
				m["points"] = m["points"].(int) + len(s.Points)
			}
			res.Metrics = map[string]interface{}{
				"target":              target,
				"requested_instances": len(ids),
				"series":              len(series),
				"by_metric":           byMetric,
				"ms":                  time.Since(start).Milliseconds(),
			}
		}
	}
	return res
}

func TestRealReadOnlySmoke(t *testing.T) {
	if os.Getenv("CMA_CLOUD_REAL_TEST") != "1" {
		t.Skip("set CMA_CLOUD_REAL_TEST=1 and env credentials to run real read-only smoke test")
	}
	type providerFactory func(cloud.Credentials, cloud.Options) (cloud.Provider, error)
	cases := []struct {
		kind    cloud.ProviderKind
		factory providerFactory
	}{
		{cloud.ProviderAliyun, func(c cloud.Credentials, o cloud.Options) (cloud.Provider, error) { return aliyun.New(c, o) }},
		{cloud.ProviderHuawei, func(c cloud.Credentials, o cloud.Options) (cloud.Provider, error) { return huawei.New(c, o) }},
		{cloud.ProviderTencent, func(c cloud.Credentials, o cloud.Options) (cloud.Provider, error) { return tencent.New(c, o) }},
		{cloud.ProviderCtyun, func(c cloud.Credentials, o cloud.Options) (cloud.Provider, error) { return ctyun.New(c, o) }},
	}
	filter := os.Getenv("CMA_CLOUD_REAL_PROVIDER")
	var results []map[string]interface{}
	for _, tc := range cases {
		if filter != "" && string(tc.kind) != filter {
			continue
		}
		creds, err := cloud.LoadCredentials(tc.kind)
		if err != nil {
			results = append(results, map[string]interface{}{
				"provider": tc.kind,
				"error":    cloud.Redact(err.Error()),
			})
			continue
		}
		p, err := tc.factory(creds, cloud.Options{})
		if err != nil {
			results = append(results, map[string]interface{}{
				"provider": tc.kind,
				"region":   creds.Region,
				"error":    cloud.Redact(err.Error(), creds.AccessKey, creds.SecretKey),
			})
			continue
		}
		res := runProvider(t, tc.kind, p, creds)
		b, _ := json.Marshal(res)
		var m map[string]interface{}
		_ = json.Unmarshal(b, &m)
		results = append(results, m)
	}
	out, _ := json.MarshalIndent(results, "", "  ")
	fmt.Printf("REAL_SMOKE %s\n", out)
}
