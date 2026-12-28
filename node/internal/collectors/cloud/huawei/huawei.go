// Package huawei 实现华为云只读 API 采集（PRD D-02）。
//
// API 版本锁定：ECS v2（ListServersDetails，/v1/{project_id}/cloudservers/detail）、
// EVS v2（ListVolumes）、VPC v2（ListVpcs/ListSubnets/ListSecurityGroups）、
// ELB v3（ListLoadBalancers）、EIP v2（ListPublicips）、CES v1（ShowMetricData）、
// OBS Go SDK v3（XML API）。接口清单、权限策略与限流出处见 ADR-13。
package huawei

import (
	"context"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/huaweicloud/huaweicloud-sdk-go-obs/obs"
	core "github.com/huaweicloud/huaweicloud-sdk-go-v3/core"
	"github.com/huaweicloud/huaweicloud-sdk-go-v3/core/auth"
	"github.com/huaweicloud/huaweicloud-sdk-go-v3/core/config"
	"github.com/huaweicloud/huaweicloud-sdk-go-v3/core/impl"
	"github.com/huaweicloud/huaweicloud-sdk-go-v3/core/sdkerr"
	cessvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/ces/v1"
	cesmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/ces/v1/model"
	ecssvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/ecs/v2"
	ecsmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/ecs/v2/model"
	eipsvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/eip/v2"
	eipmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/eip/v2/model"
	elbsvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/elb/v3"
	elbmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/elb/v3/model"
	evssvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/evs/v2"
	evsmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/evs/v2/model"
	vpcsvc "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/vpc/v2"
	vpcmodel "github.com/huaweicloud/huaweicloud-sdk-go-v3/services/vpc/v2/model"

	"cma/node/internal/collectors/cloud"
)

// API 版本常量（锁定版本）。
const (
	ECSService = "ECS v2 (ListServersDetails)"
	EVSService = "EVS v2 (ListVolumes)"
	VPCService = "VPC v2 (ListVpcs/ListSubnets/ListSecurityGroups)"
	ELBService = "ELB v3 (ListLoadBalancers)"
	EIPService = "EIP v2 (ListPublicips)"
	CESService = "CES v1 (ShowMetricData)"
	OBSService = "OBS v3 (XML API)"
)

// 端点名（Options.Endpoints 的键）。
const (
	EndpointECS = "ecs"
	EndpointEVS = "evs"
	EndpointVPC = "vpc"
	EndpointELB = "elb"
	EndpointEIP = "eip"
	EndpointCES = "ces"
	EndpointOBS = "obs"
)

// API 名（限流表与错误信息中的键）。
const (
	APIListServersDetails = "ecs.ListServersDetails"
	APIListVolumes        = "evs.ListVolumes"
	APIListVpcs           = "vpc.ListVpcs"
	APIListSubnets        = "vpc.ListSubnets"
	APIListSecurityGroups = "vpc.ListSecurityGroups"
	APIListLoadBalancers  = "elb.ListLoadBalancers"
	APIListPublicips      = "eip.ListPublicips"
	APIShowMetricData     = "ces.ShowMetricData"
	APIListBuckets        = "obs.ListBuckets"
	APIGetBucketStorage   = "obs.GetBucketStorageInfo"
)

const (
	cesDocURL = "https://support.huaweicloud.com/api-ces/ces_03_0034.html"
	ecsDocURL = "https://support.huaweicloud.com/api-ecs/ecs-api-pdf.pdf"
	evsDocURL = "https://support.huaweicloud.com/api-evs/evs_04_2005.html"
	vpcDocURL = "https://support.huaweicloud.com/api-vpc/vpc_apiv3_0003.html"
	elbDocURL = "https://support.huaweicloud.com/api-elb/ListLoadBalancers.html"
	eipDocURL = "https://support.huaweicloud.com/api-eip/eip_api_0002.html"
	obsDocURL = "https://support.huaweicloud.com/api-obs/obs_04_0054.html"
)

func conservative(source string) cloud.RateSpec {
	return cloud.RateSpec{
		QPS: 5, Burst: 1, Documented: false, Source: source,
		Note: "华为云该接口公开文档未标注单接口限流值，采用保守 5 QPS，待实测复核",
	}
}

// RateLimits 华为云各接口限流配置（查询日期 2026-12-15）。
var RateLimits = map[string]cloud.RateSpec{
	APIListServersDetails: conservative(ecsDocURL),
	APIListVolumes:        conservative(evsDocURL),
	APIListVpcs:           conservative(vpcDocURL),
	APIListSubnets:        conservative(vpcDocURL),
	APIListSecurityGroups: conservative(vpcDocURL),
	APIListLoadBalancers:  conservative(elbDocURL),
	APIListPublicips:      conservative(eipDocURL),
	APIShowMetricData: {
		QPS: 500.0 / 60.0, Burst: 8, Documented: true, Source: cesDocURL,
		Note: "CES ShowMetricData/BatchListMetricData 单接口 500 次/分钟；超限返回 ces.0429 或 429",
	},
	APIListBuckets:      conservative(obsDocURL),
	APIGetBucketStorage: conservative(obsDocURL),
}

// Provider 华为云只读采集实现。
type Provider struct {
	creds   cloud.Credentials
	region  string
	project string
	limiter *cloud.LimiterSet
	retry   cloud.RetryPolicy
	log     *cloud.SafeLogger
	secrets []string

	ecs *ecssvc.EcsClient
	evs *evssvc.EvsClient
	vpc *vpcsvc.VpcClient
	elb *elbsvc.ElbClient
	eip *eipsvc.EipClient
	ces *cessvc.CesClient
	obs *obs.ObsClient
}

var _ cloud.Provider = (*Provider)(nil)

// New 构造华为云 Provider；华为云服务 API 需要 project_id，请设置 HUAWEI_PROJECT_ID（或别名）。
func New(creds cloud.Credentials, opts cloud.Options) (*Provider, error) {
	spec := cloud.GenerateEnvSpec(cloud.ProviderHuawei)
	if creds.Provider == "" {
		creds.Provider = cloud.ProviderHuawei
	}
	if creds.AccessKey == "" || creds.SecretKey == "" || creds.Region == "" {
		return nil, &cloud.MissingEnvError{Provider: cloud.ProviderHuawei, Fields: []string{
			spec.AccessKey.String(), spec.SecretKey.String(), spec.Region.String(),
		}}
	}
	if creds.ProjectID == "" && opts.HTTPClient != nil {
		return nil, &cloud.MissingEnvError{Provider: cloud.ProviderHuawei, Fields: []string{spec.ProjectID.String()}}
	}
	if creds.Provider != cloud.ProviderHuawei {
		return nil, fmt.Errorf("huawei provider: unexpected provider %q", creds.Provider)
	}
	endpoints := defaultEndpoints(creds.Region)
	for k, v := range opts.Endpoints {
		if v != "" {
			endpoints[k] = v
		}
	}
	httpCfg := config.DefaultHttpConfig()
	httpCfg.Timeout = 30 * time.Second
	httpCfg.Retries = 0 // 由外层 RetryPolicy 统一重试 3 次
	if opts.HTTPClient != nil && opts.HTTPClient.Transport != nil {
		httpCfg.RoundTripper = opts.HTTPClient.Transport
	}
	builder := auth.NewBasicCredentialsBuilder().WithAk(creds.AccessKey).WithSk(creds.SecretKey)
	if creds.ProjectID != "" {
		builder.WithProjectId(creds.ProjectID)
	}
	baseCred, err := builder.SafeBuild()
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "auth.NewCredentials", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	var cred auth.ICredential = baseCred
	if creds.ProjectID == "" {
		// 未提供 HUAWEI_PROJECT_ID 时，通过 IAM 自动查询地域对应的项目 ID（凭证仅用于 SDK 签名请求）。
		resolved, resolveErr := baseCred.ProcessAuthParams(impl.NewDefaultHttpClient(httpCfg), creds.Region)
		if resolveErr != nil {
			return nil, cloud.NewAPIError(cloud.ProviderHuawei, "iam.ListProjects", 0, "ProjectIdDiscoveryFailed",
				cloud.Redact(resolveErr.Error(), creds.AccessKey, creds.SecretKey)+"（请设置 HUAWEI_PROJECT_ID）", "", creds.AccessKey, creds.SecretKey)
		}
		cred = resolved
		if bc, ok := resolved.(*auth.BasicCredentials); ok {
			creds.ProjectID = bc.ProjectId
		}
	}
	p := &Provider{
		creds:   creds,
		region:  creds.Region,
		project: creds.ProjectID,
		limiter: cloud.NewLimiterSet(RateLimits, opts.LimiterHooks),
		retry:   cloud.NormalizeRetry(opts.Retry),
		log:     cloud.NewCredentialsLogger(opts.Logf, creds),
		secrets: []string{creds.AccessKey, creds.SecretKey},
	}
	newHC := func(endpoint string) (*core.HcHttpClient, error) {
		return core.NewHcHttpClientBuilder().
			WithCredential(cred).
			WithEndpoints([]string{endpoint}).
			WithHttpConfig(httpCfg).
			SafeBuild()
	}
	hcECS, err := newHC(endpoints[EndpointECS])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "ecs.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	hcEVS, err := newHC(endpoints[EndpointEVS])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "evs.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	hcVPC, err := newHC(endpoints[EndpointVPC])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "vpc.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	hcELB, err := newHC(endpoints[EndpointELB])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "elb.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	hcEIP, err := newHC(endpoints[EndpointEIP])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "eip.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	hcCES, err := newHC(endpoints[EndpointCES])
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "ces.NewClient", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.ecs = ecssvc.NewEcsClient(hcECS)
	p.evs = evssvc.NewEvsClient(hcEVS)
	p.vpc = vpcsvc.NewVpcClient(hcVPC)
	p.elb = elbsvc.NewElbClient(hcELB)
	p.eip = eipsvc.NewEipClient(hcEIP)
	p.ces = cessvc.NewCesClient(hcCES)

	var obsClient *obs.ObsClient
	if opts.HTTPClient != nil {
		obsClient, err = obs.New(creds.AccessKey, creds.SecretKey, endpoints[EndpointOBS], obs.WithHttpClient(opts.HTTPClient))
	} else {
		obsClient, err = obs.New(creds.AccessKey, creds.SecretKey, endpoints[EndpointOBS])
	}
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderHuawei, "obs.New", 0, "ClientInitError", err.Error(), "", p.secrets...)
	}
	p.obs = obsClient
	return p, nil
}

func defaultEndpoints(region string) map[string]string {
	base := "." + region + ".myhuaweicloud.com"
	return map[string]string{
		EndpointECS: "https://ecs" + base,
		EndpointEVS: "https://evs" + base,
		EndpointVPC: "https://vpc" + base,
		EndpointELB: "https://elb" + base,
		EndpointEIP: "https://vpc" + base, // EIP v2（ListPublicips）与 VPC 共用 VPC 终端节点
		EndpointCES: "https://ces" + base,
		EndpointOBS: "https://obs" + base,
	}
}

// Name 返回厂商标识。
func (p *Provider) Name() cloud.ProviderKind { return cloud.ProviderHuawei }

// Region 返回地域。
func (p *Provider) Region() string { return p.region }

// Capabilities 声明华为云 D-02 各资源与指标的可得性及缺失项。
func (p *Provider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderHuawei,
		Region:   p.region,
		Resources: map[cloud.ResourceKind]cloud.Capability{
			cloud.ResourceInstance:      {Supported: true, Note: "ECS ListServersDetails（v2，GET /v1/{project_id}/cloudservers/detail），marker/limit 分页；project ID 可由 HUAWEI_PROJECT_ID 提供或经 IAM 自动查询"},
			cloud.ResourceDisk:          {Supported: true, Note: "EVS ListVolumes（v2，/v2/{project_id}/cloudvolumes/detail），marker/limit 分页"},
			cloud.ResourceVPC:           {Supported: true, Note: "VPC ListVpcs（v2），marker/limit 分页，单次最多 2000"},
			cloud.ResourceSubnet:        {Supported: true, Note: "VPC ListSubnets（v2），marker/limit 分页"},
			cloud.ResourceSecurityGroup: {Supported: true, Note: "VPC ListSecurityGroups（v2），返回安全组清单（含规则）"},
			cloud.ResourceLoadBalancer:  {Supported: true, Note: "ELB ListLoadBalancers（v3，/v3/{project_id}/elb/loadbalancers），limit 最大 2000"},
			cloud.ResourceEIP:           {Supported: true, Note: "EIP ListPublicips（v2，/v2.0/{project_id}/publicips），marker/limit 分页"},
			cloud.ResourceBucket:        {Supported: true, Note: "OBS ListBuckets + GetBucketStorageInfo（对象数、容量、Standard/Warm/Cold 分类型统计）；存量信息后台统计有时延"},
		},
		Metrics: map[cloud.MetricKind]cloud.Capability{
			cloud.MetricCPU:     {Supported: true, Granularity: "60/300/1200/3600 秒等（CES Period）", Retention: "文档未在接口页标注（按 14 天查询）", Note: "CES SYS.ECS cpu_util，无需 Agent"},
			cloud.MetricMemory:  {Supported: true, RequiresAgent: true, Granularity: "60/300/1200/3600 秒等", Note: "CES SYS.ECS mem_util，需在云主机安装云监控 Agent（Telescope）"},
			cloud.MetricDisk:    {Supported: true, RequiresAgent: true, Granularity: "60/300/1200/3600 秒等", Note: "CES SYS.ECS disk_util_inband，需安装云监控 Agent"},
			cloud.MetricNetwork: {Supported: true, Granularity: "60/300/1200/3600 秒等", Note: "CES SYS.ECS network_incoming_bytes_rate_inband / network_outgoing_bytes_rate_inband"},
		},
		Supplements: []cloud.Supplement{
			{Item: "内存/磁盘使用率监控", Reason: "依赖云监控 Agent 上报，未安装 Agent 的实例无数据", Fallback: cloud.FallbackHostCollect},
			{Item: "OBS 桶对象数/容量", Reason: "GetBucketStorageInfo 由后台统计存在时延，且默认只读策略可能不含 obs:bucket:GetBucketStorage", Fallback: cloud.FallbackNone},
			{Item: "安全组规则明细", Reason: "ListSecurityGroups 响应内嵌规则，若需逐条展开已包含", Fallback: cloud.FallbackNone},
		},
	}
}

// ListInstances 查询 ECS 云服务器列表。
func (p *Provider) ListInstances(ctx context.Context) ([]cloud.Instance, error) {
	limit := int32(100)
	marker := ""
	out := make([]cloud.Instance, 0)
	for {
		req := &ecsmodel.ListServersDetailsRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *ecsmodel.ListServersDetailsResponse
		err := p.call(ctx, APIListServersDetails, func() error {
			var callErr error
			resp, callErr = p.ecs.ListServersDetails(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Servers == nil || len(*resp.Servers) == 0 {
			break
		}
		servers := *resp.Servers
		for i := range servers {
			out = append(out, convertServer(p.region, &servers[i]))
		}
		if len(servers) < int(limit) {
			break
		}
		next := servers[len(servers)-1].Id
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

func convertServer(region string, s *ecsmodel.ServerDetail) cloud.Instance {
	inst := cloud.Instance{
		Provider:  cloud.ProviderHuawei,
		ID:        s.Id,
		Name:      s.Name,
		Region:    region,
		Zone:      s.OSEXTAZavailabilityZone,
		Status:    s.Status,
		OSName:    s.Metadata["os_name"],
		CreatedAt: cloud.ParseCommonTime(s.Created),
	}
	if s.Flavor != nil {
		inst.InstanceType = s.Flavor.Name
		inst.VCPUs, _ = strconv.Atoi(s.Flavor.Vcpus)
		inst.MemoryMB, _ = strconv.ParseInt(s.Flavor.Ram, 10, 64)
	}
	if s.Image != nil {
		if inst.OSName == "" {
			inst.OSName = s.Image.Id
		}
	}
	for _, addrs := range s.Addresses {
		for _, a := range addrs {
			if a.Addr == "" {
				continue
			}
			if a.OSEXTIPStype != nil && a.OSEXTIPStype.Value() == "floating" {
				inst.PublicIPs = append(inst.PublicIPs, a.Addr)
			} else {
				inst.PrivateIPs = append(inst.PrivateIPs, a.Addr)
			}
		}
	}
	if len(s.SecurityGroups) > 0 {
		for _, sg := range s.SecurityGroups {
			inst.SecurityGroupIDs = append(inst.SecurityGroupIDs, sg.Id)
		}
	}
	if nics := s.NetworkInterfaces; nics != nil && len(*nics) > 0 {
		for _, nic := range *nics {
			if nic.SubnetId != nil && *nic.SubnetId != "" && inst.SubnetID == "" {
				inst.SubnetID = *nic.SubnetId
			}
		}
	}
	if vpcID := s.Metadata["vpc_id"]; vpcID != "" {
		inst.VPCID = vpcID
	}
	if s.Tags != nil {
		for _, tag := range *s.Tags {
			k, v, ok := strings.Cut(tag, "=")
			if !ok {
				k, v = tag, ""
			}
			if k != "" {
				if inst.Tags == nil {
					inst.Tags = map[string]string{}
				}
				inst.Tags[k] = v
			}
		}
	}
	return inst
}

// ListDisks 查询 EVS 云硬盘列表。
func (p *Provider) ListDisks(ctx context.Context) ([]cloud.Disk, error) {
	limit := int32(100)
	marker := ""
	out := make([]cloud.Disk, 0)
	for {
		req := &evsmodel.ListVolumesRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *evsmodel.ListVolumesResponse
		err := p.call(ctx, APIListVolumes, func() error {
			var callErr error
			resp, callErr = p.evs.ListVolumes(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Volumes == nil || len(*resp.Volumes) == 0 {
			break
		}
		vols := *resp.Volumes
		for i := range vols {
			v := &vols[i]
			disk := cloud.Disk{
				Provider:  cloud.ProviderHuawei,
				ID:        v.Id,
				Name:      v.Name,
				Region:    p.region,
				Zone:      v.AvailabilityZone,
				Status:    v.Status,
				Type:      v.VolumeType,
				SizeGB:    int64(v.Size),
				CreatedAt: cloud.ParseCommonTime(v.CreatedAt),
			}
			if v.Encrypted != nil {
				disk.Encrypted = *v.Encrypted
			}
			if len(v.Attachments) > 0 {
				disk.InstanceID = v.Attachments[0].ServerId
			}
			out = append(out, disk)
		}
		if len(vols) < int(limit) {
			break
		}
		next := vols[len(vols)-1].Id
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListVPCs 查询 VPC 列表。
func (p *Provider) ListVPCs(ctx context.Context) ([]cloud.VPC, error) {
	limit := int32(200)
	marker := ""
	out := make([]cloud.VPC, 0)
	for {
		req := &vpcmodel.ListVpcsRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *vpcmodel.ListVpcsResponse
		err := p.call(ctx, APIListVpcs, func() error {
			var callErr error
			resp, callErr = p.vpc.ListVpcs(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Vpcs == nil || len(*resp.Vpcs) == 0 {
			break
		}
		vpcs := *resp.Vpcs
		for i := range vpcs {
			v := &vpcs[i]
			vpc := cloud.VPC{
				Provider: cloud.ProviderHuawei,
				ID:       v.Id,
				Name:     v.Name,
				Region:   p.region,
				CIDR:     v.Cidr,
				Status:   v.Status.Value(),
			}
			if v.CreatedAt != nil {
				vpc.CreatedAt = time.Time(*v.CreatedAt)
			}
			out = append(out, vpc)
		}
		if len(vpcs) < int(limit) {
			break
		}
		next := vpcs[len(vpcs)-1].Id
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListSubnets 查询子网列表。
func (p *Provider) ListSubnets(ctx context.Context) ([]cloud.Subnet, error) {
	limit := int32(200)
	marker := ""
	out := make([]cloud.Subnet, 0)
	for {
		req := &vpcmodel.ListSubnetsRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *vpcmodel.ListSubnetsResponse
		err := p.call(ctx, APIListSubnets, func() error {
			var callErr error
			resp, callErr = p.vpc.ListSubnets(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Subnets == nil || len(*resp.Subnets) == 0 {
			break
		}
		subnets := *resp.Subnets
		for i := range subnets {
			s := &subnets[i]
			out = append(out, cloud.Subnet{
				Provider: cloud.ProviderHuawei,
				ID:       s.Id,
				Name:     s.Name,
				Region:   p.region,
				VPCID:    s.VpcId,
				CIDR:     s.Cidr,
				Zone:     s.AvailabilityZone,
				Status:   s.Status.Value(),
			})
		}
		if len(subnets) < int(limit) {
			break
		}
		next := subnets[len(subnets)-1].Id
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListSecurityGroups 查询安全组列表。
func (p *Provider) ListSecurityGroups(ctx context.Context) ([]cloud.SecurityGroup, error) {
	limit := int32(200)
	marker := ""
	out := make([]cloud.SecurityGroup, 0)
	for {
		req := &vpcmodel.ListSecurityGroupsRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *vpcmodel.ListSecurityGroupsResponse
		err := p.call(ctx, APIListSecurityGroups, func() error {
			var callErr error
			resp, callErr = p.vpc.ListSecurityGroups(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.SecurityGroups == nil || len(*resp.SecurityGroups) == 0 {
			break
		}
		groups := *resp.SecurityGroups
		for i := range groups {
			g := &groups[i]
			sg := cloud.SecurityGroup{
				Provider: cloud.ProviderHuawei,
				ID:       g.Id,
				Name:     g.Name,
				Region:   p.region,
			}
			if g.VpcId != nil {
				sg.VPCID = *g.VpcId
			}
			if g.Description != nil {
				sg.Description = *g.Description
			}
			out = append(out, sg)
		}
		if len(groups) < int(limit) {
			break
		}
		next := groups[len(groups)-1].Id
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListLoadBalancers 查询 ELB 负载均衡器列表。
func (p *Provider) ListLoadBalancers(ctx context.Context) ([]cloud.LoadBalancer, error) {
	limit := int32(200)
	out := make([]cloud.LoadBalancer, 0)
	marker := ""
	for {
		req := &elbmodel.ListLoadBalancersRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *elbmodel.ListLoadBalancersResponse
		err := p.call(ctx, APIListLoadBalancers, func() error {
			var callErr error
			resp, callErr = p.elb.ListLoadBalancers(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Loadbalancers == nil || len(*resp.Loadbalancers) == 0 {
			break
		}
		lbs := *resp.Loadbalancers
		for i := range lbs {
			lb := &lbs[i]
			item := cloud.LoadBalancer{
				Provider:  cloud.ProviderHuawei,
				ID:        lb.Id,
				Name:      lb.Name,
				Region:    p.region,
				Type:      lb.Provider,
				Status:    lb.ProvisioningStatus,
				Address:   lb.VipAddress,
				VPCID:     lb.VpcId,
				SubnetID:  lb.VipSubnetCidrId,
				CreatedAt: cloud.ParseCommonTime(lb.CreatedAt),
			}
			for _, pub := range lb.Publicips {
				if pub.PublicipAddress != "" {
					item.Addresses = append(item.Addresses, pub.PublicipAddress)
				}
			}
			out = append(out, item)
		}
		next := ""
		if resp.PageInfo != nil && resp.PageInfo.NextMarker != nil {
			next = *resp.PageInfo.NextMarker
		}
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListEIPs 查询弹性公网 IP 列表。
func (p *Provider) ListEIPs(ctx context.Context) ([]cloud.EIP, error) {
	limit := int32(200)
	marker := ""
	out := make([]cloud.EIP, 0)
	for {
		req := &eipmodel.ListPublicipsRequest{Limit: &limit}
		if marker != "" {
			req.Marker = &marker
		}
		var resp *eipmodel.ListPublicipsResponse
		err := p.call(ctx, APIListPublicips, func() error {
			var callErr error
			resp, callErr = p.eip.ListPublicips(req)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || resp.Publicips == nil || len(*resp.Publicips) == 0 {
			break
		}
		ips := *resp.Publicips
		for i := range ips {
			e := &ips[i]
			item := cloud.EIP{
				Provider: cloud.ProviderHuawei,
				Region:   p.region,
			}
			if e.Id != nil {
				item.ID = *e.Id
			}
			if e.PublicIpAddress != nil {
				item.Address = *e.PublicIpAddress
			}
			if e.Status != nil {
				item.Status = e.Status.Value()
			}
			if e.Type != nil {
				item.InstanceType = *e.Type
			}
			if e.BandwidthSize != nil {
				item.BandwidthMbs = int(*e.BandwidthSize)
			}
			if e.CreateTime != nil {
				item.CreatedAt = cloud.ParseCommonTime(*e.CreateTime)
			}
			if e.PortId != nil {
				item.InstanceID = *e.PortId
			}
			out = append(out, item)
		}
		if len(ips) < int(limit) {
			break
		}
		next := ""
		if ips[len(ips)-1].Id != nil {
			next = *ips[len(ips)-1].Id
		}
		if next == "" || next == marker {
			break
		}
		marker = next
	}
	return out, nil
}

// ListBuckets 查询 OBS 桶清单及对象数/容量/存储类型。
func (p *Provider) ListBuckets(ctx context.Context) ([]cloud.Bucket, error) {
	out := make([]cloud.Bucket, 0)
	marker := ""
	for {
		input := &obs.ListBucketsInput{MaxKeys: 1000, Marker: marker}
		var resp *obs.ListBucketsOutput
		err := p.call(ctx, APIListBuckets, func() error {
			var callErr error
			resp, callErr = p.obs.ListBuckets(input)
			return callErr
		})
		if err != nil {
			return nil, err
		}
		if resp == nil {
			break
		}
		for _, b := range resp.Buckets {
			bucket := cloud.Bucket{
				Provider:  cloud.ProviderHuawei,
				Name:      b.Name,
				Region:    p.region,
				Location:  b.Location,
				CreatedAt: b.CreationDate,
			}
			var info *obs.GetBucketStorageInfoOutput
			statErr := p.call(ctx, APIGetBucketStorage, func() error {
				var callErr error
				info, callErr = p.obs.GetBucketStorageInfo(b.Name)
				return callErr
			})
			if statErr != nil {
				p.log.Logf("obs bucket storage failed: %s", cloud.Redact(statErr.Error(), p.secrets...))
				bucket.Notes = append(bucket.Notes, "对象数与容量获取失败，需客户导入补齐")
			} else if info != nil {
				bucket.ObjectCount = cloud.Int64Ptr(info.ObjectNumber)
				bucket.SizeBytes = cloud.Int64Ptr(info.Size)
				for _, sc := range []cloud.BucketStorageClass{
					{Class: "Standard", ObjectCount: info.Standard.ObjectNumber, SizeBytes: info.Standard.Size},
					{Class: "Warm", ObjectCount: info.Warm.ObjectNumber, SizeBytes: info.Warm.Size},
					{Class: "Cold", ObjectCount: info.Cold.ObjectNumber, SizeBytes: info.Cold.Size},
				} {
					if sc.ObjectCount > 0 || sc.SizeBytes > 0 {
						bucket.StorageClasses = append(bucket.StorageClasses, sc)
					}
				}
			}
			out = append(out, bucket)
		}
		if !resp.IsTruncated || resp.NextMarker == "" || resp.NextMarker == marker {
			break
		}
		marker = resp.NextMarker
	}
	return out, nil
}

type metricDef struct {
	Kind cloud.MetricKind
	Name string
	Unit string
}

var metricDefs = []metricDef{
	{cloud.MetricCPU, "cpu_util", "%"},
	{cloud.MetricMemory, "mem_util", "%"},
	{cloud.MetricDisk, "disk_util_inband", "%"},
	{cloud.MetricNetwork, "network_incoming_bytes_rate_inband", "Byte/s"},
	{cloud.MetricNetwork, "network_outgoing_bytes_rate_inband", "Byte/s"},
}

// QueryMetrics 通过 CES ShowMetricData 查询近 14 天指标。
func (p *Provider) QueryMetrics(ctx context.Context, q cloud.MetricQuery) ([]cloud.MetricSeries, error) {
	q, err := cloud.NormalizeMetricQuery(q)
	if err != nil {
		return nil, err
	}
	wanted := map[cloud.MetricKind]bool{}
	for _, m := range q.Metrics {
		wanted[m] = true
	}
	period, err := cesPeriod(q.PeriodSeconds)
	if err != nil {
		return nil, err
	}
	var series []cloud.MetricSeries
	for _, id := range q.ResourceIDs {
		for _, def := range metricDefs {
			if !wanted[def.Kind] {
				continue
			}
			points, err := p.queryMetricSeries(ctx, id, def.Name, period, q)
			if err != nil {
				return series, err
			}
			series = append(series, cloud.MetricSeries{
				Provider:   cloud.ProviderHuawei,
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

func cesPeriod(seconds int) (cesmodel.ShowMetricDataRequestPeriod, error) {
	enum := cesmodel.GetShowMetricDataRequestPeriodEnum()
	switch seconds {
	case 60:
		return enum.E_60, nil
	case 300:
		return enum.E_300, nil
	case 1200:
		return enum.E_1200, nil
	case 3600, 0:
		return enum.E_3600, nil
	case 14400:
		return enum.E_14400, nil
	case 86400:
		return enum.E_86400, nil
	default:
		return enum.E_3600, nil
	}
}

func (p *Provider) queryMetricSeries(ctx context.Context, resourceID, metricName string, period cesmodel.ShowMetricDataRequestPeriod, q cloud.MetricQuery) ([]cloud.MetricPoint, error) {
	req := &cesmodel.ShowMetricDataRequest{
		Namespace:  "SYS.ECS",
		MetricName: metricName,
		Dim0:       "instance_id," + resourceID,
		Filter:     cesmodel.GetShowMetricDataRequestFilterEnum().AVERAGE,
		Period:     period,
		From:       q.Start.UnixMilli(),
		To:         q.End.UnixMilli(),
	}
	var resp *cesmodel.ShowMetricDataResponse
	err := p.call(ctx, APIShowMetricData, func() error {
		var callErr error
		resp, callErr = p.ces.ShowMetricData(req)
		return callErr
	})
	if err != nil {
		return nil, err
	}
	if resp == nil || resp.Datapoints == nil {
		return nil, nil
	}
	points := make([]cloud.MetricPoint, 0, len(*resp.Datapoints))
	for _, dp := range *resp.Datapoints {
		if dp.Average == nil {
			continue
		}
		points = append(points, cloud.MetricPoint{
			Timestamp: time.UnixMilli(dp.Timestamp),
			Value:     *dp.Average,
		})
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
			p.log.Logf("huawei %s retry attempt=%d", api, attempt)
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
	var sdkErr *sdkerr.ServiceResponseError
	if errors.As(err, &sdkErr) {
		return cloud.NewAPIError(cloud.ProviderHuawei, api, sdkErr.StatusCode, sdkErr.ErrorCode, sdkErr.ErrorMessage, sdkErr.RequestId, p.secrets...)
	}
	var obsPtr *obs.ObsError
	var obsVal obs.ObsError
	if errors.As(err, &obsPtr) {
		return p.obsAPIError(api, obsPtr.Status, obsPtr.Code, obsPtr.Message, obsPtr.RequestId)
	}
	if errors.As(err, &obsVal) {
		return p.obsAPIError(api, obsVal.Status, obsVal.Code, obsVal.Message, obsVal.RequestId)
	}
	var apiErr *cloud.APIError
	if errors.As(err, &apiErr) {
		return err
	}
	return cloud.NewNetworkError(cloud.ProviderHuawei, api, err, p.secrets...)
}

func (p *Provider) obsAPIError(api, obsStatus, code, message, requestID string) error {
	status := 0
	if fields := strings.Fields(obsStatus); len(fields) > 0 {
		status, _ = strconv.Atoi(fields[0])
	}
	return cloud.NewAPIError(cloud.ProviderHuawei, api, status, code, message, requestID, p.secrets...)
}
