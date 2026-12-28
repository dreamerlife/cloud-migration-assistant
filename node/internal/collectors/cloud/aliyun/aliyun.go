// Package aliyun 实现阿里云只读 API 采集（PRD D-02）。
//
// API 版本锁定：ECS 2014-05-26、VPC 2016-04-28、SLB 2014-05-15、CMS 2019-01-01，
// OSS 使用官方 Go SDK（XML API）。接口清单、权限策略与限流出处见 ADR-13。
package aliyun

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"time"

	cms "github.com/alibabacloud-go/cms-20190101/v10/client"
	openapi "github.com/alibabacloud-go/darabonba-openapi/v2/client"
	ecs "github.com/alibabacloud-go/ecs-20140526/v6/client"
	slb "github.com/alibabacloud-go/slb-20140515/v4/client"
	"github.com/alibabacloud-go/tea/tea"
	vpc "github.com/alibabacloud-go/vpc-20160428/v6/client"
	oss "github.com/aliyun/aliyun-oss-go-sdk/oss"

	"cma/node/internal/collectors/cloud"
)

// API 版本常量（锁定版本，避免云 API 升级导致字段变化）。
const (
	ECSWersion = "2014-05-26"
	VPCVersion = "2016-04-28"
	SLBVersion = "2014-05-15"
	CMSVersion = "2019-01-01"
	OSSService = "OSS XML API (2019-05-17)"
)

// 端点名（Options.Endpoints 的键）。
const (
	EndpointECS = "ecs"
	EndpointVPC = "vpc"
	EndpointSLB = "slb"
	EndpointCMS = "cms"
	EndpointOSS = "oss"
)

// API 名（限流表与错误信息中的键）。
const (
	APIDescribeInstances      = "ecs.DescribeInstances"
	APIDescribeDisks          = "ecs.DescribeDisks"
	APIDescribeSecurityGroups = "ecs.DescribeSecurityGroups"
	APIDescribeVpcs           = "vpc.DescribeVpcs"
	APIDescribeVSwitches      = "vpc.DescribeVSwitches"
	APIDescribeEipAddresses   = "vpc.DescribeEipAddresses"
	APIDescribeLoadBalancers  = "slb.DescribeLoadBalancers"
	APIDescribeMetricList     = "cms.DescribeMetricList"
	APIOSSListBuckets         = "oss.ListBuckets"
	APIOSSGetBucketStat       = "oss.GetBucketStat"
)

const (
	ecsQuotaURL = "https://help.aliyun.com/zh/ecs/developer-reference/api-ecs-2014-05-26-quota"
	vpcQuotaURL = "https://help.aliyun.com/zh/vpc/developer-reference/api-vpc-2016-04-28-quota"
	cmsQuotaURL = "https://help.aliyun.com/zh/cms/developer-reference/api-cms-2019-01-01-quota"
	slbDocURL   = "https://help.aliyun.com/zh/slb/classic-load-balancer/developer-reference/api-slb-2014-05-15-describeloadbalancers"
	ossListURL  = "https://help.aliyun.com/zh/oss/developer-reference/listbuckets"
	ossStatURL  = "https://help.aliyun.com/zh/oss/developer-reference/getbucketstat"
)

// RateLimits 阿里云各接口限流配置（查询日期 2026-12-15）。
var RateLimits = map[string]cloud.RateSpec{
	APIDescribeInstances: {
		QPS: 1000.0 / 60.0, Burst: 16, Documented: true, Source: ecsQuotaURL,
		Note: "ECS 流控 1000 次/60 秒（Region=*）",
	},
	APIDescribeDisks: {
		QPS: 1000.0 / 60.0, Burst: 16, Documented: true, Source: ecsQuotaURL,
		Note: "ECS 流控 1000 次/60 秒",
	},
	APIDescribeSecurityGroups: {
		QPS: 1000.0 / 60.0, Burst: 16, Documented: true, Source: ecsQuotaURL,
		Note: "ECS 流控 1000 次/60 秒",
	},
	APIDescribeVpcs: {
		QPS: 360.0 / 60.0, Burst: 6, Documented: true, Source: vpcQuotaURL,
		Note: "VPC 流控 360 次/60 秒",
	},
	APIDescribeVSwitches: {
		QPS: 360.0 / 60.0, Burst: 6, Documented: true, Source: vpcQuotaURL,
		Note: "VPC 流控 360 次/60 秒",
	},
	APIDescribeEipAddresses: {
		QPS: 5, Burst: 1, Documented: false, Source: vpcQuotaURL,
		Note: "流控页未见该接口条目，采用保守 5 QPS，待实测复核",
	},
	APIDescribeLoadBalancers: {
		QPS: 5, Burst: 1, Documented: false, Source: slbDocURL,
		Note: "接口文档未标注流控数值，采用保守 5 QPS，待实测复核",
	},
	APIDescribeMetricList: {
		QPS: 50, Burst: 50, Documented: true, Source: cmsQuotaURL,
		Note: "云监控 DescribeMetricList 流控 50 次/秒",
	},
	APIOSSListBuckets: {
		QPS: 5, Burst: 1, Documented: false, Source: ossListURL,
		Note: "管理类操作未公布具体 QPS（超限返回 503 MetaOperationQpsLimitExceeded），采用保守 5 QPS",
	},
	APIOSSGetBucketStat: {
		QPS: 5, Burst: 1, Documented: false, Source: ossStatURL,
		Note: "未公布具体 QPS（受账号总 QPS 上限约束），采用保守 5 QPS",
	},
}

// Provider 阿里云只读采集实现。
type Provider struct {
	creds   cloud.Credentials
	region  string
	limiter *cloud.LimiterSet
	retry   cloud.RetryPolicy
	log     *cloud.SafeLogger
	secrets []string

	ecs *ecs.Client
	vpc *vpc.Client
	slb *slb.Client
	cms *cms.Client
	oss *oss.Client
}

var _ cloud.Provider = (*Provider)(nil)

// New 使用凭据与选项构造阿里云 Provider。creds 可来自 cloud.LoadCredentials(cloud.ProviderAliyun)。
func New(creds cloud.Credentials, opts cloud.Options) (*Provider, error) {
	if creds.Provider == "" {
		creds.Provider = cloud.ProviderAliyun
	}
	if creds.AccessKey == "" || creds.SecretKey == "" || creds.Region == "" {
		return nil, &cloud.MissingEnvError{Provider: cloud.ProviderAliyun, Fields: []string{
			cloud.GenerateEnvSpec(cloud.ProviderAliyun).AccessKey.String(),
			cloud.GenerateEnvSpec(cloud.ProviderAliyun).SecretKey.String(),
			cloud.GenerateEnvSpec(cloud.ProviderAliyun).Region.String(),
		}}
	}
	if creds.Provider != cloud.ProviderAliyun {
		return nil, fmt.Errorf("aliyun provider: unexpected provider %q", creds.Provider)
	}
	endpoints := defaultEndpoints(creds.Region)
	for k, v := range opts.Endpoints {
		if v != "" {
			endpoints[k] = v
		}
	}
	hc := opts.HTTPClient
	p := &Provider{
		creds:   creds,
		region:  creds.Region,
		limiter: cloud.NewLimiterSet(RateLimits, opts.LimiterHooks),
		retry:   cloud.NormalizeRetry(opts.Retry),
		log:     cloud.NewCredentialsLogger(opts.Logf, creds),
		secrets: []string{creds.AccessKey, creds.SecretKey},
	}
	var err error
	p.ecs, err = newECSClient(creds, endpoints[EndpointECS], hc)
	if err != nil {
		return nil, err
	}
	p.vpc, err = newVPCClient(creds, endpoints[EndpointVPC], hc)
	if err != nil {
		return nil, err
	}
	p.slb, err = newSLBClient(creds, endpoints[EndpointSLB], hc)
	if err != nil {
		return nil, err
	}
	p.cms, err = newCMSClient(creds, endpoints[EndpointCMS], hc)
	if err != nil {
		return nil, err
	}
	ossOpts := []oss.ClientOption{}
	if hc != nil {
		ossOpts = append(ossOpts, oss.HTTPClient(hc))
	}
	p.oss, err = oss.New(endpoints[EndpointOSS], creds.AccessKey, creds.SecretKey, ossOpts...)
	if err != nil {
		return nil, p.wrapErr("oss.New", err)
	}
	return p, nil
}

// daraHTTPClient 适配 darabonba-openapi 的 HttpClient 接口，用于单元测试注入 mock Transport。
type daraHTTPClient struct {
	hc *http.Client
}

func (d *daraHTTPClient) Call(req *http.Request, _ *http.Transport) (*http.Response, error) {
	return d.hc.Do(req)
}

func defaultEndpoints(region string) map[string]string {
	return map[string]string{
		EndpointECS: "ecs." + region + ".aliyuncs.com",
		EndpointVPC: "vpc." + region + ".aliyuncs.com",
		EndpointSLB: "slb." + region + ".aliyuncs.com",
		EndpointCMS: "metrics." + region + ".aliyuncs.com",
		EndpointOSS: "https://oss-" + region + ".aliyuncs.com",
	}
}

// Name 返回厂商标识。
func (p *Provider) Name() cloud.ProviderKind { return cloud.ProviderAliyun }

// Region 返回地域。
func (p *Provider) Region() string { return p.region }

// Capabilities 声明阿里云 D-02 各资源与监控指标的可得性及缺失项。
func (p *Provider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderAliyun,
		Region:   p.region,
		Resources: map[cloud.ResourceKind]cloud.Capability{
			cloud.ResourceInstance:      {Supported: true, Note: "ECS DescribeInstances（2014-05-26），分页 PageNumber/PageSize≤100 或 NextToken；当前地域单地域采集"},
			cloud.ResourceDisk:          {Supported: true, Note: "ECS DescribeDisks（2014-05-26），分页 PageSize≤100"},
			cloud.ResourceVPC:           {Supported: true, Note: "VPC DescribeVpcs（2016-04-28），PageSize≤50"},
			cloud.ResourceSubnet:        {Supported: true, Note: "VPC DescribeVSwitches（2016-04-28），PageSize≤50"},
			cloud.ResourceSecurityGroup: {Supported: true, Note: "ECS DescribeSecurityGroups（2014-05-26），返回安全组清单；规则需 DescribeSecurityGroupAttribute 另查"},
			cloud.ResourceLoadBalancer:  {Supported: true, Note: "SLB DescribeLoadBalancers（2014-05-15，CLB），PageSize≤50；ALB/NLB 需另接 API"},
			cloud.ResourceEIP:           {Supported: true, Note: "VPC DescribeEipAddresses（2016-04-28），PageSize≤50"},
			cloud.ResourceBucket:        {Supported: true, Note: "OSS ListBuckets + 逐桶 GetBucketStat（对象数、容量、分存储类型）；GetBucketStat 数据非实时，延迟可达 1 小时以上；需逐桶调用"},
		},
		Metrics: map[cloud.MetricKind]cloud.Capability{
			cloud.MetricCPU:     {Supported: true, Granularity: "60/300/900 秒", Retention: "文档未在接口页标注（按 14 天查询）", Note: "CMS acs_ecs_dashboard cpu_total，无需 Agent"},
			cloud.MetricMemory:  {Supported: true, RequiresAgent: true, Granularity: "60/300/900 秒", Note: "CMS memory_usedutilization，需安装云监控 Agent 才能上报"},
			cloud.MetricDisk:    {Supported: true, RequiresAgent: true, Granularity: "60/300/900 秒", Note: "CMS diskusage_utilization，需安装云监控 Agent"},
			cloud.MetricNetwork: {Supported: true, Granularity: "60/300/900 秒", Note: "CMS networkin_rate/networkout_rate"},
		},
		Supplements: []cloud.Supplement{
			{Item: "内存/磁盘使用率监控", Reason: "依赖云监控 Agent 上报，未安装 Agent 的实例无数据", Fallback: cloud.FallbackHostCollect},
			{Item: "安全组规则明细", Reason: "D-02 清单仅含安全组，规则需逐组调用 DescribeSecurityGroupAttribute", Fallback: cloud.FallbackCustomerImport},
			{Item: "ALB/NLB 负载均衡", Reason: "SLB DescribeLoadBalancers 仅覆盖传统型/CLB", Fallback: cloud.FallbackCustomerImport},
		},
	}
}

// ListInstances 查询 ECS 实例列表。
func (p *Provider) ListInstances(ctx context.Context) ([]cloud.Instance, error) {
	pageSize := int32(100)
	page := int32(1)
	out := make([]cloud.Instance, 0)
	for {
		var resp *ecs.DescribeInstancesResponse
		err := p.call(ctx, APIDescribeInstances, func() error {
			var callErr error
			resp, callErr = p.ecs.DescribeInstances(&ecs.DescribeInstancesRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*ecs.DescribeInstancesResponseBodyInstancesInstance
		if resp.Body.Instances != nil {
			items = resp.Body.Instances.Instance
		}
		for _, it := range items {
			out = append(out, convertInstance(p.region, it))
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

func convertInstance(region string, it *ecs.DescribeInstancesResponseBodyInstancesInstance) cloud.Instance {
	if it == nil {
		return cloud.Instance{}
	}
	inst := cloud.Instance{
		Provider:     cloud.ProviderAliyun,
		ID:           cloud.DerefString(it.InstanceId),
		Name:         cloud.DerefString(it.InstanceName),
		Region:       region,
		Zone:         cloud.DerefString(it.ZoneId),
		Status:       cloud.DerefString(it.Status),
		InstanceType: cloud.DerefString(it.InstanceType),
		OSName:       cloud.DerefString(it.OSName),
		VCPUs:        int(cloud.DerefInt32(it.Cpu)),
		MemoryMB:     int64(cloud.DerefInt32(it.Memory)),
		CreatedAt:    cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(it.CreationTime)),
	}
	if it.VpcAttributes != nil {
		inst.VPCID = cloud.DerefString(it.VpcAttributes.VpcId)
		inst.SubnetID = cloud.DerefString(it.VpcAttributes.VSwitchId)
		if it.VpcAttributes.PrivateIpAddress != nil {
			for _, ip := range it.VpcAttributes.PrivateIpAddress.IpAddress {
				if s := cloud.DerefString(ip); s != "" {
					inst.PrivateIPs = append(inst.PrivateIPs, s)
				}
			}
		}
	}
	if it.PublicIpAddress != nil {
		for _, ip := range it.PublicIpAddress.IpAddress {
			if s := cloud.DerefString(ip); s != "" {
				inst.PublicIPs = append(inst.PublicIPs, s)
			}
		}
	}
	if it.EipAddress != nil {
		if ip := cloud.DerefString(it.EipAddress.IpAddress); ip != "" {
			inst.PublicIPs = append(inst.PublicIPs, ip)
		}
	}
	if it.SecurityGroupIds != nil {
		for _, id := range it.SecurityGroupIds.SecurityGroupId {
			if s := cloud.DerefString(id); s != "" {
				inst.SecurityGroupIDs = append(inst.SecurityGroupIDs, s)
			}
		}
	}
	if it.Tags != nil {
		for _, tag := range it.Tags.Tag {
			if tag == nil {
				continue
			}
			if inst.Tags == nil {
				inst.Tags = map[string]string{}
			}
			inst.Tags[cloud.DerefString(tag.TagKey)] = cloud.DerefString(tag.TagValue)
		}
	}
	return inst
}

// ListDisks 查询云盘列表。
func (p *Provider) ListDisks(ctx context.Context) ([]cloud.Disk, error) {
	pageSize := int32(100)
	page := int32(1)
	out := make([]cloud.Disk, 0)
	for {
		var resp *ecs.DescribeDisksResponse
		err := p.call(ctx, APIDescribeDisks, func() error {
			var callErr error
			resp, callErr = p.ecs.DescribeDisks(&ecs.DescribeDisksRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*ecs.DescribeDisksResponseBodyDisksDisk
		if resp.Body.Disks != nil {
			items = resp.Body.Disks.Disk
		}
		for _, d := range items {
			if d == nil {
				continue
			}
			out = append(out, cloud.Disk{
				Provider:   cloud.ProviderAliyun,
				ID:         cloud.DerefString(d.DiskId),
				Name:       cloud.DerefString(d.DiskName),
				Region:     p.region,
				Zone:       cloud.DerefString(d.ZoneId),
				Status:     cloud.DerefString(d.Status),
				Type:       cloud.DerefString(d.Type),
				InstanceID: cloud.DerefString(d.InstanceId),
				SizeGB:     int64(cloud.DerefInt32(d.Size)),
				Encrypted:  cloud.DerefBool(d.Encrypted),
				CreatedAt:  cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(d.CreationTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListVPCs 查询 VPC 列表。
func (p *Provider) ListVPCs(ctx context.Context) ([]cloud.VPC, error) {
	pageSize := int32(50)
	page := int32(1)
	out := make([]cloud.VPC, 0)
	for {
		var resp *vpc.DescribeVpcsResponse
		err := p.call(ctx, APIDescribeVpcs, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeVpcs(&vpc.DescribeVpcsRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*vpc.DescribeVpcsResponseBodyVpcsVpc
		if resp.Body.Vpcs != nil {
			items = resp.Body.Vpcs.Vpc
		}
		for _, v := range items {
			if v == nil {
				continue
			}
			out = append(out, cloud.VPC{
				Provider:  cloud.ProviderAliyun,
				ID:        cloud.DerefString(v.VpcId),
				Name:      cloud.DerefString(v.VpcName),
				Region:    p.region,
				CIDR:      cloud.DerefString(v.CidrBlock),
				Status:    cloud.DerefString(v.Status),
				IsDefault: cloud.DerefBool(v.IsDefault),
				CreatedAt: cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(v.CreationTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListSubnets 查询交换机（子网）列表。
func (p *Provider) ListSubnets(ctx context.Context) ([]cloud.Subnet, error) {
	pageSize := int32(50)
	page := int32(1)
	out := make([]cloud.Subnet, 0)
	for {
		var resp *vpc.DescribeVSwitchesResponse
		err := p.call(ctx, APIDescribeVSwitches, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeVSwitches(&vpc.DescribeVSwitchesRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*vpc.DescribeVSwitchesResponseBodyVSwitchesVSwitch
		if resp.Body.VSwitches != nil {
			items = resp.Body.VSwitches.VSwitch
		}
		for _, s := range items {
			if s == nil {
				continue
			}
			out = append(out, cloud.Subnet{
				Provider:     cloud.ProviderAliyun,
				ID:           cloud.DerefString(s.VSwitchId),
				Name:         cloud.DerefString(s.VSwitchName),
				Region:       p.region,
				VPCID:        cloud.DerefString(s.VpcId),
				CIDR:         cloud.DerefString(s.CidrBlock),
				Zone:         cloud.DerefString(s.ZoneId),
				Status:       cloud.DerefString(s.Status),
				AvailableIPs: cloud.DerefInt64(s.AvailableIpAddressCount),
				CreatedAt:    cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(s.CreationTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListSecurityGroups 查询安全组清单。
func (p *Provider) ListSecurityGroups(ctx context.Context) ([]cloud.SecurityGroup, error) {
	pageSize := int32(100)
	page := int32(1)
	out := make([]cloud.SecurityGroup, 0)
	for {
		var resp *ecs.DescribeSecurityGroupsResponse
		err := p.call(ctx, APIDescribeSecurityGroups, func() error {
			var callErr error
			resp, callErr = p.ecs.DescribeSecurityGroups(&ecs.DescribeSecurityGroupsRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*ecs.DescribeSecurityGroupsResponseBodySecurityGroupsSecurityGroup
		if resp.Body.SecurityGroups != nil {
			items = resp.Body.SecurityGroups.SecurityGroup
		}
		for _, g := range items {
			if g == nil {
				continue
			}
			out = append(out, cloud.SecurityGroup{
				Provider:    cloud.ProviderAliyun,
				ID:          cloud.DerefString(g.SecurityGroupId),
				Name:        cloud.DerefString(g.SecurityGroupName),
				Region:      p.region,
				VPCID:       cloud.DerefString(g.VpcId),
				Description: cloud.DerefString(g.Description),
				CreatedAt:   cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(g.CreationTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListLoadBalancers 查询 CLB 负载均衡列表。
func (p *Provider) ListLoadBalancers(ctx context.Context) ([]cloud.LoadBalancer, error) {
	pageSize := int32(50)
	page := int32(1)
	out := make([]cloud.LoadBalancer, 0)
	for {
		var resp *slb.DescribeLoadBalancersResponse
		err := p.call(ctx, APIDescribeLoadBalancers, func() error {
			var callErr error
			resp, callErr = p.slb.DescribeLoadBalancers(&slb.DescribeLoadBalancersRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*slb.DescribeLoadBalancersResponseBodyLoadBalancersLoadBalancer
		if resp.Body.LoadBalancers != nil {
			items = resp.Body.LoadBalancers.LoadBalancer
		}
		for _, lb := range items {
			if lb == nil {
				continue
			}
			out = append(out, cloud.LoadBalancer{
				Provider:  cloud.ProviderAliyun,
				ID:        cloud.DerefString(lb.LoadBalancerId),
				Name:      cloud.DerefString(lb.LoadBalancerName),
				Region:    p.region,
				Type:      cloud.DerefString(lb.AddressType),
				Status:    cloud.DerefString(lb.LoadBalancerStatus),
				Address:   cloud.DerefString(lb.Address),
				VPCID:     cloud.DerefString(lb.VpcId),
				SubnetID:  cloud.DerefString(lb.VSwitchId),
				CreatedAt: cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(lb.CreateTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListEIPs 查询弹性公网 IP 列表。
func (p *Provider) ListEIPs(ctx context.Context) ([]cloud.EIP, error) {
	pageSize := int32(50)
	page := int32(1)
	out := make([]cloud.EIP, 0)
	for {
		var resp *vpc.DescribeEipAddressesResponse
		err := p.call(ctx, APIDescribeEipAddresses, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeEipAddresses(&vpc.DescribeEipAddressesRequest{
				RegionId:   sp(p.region),
				PageNumber: &page,
				PageSize:   &pageSize,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Body == nil {
			return out, nil
		}
		var items []*vpc.DescribeEipAddressesResponseBodyEipAddressesEipAddress
		if resp.Body.EipAddresses != nil {
			items = resp.Body.EipAddresses.EipAddress
		}
		for _, e := range items {
			if e == nil {
				continue
			}
			bw, _ := strconv.Atoi(cloud.DerefString(e.Bandwidth))
			out = append(out, cloud.EIP{
				Provider:     cloud.ProviderAliyun,
				ID:           cloud.DerefString(e.AllocationId),
				Name:         cloud.DerefString(e.Name),
				Region:       p.region,
				Address:      cloud.DerefString(e.IpAddress),
				Status:       cloud.DerefString(e.Status),
				InstanceID:   cloud.DerefString(e.InstanceId),
				InstanceType: cloud.DerefString(e.InstanceType),
				BandwidthMbs: bw,
				CreatedAt:    cloud.ParseTime(cloud.CommonTimeLayouts, cloud.DerefString(e.AllocationTime)),
			})
		}
		total := cloud.DerefInt32(resp.Body.TotalCount)
		if len(items) == 0 || int32(len(out)) >= total {
			break
		}
		page++
	}
	return out, nil
}

// ListBuckets 查询 OSS 桶清单及对象数/容量/存储类型。
func (p *Provider) ListBuckets(ctx context.Context) ([]cloud.Bucket, error) {
	var list oss.ListBucketsResult
	err := p.call(ctx, APIOSSListBuckets, func() error {
		var callErr error
		list, callErr = p.oss.ListBuckets(oss.MaxKeys(1000))
		return callErr
	})
	if err != nil {
		return nil, err
	}
	out := make([]cloud.Bucket, 0, len(list.Buckets))
	for _, b := range list.Buckets {
		bucket := cloud.Bucket{
			Provider:     cloud.ProviderAliyun,
			Name:         b.Name,
			Region:       p.region,
			Location:     b.Location,
			StorageClass: b.StorageClass,
			CreatedAt:    b.CreationDate,
		}
		var stat oss.GetBucketStatResult
		statErr := p.call(ctx, APIOSSGetBucketStat, func() error {
			var callErr error
			stat, callErr = p.oss.GetBucketStat(b.Name)
			return callErr
		})
		if statErr != nil {
			p.log.Logf("oss bucket stat failed: %s", cloud.Redact(statErr.Error(), p.secrets...))
			bucket.Notes = append(bucket.Notes, "对象数与容量获取失败，需客户导入补齐")
		} else {
			bucket.ObjectCount = cloud.Int64Ptr(stat.ObjectCount)
			bucket.SizeBytes = cloud.Int64Ptr(stat.Storage)
			for _, sc := range []cloud.BucketStorageClass{
				{Class: "Standard", ObjectCount: stat.StandardObjectCount, SizeBytes: stat.StandardStorage},
				{Class: "IA", ObjectCount: stat.InfrequentAccessObjectCount, SizeBytes: stat.InfrequentAccessStorage},
				{Class: "Archive", ObjectCount: stat.ArchiveObjectCount, SizeBytes: stat.ArchiveStorage},
				{Class: "ColdArchive", ObjectCount: stat.ColdArchiveObjectCount, SizeBytes: stat.ColdArchiveStorage},
			} {
				if sc.ObjectCount > 0 || sc.SizeBytes > 0 {
					bucket.StorageClasses = append(bucket.StorageClasses, sc)
				}
			}
		}
		out = append(out, bucket)
	}
	return out, nil
}

type metricDef struct {
	Kind  cloud.MetricKind
	Name  string
	Unit  string
	Agent bool
}

var metricDefs = []metricDef{
	{cloud.MetricCPU, "cpu_total", "%", false},
	{cloud.MetricMemory, "memory_usedutilization", "%", true},
	{cloud.MetricDisk, "diskusage_utilization", "%", true},
	{cloud.MetricNetwork, "networkin_rate", "bit/s", false},
	{cloud.MetricNetwork, "networkout_rate", "bit/s", false},
}

// QueryMetrics 通过云监控 DescribeMetricList 查询近 14 天指标。
func (p *Provider) QueryMetrics(ctx context.Context, q cloud.MetricQuery) ([]cloud.MetricSeries, error) {
	q, err := cloud.NormalizeMetricQuery(q)
	if err != nil {
		return nil, err
	}
	wanted := map[cloud.MetricKind]bool{}
	for _, m := range q.Metrics {
		wanted[m] = true
	}
	period := q.PeriodSeconds
	if period != 60 && period != 300 && period != 900 {
		// DescribeMetricList 文档列出 60/300/900 秒粒度；其它值回退到 900 秒。
		period = 900
	}
	var series []cloud.MetricSeries
	for _, id := range q.ResourceIDs {
		dimensions := fmt.Sprintf(`[{"instanceId":%q}]`, id)
		for _, def := range metricDefs {
			if !wanted[def.Kind] {
				continue
			}
			points, err := p.queryMetricSeries(ctx, id, dimensions, def.Name, period, q)
			if err != nil {
				return series, err
			}
			series = append(series, cloud.MetricSeries{
				Provider:   cloud.ProviderAliyun,
				ResourceID: id,
				Metric:     def.Kind,
				MetricName: def.Name,
				Unit:       def.Unit,
				Points:     points,
			})
		}
	}
	return series, nil
}

type cmsDatapoint struct {
	Timestamp int64    `json:"timestamp"`
	Average   *float64 `json:"Average"`
	Maximum   *float64 `json:"Maximum"`
	Minimum   *float64 `json:"Minimum"`
}

func (p *Provider) queryMetricSeries(ctx context.Context, resourceID, dimensions, metricName string, period int, q cloud.MetricQuery) ([]cloud.MetricPoint, error) {
	var points []cloud.MetricPoint
	token := ""
	for {
		req := &cms.DescribeMetricListRequest{
			Namespace:  sp("acs_ecs_dashboard"),
			MetricName: sp(metricName),
			Dimensions: sp(dimensions),
			StartTime:  sp(strconv.FormatInt(q.Start.UnixMilli(), 10)),
			EndTime:    sp(strconv.FormatInt(q.End.UnixMilli(), 10)),
			Period:     sp(strconv.Itoa(period)),
			Length:     sp("1000"),
			RegionId:   sp(p.region),
		}
		if token != "" {
			req.NextToken = sp(token)
		}
		var resp *cms.DescribeMetricListResponse
		err := p.call(ctx, APIDescribeMetricList, func() error {
			var callErr error
			resp, callErr = p.cms.DescribeMetricList(req)
			return callErr
		})
		if err != nil {
			return points, err
		}
		if resp == nil || resp.Body == nil {
			break
		}
		if raw := cloud.DerefString(resp.Body.Datapoints); raw != "" && raw != "[]" {
			var dps []cmsDatapoint
			if err := json.Unmarshal([]byte(raw), &dps); err != nil {
				return points, cloud.NewAPIError(cloud.ProviderAliyun, APIDescribeMetricList, 0, "InvalidDatapoints", err.Error(), "", p.secrets...)
			}
			for _, dp := range dps {
				var v float64
				switch {
				case dp.Average != nil:
					v = *dp.Average
				case dp.Maximum != nil:
					v = *dp.Maximum
				case dp.Minimum != nil:
					v = *dp.Minimum
				default:
					continue
				}
				points = append(points, cloud.MetricPoint{
					Timestamp: time.UnixMilli(dp.Timestamp),
					Value:     v,
				})
			}
		}
		next := cloud.DerefString(resp.Body.NextToken)
		if next == "" || next == token {
			break
		}
		token = next
	}
	return points, nil
}

// call 统一执行限流 + 重试 + 错误映射。
func (p *Provider) call(ctx context.Context, api string, fn func() error) error {
	return p.retry.Do(ctx, func(attempt int) error {
		if err := p.limiter.Wait(ctx, api); err != nil {
			return err
		}
		if attempt > 0 {
			p.log.Logf("aliyun %s retry attempt=%d", api, attempt)
		}
		err := fn()
		if err == nil {
			return nil
		}
		return p.wrapErr(api, err)
	})
}

func (p *Provider) wrapErr(api string, err error) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, context.Canceled) {
		return err
	}
	var sdkErr *tea.SDKError
	if errors.As(err, &sdkErr) {
		status := 0
		if sdkErr.StatusCode != nil {
			status = *sdkErr.StatusCode
		}
		code := cloud.DerefString(sdkErr.Code)
		msg := cloud.DerefString(sdkErr.Message)
		if msg == "" {
			msg = cloud.DerefString(sdkErr.Data)
		}
		return cloud.NewAPIError(cloud.ProviderAliyun, api, status, code, msg, "", p.secrets...)
	}
	var ossPtr *oss.ServiceError
	var ossVal oss.ServiceError
	if errors.As(err, &ossPtr) {
		return cloud.NewAPIError(cloud.ProviderAliyun, api, ossPtr.StatusCode, ossPtr.Code, ossPtr.Message, ossPtr.RequestID, p.secrets...)
	}
	if errors.As(err, &ossVal) {
		return cloud.NewAPIError(cloud.ProviderAliyun, api, ossVal.StatusCode, ossVal.Code, ossVal.Message, ossVal.RequestID, p.secrets...)
	}
	var apiErr *cloud.APIError
	if errors.As(err, &apiErr) {
		return err
	}
	return cloud.NewNetworkError(cloud.ProviderAliyun, api, err, p.secrets...)
}

func sp(s string) *string { return &s }

func newOpenAPIClient(ak, sk, region, endpoint string, hc *http.Client) (*openapi.Client, error) {
	endpoint = strings.TrimPrefix(strings.TrimPrefix(endpoint, "https://"), "http://")
	cfg := &openapi.Config{
		AccessKeyId:     sp(ak),
		AccessKeySecret: sp(sk),
		RegionId:        sp(region),
		Endpoint:        sp(endpoint),
		ReadTimeout:     intPtr(30000),
		ConnectTimeout:  intPtr(10000),
	}
	if hc != nil {
		cfg.HttpClient = &daraHTTPClient{hc: hc}
	}
	return openapi.NewClient(cfg)
}

func newECSClient(creds cloud.Credentials, endpoint string, hc *http.Client) (*ecs.Client, error) {
	c, err := newOpenAPIClient(creds.AccessKey, creds.SecretKey, creds.Region, endpoint, hc)
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderAliyun, "ecs.NewClient", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	return &ecs.Client{Client: *c}, nil
}

func newVPCClient(creds cloud.Credentials, endpoint string, hc *http.Client) (*vpc.Client, error) {
	c, err := newOpenAPIClient(creds.AccessKey, creds.SecretKey, creds.Region, endpoint, hc)
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderAliyun, "vpc.NewClient", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	return &vpc.Client{Client: *c}, nil
}

func newSLBClient(creds cloud.Credentials, endpoint string, hc *http.Client) (*slb.Client, error) {
	c, err := newOpenAPIClient(creds.AccessKey, creds.SecretKey, creds.Region, endpoint, hc)
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderAliyun, "slb.NewClient", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	return &slb.Client{Client: *c}, nil
}

func newCMSClient(creds cloud.Credentials, endpoint string, hc *http.Client) (*cms.Client, error) {
	c, err := newOpenAPIClient(creds.AccessKey, creds.SecretKey, creds.Region, endpoint, hc)
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderAliyun, "cms.NewClient", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	return &cms.Client{Client: *c}, nil
}

func intPtr(v int) *int { return &v }
