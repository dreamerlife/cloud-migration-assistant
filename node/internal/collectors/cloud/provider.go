package cloud

import (
	"context"
	"fmt"
	"net/http"
	"time"
)

// Provider 云平台只读采集接口；T3-04~T3-07 各云同步任务复用该接口与统一模型。
type Provider interface {
	Name() ProviderKind
	Region() string
	Capabilities() Capabilities

	ListInstances(ctx context.Context) ([]Instance, error)
	ListDisks(ctx context.Context) ([]Disk, error)
	ListVPCs(ctx context.Context) ([]VPC, error)
	ListSubnets(ctx context.Context) ([]Subnet, error)
	ListSecurityGroups(ctx context.Context) ([]SecurityGroup, error)
	ListLoadBalancers(ctx context.Context) ([]LoadBalancer, error)
	ListEIPs(ctx context.Context) ([]EIP, error)
	ListBuckets(ctx context.Context) ([]Bucket, error)
	QueryMetrics(ctx context.Context, q MetricQuery) ([]MetricSeries, error)
}

// Options 构造 Provider 的通用选项；为零值时使用各云默认配置。
type Options struct {
	// Endpoints 覆盖默认服务端点，键为各适配包定义的端点名（如 ecs、vpc、slb、cms、oss）。
	Endpoints map[string]string
	// HTTPClient 可选自定义 HTTP 客户端（测试注入 mock Transport 用）；为 nil 时使用各云 SDK 默认客户端。
	HTTPClient *http.Client
	// LimiterHooks 测试可注入假时钟与假等待；生产留空。
	LimiterHooks LimiterFactory
	// Retry 覆盖默认重试策略；零值使用 DefaultRetryPolicy。
	Retry RetryPolicy
	// Logf 可选日志输出函数；Provider 只输出脱敏后的日志。
	Logf func(format string, args ...any)
}

// NormalizeRetry 为零值重试策略补齐默认值；MaxRetries < 0 表示不重试。
func NormalizeRetry(p RetryPolicy) RetryPolicy {
	if p.BaseBackoff == 0 && p.MaxBackoff == 0 && p.MaxRetries == 0 && p.Sleep == nil && p.OnRetry == nil {
		return DefaultRetryPolicy()
	}
	return p
}

// DefaultPeriodSeconds 14 天监控查询的默认聚合粒度（1 小时，14 天 336 个点）。
const DefaultPeriodSeconds = 3600

// NormalizeMetricQuery 补齐默认时间段与粒度。
func NormalizeMetricQuery(q MetricQuery) (MetricQuery, error) {
	if q.End.IsZero() {
		q.End = time.Now()
	}
	if q.Start.IsZero() {
		q.Start = q.End.Add(-14 * 24 * time.Hour)
	}
	if !q.Start.Before(q.End) {
		return q, fmt.Errorf("metric query start %s must be before end %s", q.Start, q.End)
	}
	if q.PeriodSeconds <= 0 {
		q.PeriodSeconds = DefaultPeriodSeconds
	}
	if len(q.Metrics) == 0 {
		q.Metrics = []MetricKind{MetricCPU, MetricMemory, MetricDisk, MetricNetwork}
	}
	return q, nil
}

// CollectAll 依次采集 D-02 全部资源与监控（监控需先拿到实例列表），单项失败不中断其余项，
// 错误记录在 Snapshot.Errors 中由上层展示。q 为零值时使用最近 14 天与默认指标。
func CollectAll(ctx context.Context, p Provider, q MetricQuery) *Snapshot {
	snap := &Snapshot{
		Provider:     p.Name(),
		Region:       p.Region(),
		Capabilities: p.Capabilities(),
		Errors:       map[ResourceKind]string{},
	}
	run := func(kind ResourceKind, fn func() error) {
		if err := fn(); err != nil {
			snap.Errors[kind] = Redact(err.Error())
		}
	}
	run(ResourceInstance, func() error {
		v, err := p.ListInstances(ctx)
		if err == nil {
			snap.Instances = v
		}
		return err
	})
	run(ResourceDisk, func() error {
		v, err := p.ListDisks(ctx)
		if err == nil {
			snap.Disks = v
		}
		return err
	})
	run(ResourceVPC, func() error {
		v, err := p.ListVPCs(ctx)
		if err == nil {
			snap.VPCs = v
		}
		return err
	})
	run(ResourceSubnet, func() error {
		v, err := p.ListSubnets(ctx)
		if err == nil {
			snap.Subnets = v
		}
		return err
	})
	run(ResourceSecurityGroup, func() error {
		v, err := p.ListSecurityGroups(ctx)
		if err == nil {
			snap.SecurityGroups = v
		}
		return err
	})
	run(ResourceLoadBalancer, func() error {
		v, err := p.ListLoadBalancers(ctx)
		if err == nil {
			snap.LoadBalancers = v
		}
		return err
	})
	run(ResourceEIP, func() error {
		v, err := p.ListEIPs(ctx)
		if err == nil {
			snap.EIPs = v
		}
		return err
	})
	run(ResourceBucket, func() error {
		v, err := p.ListBuckets(ctx)
		if err == nil {
			snap.Buckets = v
		}
		return err
	})
	run("metrics", func() error {
		ids := make([]string, 0, len(snap.Instances))
		for _, inst := range snap.Instances {
			ids = append(ids, inst.ID)
		}
		if len(ids) == 0 {
			return nil
		}
		if len(q.ResourceIDs) == 0 {
			q.ResourceIDs = ids
		}
		series, err := p.QueryMetrics(ctx, q)
		if err == nil {
			snap.Metrics = series
		}
		return err
	})
	return snap
}

// ParseTime 宽松解析各云时间格式；空值或无法解析返回零值。
func ParseTime(layouts []string, s string) time.Time {
	if s == "" {
		return time.Time{}
	}
	for _, layout := range layouts {
		if t, err := time.Parse(layout, s); err == nil {
			return t
		}
	}
	return time.Time{}
}
