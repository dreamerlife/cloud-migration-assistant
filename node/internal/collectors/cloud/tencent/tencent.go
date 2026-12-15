// Package tencent 实现腾讯云只读 API 采集（PRD D-02）。
//
// API 版本锁定：CVM/CBS/VPC 2017-03-12、CLB 2018-03-17、Monitor 2018-07-24，
// COS 使用官方 Go SDK v5（XML API）。接口清单、权限策略与限流出处见 ADR-13。
package tencent

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"time"

	cbs "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/cbs/v20170312"
	clb "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/clb/v20180317"
	"github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/common"
	cberrors "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/common/errors"
	"github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/common/profile"
	cvm "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/cvm/v20170312"
	monitor "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/monitor/v20180724"
	vpc "github.com/tencentcloud/tencentcloud-sdk-go/tencentcloud/vpc/v20170312"
	cos "github.com/tencentyun/cos-go-sdk-v5"

	"cma/node/internal/collectors/cloud"
)

// API 版本常量（锁定版本）。
const (
	CVMApiVersion     = "2017-03-12"
	CBSApiVersion     = "2017-03-12"
	VPCApiVersion     = "2017-03-12"
	CLBApiVersion     = "2018-03-17"
	MonitorApiVersion = "2018-07-24"
	COSService        = "COS XML API v5"
)

// 端点名（Options.Endpoints 的键）。
const (
	EndpointCVM     = "cvm"
	EndpointCBS     = "cbs"
	EndpointVPC     = "vpc"
	EndpointCLB     = "clb"
	EndpointMonitor = "monitor"
	EndpointCOS     = "cos"
)

// API 名（限流表与错误信息中的键）。
const (
	APIDescribeInstances      = "cvm.DescribeInstances"
	APIDescribeDisks          = "cbs.DescribeDisks"
	APIDescribeVpcs           = "vpc.DescribeVpcs"
	APIDescribeSubnets        = "vpc.DescribeSubnets"
	APIDescribeSecurityGroups = "vpc.DescribeSecurityGroups"
	APIDescribeAddresses      = "vpc.DescribeAddresses"
	APIDescribeLoadBalancers  = "clb.DescribeLoadBalancers"
	APIGetMonitorData         = "monitor.GetMonitorData"
	APICOSGetService          = "cos.GetService"
)

const (
	cvmURL     = "https://cloud.tencent.com/document/api/213/15728"
	cbsURL     = "https://cloud.tencent.com/document/product/362/16315"
	vpcURL     = "https://cloud.tencent.com/document/product/215/15755"
	clbURL     = "https://cloud.tencent.com/document/product/214/30667"
	monitorURL = "https://cloud.tencent.com/document/product/248/30343"
	cosFAQURL  = "https://cloud.tencent.com/document/faq/436/50743"
)

// RateLimits 腾讯云各接口限流配置（查询日期 2026-12-15）。
// 腾讯云限频维度：API + 接入地域 + 子账号。
var RateLimits = map[string]cloud.RateSpec{
	APIDescribeInstances: {
		QPS: 40, Burst: 40, Documented: true, Source: cvmURL,
		Note: "默认接口请求频率 40 次/秒（Limit 最大 100）",
	},
	APIDescribeDisks: {
		QPS: 100, Burst: 100, Documented: true, Source: cbsURL,
		Note: "默认接口请求频率 100 次/秒（Limit 最大 100）",
	},
	APIDescribeVpcs: {
		QPS: 100, Burst: 100, Documented: true, Source: vpcURL,
		Note: "VPC API 概览：100 次/秒",
	},
	APIDescribeSubnets: {
		QPS: 50, Burst: 50, Documented: true, Source: vpcURL,
		Note: "VPC API 概览：50 次/秒",
	},
	APIDescribeSecurityGroups: {
		QPS: 50, Burst: 50, Documented: true, Source: vpcURL,
		Note: "VPC API 概览：50 次/秒",
	},
	APIDescribeAddresses: {
		QPS: 20, Burst: 20, Documented: true, Source: vpcURL,
		Note: "VPC API 概览：20 次/秒",
	},
	APIDescribeLoadBalancers: {
		QPS: 20, Burst: 20, Documented: true, Source: clbURL,
		Note: "CLB API 概览：20 次/秒",
	},
	APIGetMonitorData: {
		QPS: 50, Burst: 50, Documented: true, Source: monitorURL,
		Note: "云监控 API 概览：GetMonitorData 50 次/秒",
	},
	APICOSGetService: {
		QPS: 5, Burst: 1, Documented: false, Source: cosFAQURL,
		Note: "COS 接口页未标注管理类接口 QPS，采用保守 5 QPS，待实测复核",
	},
}

// Provider 腾讯云只读采集实现。
type Provider struct {
	creds   cloud.Credentials
	region  string
	limiter *cloud.LimiterSet
	retry   cloud.RetryPolicy
	log     *cloud.SafeLogger
	secrets []string

	cvm     *cvm.Client
	cbs     *cbs.Client
	vpc     *vpc.Client
	clb     *clb.Client
	monitor *monitor.Client
	cos     *cos.Client
}

var _ cloud.Provider = (*Provider)(nil)

// New 构造腾讯云 Provider。
func New(creds cloud.Credentials, opts cloud.Options) (*Provider, error) {
	spec := cloud.GenerateEnvSpec(cloud.ProviderTencent)
	if creds.Provider == "" {
		creds.Provider = cloud.ProviderTencent
	}
	if creds.AccessKey == "" || creds.SecretKey == "" || creds.Region == "" {
		return nil, &cloud.MissingEnvError{Provider: cloud.ProviderTencent, Fields: []string{
			spec.AccessKey.String(), spec.SecretKey.String(), spec.Region.String(),
		}}
	}
	if creds.Provider != cloud.ProviderTencent {
		return nil, fmt.Errorf("tencent provider: unexpected provider %q", creds.Provider)
	}
	endpoints := defaultEndpoints(creds.Region)
	for k, v := range opts.Endpoints {
		if v != "" {
			endpoints[k] = v
		}
	}
	p := &Provider{
		creds:   creds,
		region:  creds.Region,
		limiter: cloud.NewLimiterSet(RateLimits, opts.LimiterHooks),
		retry:   cloud.NormalizeRetry(opts.Retry),
		log:     cloud.NewCredentialsLogger(opts.Logf, creds),
		secrets: []string{creds.AccessKey, creds.SecretKey},
	}
	cred := common.NewCredential(creds.AccessKey, creds.SecretKey)
	var rt http.RoundTripper
	if opts.HTTPClient != nil {
		rt = opts.HTTPClient.Transport
	}
	profileFor := func(endpoint string) *profile.ClientProfile {
		cp := profile.NewClientProfile()
		cp.HttpProfile.Endpoint = endpoint
		cp.HttpProfile.ReqTimeout = 30
		cp.Debug = false
		return cp
	}
	var err error
	p.cvm, err = cvm.NewClient(cred, creds.Region, profileFor(endpoints[EndpointCVM]))
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "cvm.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.cbs, err = cbs.NewClient(cred, creds.Region, profileFor(endpoints[EndpointCBS]))
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "cbs.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.vpc, err = vpc.NewClient(cred, creds.Region, profileFor(endpoints[EndpointVPC]))
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "vpc.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.clb, err = clb.NewClient(cred, creds.Region, profileFor(endpoints[EndpointCLB]))
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "clb.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.monitor, err = monitor.NewClient(cred, creds.Region, profileFor(endpoints[EndpointMonitor]))
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "monitor.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	if rt != nil {
		p.cvm.WithHttpTransport(rt)
		p.cbs.WithHttpTransport(rt)
		p.vpc.WithHttpTransport(rt)
		p.clb.WithHttpTransport(rt)
		p.monitor.WithHttpTransport(rt)
	}
	cosURL, err := url.Parse(endpoints[EndpointCOS])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderTencent, "cos.NewClient", 0, "InvalidEndpoint", err.Error(), "", p.secrets...)
	}
	authTransport := &cos.AuthorizationTransport{SecretID: creds.AccessKey, SecretKey: creds.SecretKey}
	if rt != nil {
		authTransport.Transport = rt
	}
	cosHTTP := &http.Client{Timeout: 30 * time.Second, Transport: authTransport}
	p.cos = cos.NewClient(&cos.BaseURL{ServiceURL: cosURL}, cosHTTP)
	return p, nil
}

func defaultEndpoints(region string) map[string]string {
	return map[string]string{
		EndpointCVM:     "cvm.tencentcloudapi.com",
		EndpointCBS:     "cbs.tencentcloudapi.com",
		EndpointVPC:     "vpc.tencentcloudapi.com",
		EndpointCLB:     "clb.tencentcloudapi.com",
		EndpointMonitor: "monitor.tencentcloudapi.com",
		EndpointCOS:     "https://service.cos.myqcloud.com",
	}
}

// Name 返回厂商标识。
func (p *Provider) Name() cloud.ProviderKind { return cloud.ProviderTencent }

// Region 返回地域。
func (p *Provider) Region() string { return p.region }

// Capabilities 声明腾讯云 D-02 各资源与监控指标的可得性及缺失项。
func (p *Provider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderTencent,
		Region:   p.region,
		Resources: map[cloud.ResourceKind]cloud.Capability{
			cloud.ResourceInstance:      {Supported: true, Note: "CVM DescribeInstances（2017-03-12），Limit≤100 + Offset 分页"},
			cloud.ResourceDisk:          {Supported: true, Note: "CBS DescribeDisks（2017-03-12），Limit≤100 + Offset 分页"},
			cloud.ResourceVPC:           {Supported: true, Note: "VPC DescribeVpcs（2017-03-12），Limit≤100 + Offset"},
			cloud.ResourceSubnet:        {Supported: true, Note: "VPC DescribeSubnets（2017-03-12），Limit≤100 + Offset"},
			cloud.ResourceSecurityGroup: {Supported: true, Note: "VPC DescribeSecurityGroups（2017-03-12），返回安全组清单"},
			cloud.ResourceLoadBalancer:  {Supported: true, Note: "CLB DescribeLoadBalancers（2018-03-17），Limit≤100 + Offset"},
			cloud.ResourceEIP:           {Supported: true, Note: "VPC DescribeAddresses（2017-03-12），Limit≤100 + Offset"},
			cloud.ResourceBucket:        {Supported: false, Note: "COS 可列举桶（GetService），但 COS 无直接获取桶对象数/容量/存储类型的 API；官方 FAQ 建议通过云监控指标或 ListObjects 统计，V1 标记缺失由客户导入补齐"},
		},
		Metrics: map[cloud.MetricKind]cloud.Capability{
			cloud.MetricCPU:     {Supported: true, Granularity: "60/300/3600 秒等", Retention: "文档未在接口页标注（按 14 天查询）", Note: "QCE/CVM BaseCpuUsage（宿主机采集，无需监控组件）；CpuUsage 需安装监控组件"},
			cloud.MetricMemory:  {Supported: true, RequiresAgent: true, Granularity: "60/300/3600 秒等", Note: "QCE/CVM MemUsage，需安装云服务器监控组件"},
			cloud.MetricDisk:    {Supported: true, RequiresAgent: true, Granularity: "60/300/3600 秒等", Note: "QCE/CVM CvmDiskUsage（所有磁盘最大值），需安装监控组件"},
			cloud.MetricNetwork: {Supported: true, Granularity: "60/300/3600 秒等", Note: "QCE/CVM LanOuttraffic / LanIntraffic，单位 Mbps"},
		},
		Supplements: []cloud.Supplement{
			{Item: "对象存储桶对象数、容量、存储类型", Reason: "腾讯云 COS 没有直接获取桶大小的 API（官方 FAQ 436/50743）", Fallback: cloud.FallbackCustomerImport},
			{Item: "内存/磁盘使用率监控", Reason: "MemUsage/CvmDiskUsage 依赖 CVM 监控组件上报", Fallback: cloud.FallbackHostCollect},
			{Item: "安全组规则明细", Reason: "DescribeSecurityGroups 仅返回安全组清单，规则需 DescribeSecurityGroupPolicies 另查", Fallback: cloud.FallbackCustomerImport},
		},
	}
}

// ListInstances 查询 CVM 实例列表。
func (p *Provider) ListInstances(ctx context.Context) ([]cloud.Instance, error) {
	limit := int64(100)
	out := make([]cloud.Instance, 0)
	offset := int64(0)
	for {
		var resp *cvm.DescribeInstancesResponse
		err := p.call(ctx, APIDescribeInstances, func() error {
			var callErr error
			resp, callErr = p.cvm.DescribeInstancesWithContext(ctx, &cvm.DescribeInstancesRequest{
				Offset: &offset,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, it := range resp.Response.InstanceSet {
			if it == nil {
				continue
			}
			inst := cloud.Instance{
				Provider:     cloud.ProviderTencent,
				ID:           cloud.DerefString(it.InstanceId),
				Name:         cloud.DerefString(it.InstanceName),
				Region:       p.region,
				Status:       cloud.DerefString(it.InstanceState),
				InstanceType: cloud.DerefString(it.InstanceType),
				OSName:       cloud.DerefString(it.OsName),
				VCPUs:        int(cloud.DerefInt64(it.CPU)),
				MemoryMB:     cloud.DerefInt64(it.Memory) * 1024,
				CreatedAt:    cloud.ParseCommonTime(cloud.DerefString(it.CreatedTime)),
			}
			if it.Placement != nil {
				inst.Zone = cloud.DerefString(it.Placement.Zone)
			}
			if it.VirtualPrivateCloud != nil {
				inst.VPCID = cloud.DerefString(it.VirtualPrivateCloud.VpcId)
				inst.SubnetID = cloud.DerefString(it.VirtualPrivateCloud.SubnetId)
			}
			for _, ip := range it.PrivateIpAddresses {
				if s := cloud.DerefString(ip); s != "" {
					inst.PrivateIPs = append(inst.PrivateIPs, s)
				}
			}
			for _, ip := range it.PublicIpAddresses {
				if s := cloud.DerefString(ip); s != "" {
					inst.PublicIPs = append(inst.PublicIPs, s)
				}
			}
			for _, sg := range it.SecurityGroupIds {
				if s := cloud.DerefString(sg); s != "" {
					inst.SecurityGroupIDs = append(inst.SecurityGroupIDs, s)
				}
			}
			for _, tag := range it.Tags {
				if tag == nil {
					continue
				}
				if inst.Tags == nil {
					inst.Tags = map[string]string{}
				}
				inst.Tags[cloud.DerefString(tag.Key)] = cloud.DerefString(tag.Value)
			}
			out = append(out, inst)
		}
		total := cloud.DerefInt64(resp.Response.TotalCount)
		offset += int64(len(resp.Response.InstanceSet))
		if len(resp.Response.InstanceSet) == 0 || offset >= total {
			break
		}
	}
	return out, nil
}

// ListDisks 查询 CBS 云硬盘列表。
func (p *Provider) ListDisks(ctx context.Context) ([]cloud.Disk, error) {
	limit := uint64(100)
	offset := uint64(0)
	out := make([]cloud.Disk, 0)
	for {
		var resp *cbs.DescribeDisksResponse
		err := p.call(ctx, APIDescribeDisks, func() error {
			var callErr error
			resp, callErr = p.cbs.DescribeDisksWithContext(ctx, &cbs.DescribeDisksRequest{
				Offset: &offset,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, d := range resp.Response.DiskSet {
			if d == nil {
				continue
			}
			disk := cloud.Disk{
				Provider:   cloud.ProviderTencent,
				ID:         cloud.DerefString(d.DiskId),
				Name:       cloud.DerefString(d.DiskName),
				Region:     p.region,
				Status:     cloud.DerefString(d.DiskState),
				Type:       cloud.DerefString(d.DiskType),
				InstanceID: cloud.DerefString(d.InstanceId),
				SizeGB:     int64(cloud.DerefUint64(d.DiskSize)),
				Encrypted:  cloud.DerefBool(d.Encrypt),
				CreatedAt:  cloud.ParseCommonTime(cloud.DerefString(d.CreateTime)),
			}
			if d.Placement != nil {
				disk.Zone = cloud.DerefString(d.Placement.Zone)
			}
			out = append(out, disk)
		}
		total := cloud.DerefUint64(resp.Response.TotalCount)
		offset += uint64(len(resp.Response.DiskSet))
		if len(resp.Response.DiskSet) == 0 || offset >= total {
			break
		}
	}
	return out, nil
}

// ListVPCs 查询 VPC 列表。
func (p *Provider) ListVPCs(ctx context.Context) ([]cloud.VPC, error) {
	limit := "100"
	out := make([]cloud.VPC, 0)
	offset := 0
	for {
		offStr := strconv.Itoa(offset)
		var resp *vpc.DescribeVpcsResponse
		err := p.call(ctx, APIDescribeVpcs, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeVpcsWithContext(ctx, &vpc.DescribeVpcsRequest{
				Offset: &offStr,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, v := range resp.Response.VpcSet {
			if v == nil {
				continue
			}
			out = append(out, cloud.VPC{
				Provider:  cloud.ProviderTencent,
				ID:        cloud.DerefString(v.VpcId),
				Name:      cloud.DerefString(v.VpcName),
				Region:    p.region,
				CIDR:      cloud.DerefString(v.CidrBlock),
				IsDefault: cloud.DerefBool(v.IsDefault),
				CreatedAt: cloud.ParseCommonTime(cloud.DerefString(v.CreatedTime)),
			})
		}
		total := cloud.DerefUint64(resp.Response.TotalCount)
		offset += len(resp.Response.VpcSet)
		if len(resp.Response.VpcSet) == 0 || uint64(offset) >= total {
			break
		}
	}
	return out, nil
}

// ListSubnets 查询子网列表。
func (p *Provider) ListSubnets(ctx context.Context) ([]cloud.Subnet, error) {
	limit := "100"
	out := make([]cloud.Subnet, 0)
	offset := 0
	for {
		offStr := strconv.Itoa(offset)
		var resp *vpc.DescribeSubnetsResponse
		err := p.call(ctx, APIDescribeSubnets, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeSubnetsWithContext(ctx, &vpc.DescribeSubnetsRequest{
				Offset: &offStr,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, s := range resp.Response.SubnetSet {
			if s == nil {
				continue
			}
			out = append(out, cloud.Subnet{
				Provider:     cloud.ProviderTencent,
				ID:           cloud.DerefString(s.SubnetId),
				Name:         cloud.DerefString(s.SubnetName),
				Region:       p.region,
				VPCID:        cloud.DerefString(s.VpcId),
				CIDR:         cloud.DerefString(s.CidrBlock),
				Zone:         cloud.DerefString(s.Zone),
				AvailableIPs: int64(cloud.DerefUint64(s.AvailableIpAddressCount)),
				CreatedAt:    cloud.ParseCommonTime(cloud.DerefString(s.CreatedTime)),
			})
		}
		total := cloud.DerefUint64(resp.Response.TotalCount)
		offset += len(resp.Response.SubnetSet)
		if len(resp.Response.SubnetSet) == 0 || uint64(offset) >= total {
			break
		}
	}
	return out, nil
}

// ListSecurityGroups 查询安全组列表。
func (p *Provider) ListSecurityGroups(ctx context.Context) ([]cloud.SecurityGroup, error) {
	limit := "100"
	out := make([]cloud.SecurityGroup, 0)
	offset := 0
	for {
		offStr := strconv.Itoa(offset)
		var resp *vpc.DescribeSecurityGroupsResponse
		err := p.call(ctx, APIDescribeSecurityGroups, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeSecurityGroupsWithContext(ctx, &vpc.DescribeSecurityGroupsRequest{
				Offset: &offStr,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, g := range resp.Response.SecurityGroupSet {
			if g == nil {
				continue
			}
			out = append(out, cloud.SecurityGroup{
				Provider:    cloud.ProviderTencent,
				ID:          cloud.DerefString(g.SecurityGroupId),
				Name:        cloud.DerefString(g.SecurityGroupName),
				Region:      p.region,
				Description: cloud.DerefString(g.SecurityGroupDesc),
				CreatedAt:   cloud.ParseCommonTime(cloud.DerefString(g.CreatedTime)),
			})
		}
		total := cloud.DerefUint64(resp.Response.TotalCount)
		offset += len(resp.Response.SecurityGroupSet)
		if len(resp.Response.SecurityGroupSet) == 0 || uint64(offset) >= total {
			break
		}
	}
	return out, nil
}

// ListLoadBalancers 查询 CLB 负载均衡列表。
func (p *Provider) ListLoadBalancers(ctx context.Context) ([]cloud.LoadBalancer, error) {
	limit := int64(100)
	out := make([]cloud.LoadBalancer, 0)
	offset := int64(0)
	for {
		var resp *clb.DescribeLoadBalancersResponse
		err := p.call(ctx, APIDescribeLoadBalancers, func() error {
			var callErr error
			resp, callErr = p.clb.DescribeLoadBalancersWithContext(ctx, &clb.DescribeLoadBalancersRequest{
				Offset: &offset,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, lb := range resp.Response.LoadBalancerSet {
			if lb == nil {
				continue
			}
			item := cloud.LoadBalancer{
				Provider:  cloud.ProviderTencent,
				ID:        cloud.DerefString(lb.LoadBalancerId),
				Name:      cloud.DerefString(lb.LoadBalancerName),
				Region:    p.region,
				Type:      cloud.DerefString(lb.LoadBalancerType),
				Status:    strconv.FormatUint(cloud.DerefUint64(lb.Status), 10),
				VPCID:     cloud.DerefString(lb.VpcId),
				SubnetID:  cloud.DerefString(lb.SubnetId),
				CreatedAt: cloud.ParseCommonTime(cloud.DerefString(lb.CreateTime)),
			}
			for _, vip := range lb.LoadBalancerVips {
				if s := cloud.DerefString(vip); s != "" {
					item.Addresses = append(item.Addresses, s)
				}
			}
			if len(item.Addresses) > 0 {
				item.Address = item.Addresses[0]
			}
			out = append(out, item)
		}
		total := cloud.DerefUint64(resp.Response.TotalCount)
		offset += int64(len(resp.Response.LoadBalancerSet))
		if len(resp.Response.LoadBalancerSet) == 0 || uint64(offset) >= total {
			break
		}
	}
	return out, nil
}

// ListEIPs 查询弹性公网 IP 列表。
func (p *Provider) ListEIPs(ctx context.Context) ([]cloud.EIP, error) {
	limit := int64(100)
	offset := int64(0)
	out := make([]cloud.EIP, 0)
	for {
		var resp *vpc.DescribeAddressesResponse
		err := p.call(ctx, APIDescribeAddresses, func() error {
			var callErr error
			resp, callErr = p.vpc.DescribeAddressesWithContext(ctx, &vpc.DescribeAddressesRequest{
				Offset: &offset,
				Limit:  &limit,
			})
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Response == nil {
			break
		}
		for _, a := range resp.Response.AddressSet {
			if a == nil {
				continue
			}
			out = append(out, cloud.EIP{
				Provider:     cloud.ProviderTencent,
				ID:           cloud.DerefString(a.AddressId),
				Name:         cloud.DerefString(a.AddressName),
				Region:       p.region,
				Address:      cloud.DerefString(a.AddressIp),
				Status:       cloud.DerefString(a.AddressStatus),
				InstanceID:   cloud.DerefString(a.InstanceId),
				InstanceType: cloud.DerefString(a.InstanceType),
				BandwidthMbs: int(cloud.DerefUint64(a.Bandwidth)),
				CreatedAt:    cloud.ParseCommonTime(cloud.DerefString(a.CreatedTime)),
			})
		}
		total := cloud.DerefInt64(resp.Response.TotalCount)
		offset += int64(len(resp.Response.AddressSet))
		if len(resp.Response.AddressSet) == 0 || offset >= total {
			break
		}
	}
	return out, nil
}

// ListBuckets 查询 COS 桶清单；对象数/容量/存储类型缺失并在 Notes 说明。
func (p *Provider) ListBuckets(ctx context.Context) ([]cloud.Bucket, error) {
	var res *cos.ServiceGetResult
	err := p.call(ctx, APICOSGetService, func() error {
		var callErr error
		res, _, callErr = p.cos.Service.Get(ctx, &cos.ServiceGetOptions{MaxKeys: 1000})
		return callErr
	})
	if err != nil {
		return nil, err
	}
	if res == nil {
		return []cloud.Bucket{}, nil
	}
	out := make([]cloud.Bucket, 0, len(res.Buckets))
	for _, b := range res.Buckets {
		out = append(out, cloud.Bucket{
			Provider:  cloud.ProviderTencent,
			Name:      b.Name,
			Region:    p.region,
			Location:  b.Region,
			CreatedAt: cloud.ParseCommonTime(b.CreationDate),
			Notes: []string{
				"COS 无直接获取桶对象数/容量/存储类型的 API（官方 FAQ 436/50743）；需客户导入或后续经云监控/ListObjects 补齐",
			},
		})
	}
	return out, nil
}

type metricDef struct {
	Kind cloud.MetricKind
	Name string
	Unit string
}

var metricDefs = []metricDef{
	{cloud.MetricCPU, "BaseCpuUsage", "%"},
	{cloud.MetricMemory, "MemUsage", "%"},
	{cloud.MetricDisk, "CvmDiskUsage", "%"},
	{cloud.MetricNetwork, "LanOuttraffic", "Mbps"},
	{cloud.MetricNetwork, "LanIntraffic", "Mbps"},
}

// QueryMetrics 通过 Monitor GetMonitorData 查询近 14 天指标。
func (p *Provider) QueryMetrics(ctx context.Context, q cloud.MetricQuery) ([]cloud.MetricSeries, error) {
	q, err := cloud.NormalizeMetricQuery(q)
	if err != nil {
		return nil, err
	}
	wanted := map[cloud.MetricKind]bool{}
	for _, m := range q.Metrics {
		wanted[m] = true
	}
	period := uint64(q.PeriodSeconds)
	if period == 0 {
		period = 3600
	}
	start := q.Start.Format(time.RFC3339)
	end := q.End.Format(time.RFC3339)
	var series []cloud.MetricSeries
	for _, id := range q.ResourceIDs {
		for _, def := range metricDefs {
			if !wanted[def.Kind] {
				continue
			}
			ns := "QCE/CVM"
			req := &monitor.GetMonitorDataRequest{
				Namespace:  &ns,
				MetricName: &def.Name,
				Instances: []*monitor.Instance{{
					Dimensions: []*monitor.Dimension{{
						Name:  sp("InstanceId"),
						Value: sp(id),
					}},
				}},
				Period:    &period,
				StartTime: &start,
				EndTime:   &end,
			}
			var resp *monitor.GetMonitorDataResponse
			err := p.call(ctx, APIGetMonitorData, func() error {
				var callErr error
				resp, callErr = p.monitor.GetMonitorDataWithContext(ctx, req)
				return callErr
			})
			if err != nil {
				return series, err
			}
			points := convertMonitorPoints(resp)
			series = append(series, cloud.MetricSeries{
				Provider:   cloud.ProviderTencent,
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

func convertMonitorPoints(resp *monitor.GetMonitorDataResponse) []cloud.MetricPoint {
	if resp == nil || resp.Response == nil {
		return nil
	}
	var points []cloud.MetricPoint
	for _, dp := range resp.Response.DataPoints {
		if dp == nil {
			continue
		}
		for i, ts := range dp.Timestamps {
			if i >= len(dp.Values) || ts == nil || dp.Values[i] == nil {
				continue
			}
			sec := int64(*ts)
			points = append(points, cloud.MetricPoint{
				Timestamp: time.Unix(sec, 0).UTC(),
				Value:     *dp.Values[i],
			})
		}
	}
	return points
}

// call 统一执行限流 + 重试 + 错误映射。
func (p *Provider) call(ctx context.Context, api string, fn func() error) error {
	return p.retry.Do(ctx, func(attempt int) error {
		if err := p.limiter.Wait(ctx, api); err != nil {
			return err
		}
		if attempt > 0 {
			p.log.Logf("tencent %s retry attempt=%d", api, attempt)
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
	var sdkErr *cberrors.TencentCloudSDKError
	if errors.As(err, &sdkErr) {
		return cloud.NewAPIError(cloud.ProviderTencent, api, 0, sdkErr.Code, sdkErr.Message, sdkErr.RequestId, p.secrets...)
	}
	var cosErr *cos.ErrorResponse
	if errors.As(err, &cosErr) {
		status := 0
		if cosErr.Response != nil {
			status = cosErr.Response.StatusCode
		}
		return cloud.NewAPIError(cloud.ProviderTencent, api, status, cosErr.Code, cosErr.Message, cosErr.RequestID, p.secrets...)
	}
	var apiErr *cloud.APIError
	if errors.As(err, &apiErr) {
		return err
	}
	return cloud.NewNetworkError(cloud.ProviderTencent, api, err, p.secrets...)
}

func sp(s string) *string { return &s }
