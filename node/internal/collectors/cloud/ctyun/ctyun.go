// Package ctyun 实现天翼云只读 API 采集（PRD D-02）。
//
// VPC/子网/安全组使用官方 ctyun-sdk-go（ctvpc）；ECS 列表因官方 ctecs v1.0.8 存在重复声明无法编译、
// v1.0.6 响应映射缺失 VPC/子网/IP 字段，EBS 因官方 ctebs 将 provisionedIops 声明为 string 而实测返回数字，
// 与官方 SDK 未覆盖的 ELB/EIP/云监控/ZOS OpenAPI 一并按官方 EOP 签名规范使用轻量 HTTP 客户端实现。
// API 路径与版本：/v4/ecs/list-instances、/v4/ebs/list-ebs、/v4/vpc/new-list、/v4/vpc/new-list-subnet、
// /v4/vpc/new-query-security-groups、/v4/elb/list-loadbalancer、/v4/eip/list、
// /v4.2/monitor/query-history-metric-data、/v4/oss/list-buckets（OpenAPI 2022-09-09 / 2022-10-27）。
// 接口清单、权限策略与限流出处见 ADR-13。
package ctyun

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	ctyunsdk "github.com/ctyun-it/ctyun-sdk-go/ctyun-sdk-core"
	ctvpc "github.com/ctyun-it/ctyun-sdk-go/ctyun-sdk-endpoint/ctvpc"

	"cma/node/internal/collectors/cloud"
)

// API 版本常量（锁定版本）。
const (
	ECSAPIVersion     = "2022-09-09 (/v4/ecs/list-instances)"
	EBSAPIVersion     = "v4 (/v4/ebs/list-ebs)"
	VPCAPIVersion     = "v4 (/v4/vpc/new-list)"
	ELBAPIVersion     = "2022-09-09 (/v4/elb/list-loadbalancer)"
	EIPAPIVersion     = "v4 (/v4/eip/list)"
	MonitorAPIVersion = "2022-09-09 (/v4.2/monitor/query-history-metric-data)"
	ZOSAPIVersion     = "2022-10-27 (/v4/oss/list-buckets)"
	EOPAuthVersion    = "EOP HMAC-SHA256 (ctyun-eop-request-id;eop-date)"
)

// 端点名（Options.Endpoints 的键，值为不带协议的域名或完整 URL）。
const (
	EndpointECS     = "ecs"
	EndpointEBS     = "ebs"
	EndpointVPC     = "vpc"
	EndpointELB     = "elb"
	EndpointMonitor = "monitor"
	EndpointZOS     = "zos"
)

// API 名（限流表与错误信息中的键）。
const (
	APIEcsListInstances    = "ecs.list-instances"
	APIEbsList             = "ebs.list-ebs"
	APIVpcList             = "vpc.new-list"
	APISubnetList          = "vpc.new-list-subnet"
	APISecurityGroupQuery  = "vpc.new-query-security-groups"
	APIElbListLoadbalancer = "elb.list-loadbalancer"
	APIEipList             = "eip.list"
	APIMonitorHistory      = "monitor.query-history-metric-data"
	APIZOSListBuckets      = "zos.list-buckets"
)

const (
	ecsDocURL     = "https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=25&api=8309&data=87&isNormal=1&vid=81"
	ebsDocURL     = "https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=35&api=7338&data=48&isNormal=1"
	vpcDocURL     = "https://www.ctyun.cn/document/10026755/10040788"
	subnetDocURL  = "https://www.ctyun.cn/document/10026755/10040797"
	sgDocURL      = "https://www.ctyun.cn/document/10026755/10040907"
	elbDocURL     = "https://www.ctyun.cn/document/10026756/10042251"
	eipDocURL     = "https://www.ctyun.cn/document/10026753/10040758"
	monitorDocURL = "https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=22&api=14173&data=90&isNormal=1&vid=84"
	zosDocURL     = "https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=9&api=6247&data=105&vid=99"
)

func conservative(source string) cloud.RateSpec {
	return cloud.RateSpec{
		QPS: 5, Burst: 1, Documented: false, Source: source,
		Note: "天翼云该接口公开文档未标注请求速率，采用保守 5 QPS，待实测复核",
	}
}

// RateLimits 天翼云各接口限流配置（查询日期 2026-12-15）。
var RateLimits = map[string]cloud.RateSpec{
	APIEcsListInstances: {
		QPS: 10000.0 / 60.0, Burst: 100, Documented: true, Source: ecsDocURL,
		Note: "ECS 查询云主机列表请求速率 10000 次/60 秒",
	},
	APIEbsList:             conservative(ebsDocURL),
	APIVpcList:             conservative(vpcDocURL),
	APISubnetList:          conservative(subnetDocURL),
	APISecurityGroupQuery:  conservative(sgDocURL),
	APIElbListLoadbalancer: conservative(elbDocURL),
	APIEipList:             conservative(eipDocURL),
	APIMonitorHistory: {
		QPS: 2000.0 / 60.0, Burst: 33, Documented: true, Source: monitorDocURL,
		Note: "历史监控数据查询 v4.2 请求速率 2000 次/60 秒；单次 itemNameList≤10、设备≤10",
	},
	APIZOSListBuckets: {
		QPS: 100.0 / 60.0, Burst: 1, Documented: true, Source: zosDocURL,
		Note: "ZOS OpenAPI 查询所有桶请求速率 100 次/60 秒",
	},
}

// Provider 天翼云只读采集实现。
type Provider struct {
	creds   cloud.Credentials
	region  string
	limiter *cloud.LimiterSet
	retry   cloud.RetryPolicy
	log     *cloud.SafeLogger
	secrets []string

	cred      *ctyunsdk.Credential
	vpcAPI    *ctvpc.VpcListApi
	subnetAPI *ctvpc.SubnetListApi
	sgAPI     *ctvpc.SecurityGroupQueryApi
	eop       *eopClient
	endpoints map[string]string
}

var _ cloud.Provider = (*Provider)(nil)

// New 构造天翼云 Provider。注意天翼云官方 SDK 要求 AK/SK 长度为 32。
func New(creds cloud.Credentials, opts cloud.Options) (*Provider, error) {
	spec := cloud.GenerateEnvSpec(cloud.ProviderCtyun)
	if creds.Provider == "" {
		creds.Provider = cloud.ProviderCtyun
	}
	if creds.AccessKey == "" || creds.SecretKey == "" || creds.Region == "" {
		return nil, &cloud.MissingEnvError{Provider: cloud.ProviderCtyun, Fields: []string{
			spec.AccessKey.String(), spec.SecretKey.String(), spec.Region.String(),
		}}
	}
	if creds.Provider != cloud.ProviderCtyun {
		return nil, fmt.Errorf("ctyun provider: unexpected provider %q", creds.Provider)
	}
	endpoints := defaultEndpoints()
	for k, v := range opts.Endpoints {
		if v != "" {
			endpoints[k] = v
		}
	}
	sdkCred, err := ctyunsdk.NewCredential(creds.AccessKey, creds.SecretKey)
	if err != nil {
		return nil, &cloud.APIError{
			Provider: cloud.ProviderCtyun, API: "credentials", Kind: cloud.KindAuth,
			Code: "InvalidCredential", Message: cloud.Redact("天翼云 AK/SK 格式校验失败："+err.Error(), creds.AccessKey, creds.SecretKey),
		}
	}
	httpClient := opts.HTTPClient
	if httpClient == nil {
		httpClient = &http.Client{Timeout: 30 * time.Second}
	}
	sdkCfg := &ctyunsdk.CtyunClientConfig{
		Client:    httpClient,
		HttpHooks: []ctyunsdk.HttpHook{userAgentHook{}},
	}
	client, err := ctyunsdk.NewCtyunClient(ctyunsdk.EnvironmentProd, sdkCfg)
	if err != nil {
		return nil, cloud.NewAPIError(cloud.ProviderCtyun, "sdk.NewClient", 0, "ClientInitError", err.Error(), "", creds.AccessKey, creds.SecretKey)
	}
	register := func(name ctyunsdk.EndpointName, host string) {
		client.RegisterEndpoint(ctyunsdk.EnvironmentProd, ctyunsdk.Endpoint{
			EndpointName: name,
			Url:          stripScheme(host),
		})
	}
	register(ctvpc.EndpointNameCtvpc, endpoints[EndpointVPC])

	p := &Provider{
		creds:     creds,
		region:    creds.Region,
		limiter:   cloud.NewLimiterSet(RateLimits, opts.LimiterHooks),
		retry:     cloud.NormalizeRetry(opts.Retry),
		log:       cloud.NewCredentialsLogger(opts.Logf, creds),
		secrets:   []string{creds.AccessKey, creds.SecretKey},
		cred:      sdkCred,
		vpcAPI:    ctvpc.NewVpcListApi(client),
		subnetAPI: ctvpc.NewSubnetListApi(client),
		sgAPI:     ctvpc.NewSecurityGroupQueryApi(client),
		eop:       newEOPClient(creds.AccessKey, creds.SecretKey, httpClient),
		endpoints: endpoints,
	}
	return p, nil
}

func defaultEndpoints() map[string]string {
	return map[string]string{
		EndpointECS:     "ctecs-global.ctapi.ctyun.cn",
		EndpointEBS:     "ebs-global.ctapi.ctyun.cn",
		EndpointVPC:     "ctvpc-global.ctapi.ctyun.cn",
		EndpointELB:     "ctelb-global.ctapi.ctyun.cn",
		EndpointMonitor: "monitor-global.ctapi.ctyun.cn",
		EndpointZOS:     "zos-global.ctapi.ctyun.cn",
	}
}

func stripScheme(v string) string {
	for _, prefix := range []string{"https://", "http://"} {
		if len(v) >= len(prefix) && v[:len(prefix)] == prefix {
			return v[len(prefix):]
		}
	}
	return v
}

// userAgentHook 仅添加 User-Agent，不打印请求/响应（官方默认 hook 会输出含 AK 的请求头，禁止使用）。
type userAgentHook struct{}

func (userAgentHook) BeforeRequest(_ context.Context, req *http.Request) {
	if req.Header.Get("User-Agent") == "" {
		req.Header.Set("User-Agent", "cma-node/1.0 (cloud-collector)")
	}
}
func (userAgentHook) AfterResponse(context.Context, *http.Response) {}

// Name 返回厂商标识。
func (p *Provider) Name() cloud.ProviderKind { return cloud.ProviderCtyun }

// Region 返回地域。
func (p *Provider) Region() string { return p.region }

// Capabilities 声明天翼云 D-02 各资源与监控指标的可得性及缺失项。
func (p *Provider) Capabilities() cloud.Capabilities {
	return cloud.Capabilities{
		Provider: cloud.ProviderCtyun,
		Region:   p.region,
		Resources: map[cloud.ResourceKind]cloud.Capability{
			cloud.ResourceInstance:      {Supported: true, Note: "ECS list-instances（/v4/ecs/list-instances，EOP 签名自实现：官方 ctecs SDK v1.0.8 重复声明无法编译、v1.0.6 丢失 VPC/子网/IP 字段），pageNo/pageSize（单可用区≤50，多可用区≤200）"},
			cloud.ResourceDisk:          {Supported: true, Note: "EBS list-ebs（/v4/ebs/list-ebs，官方 SDK ctebs），分页"},
			cloud.ResourceVPC:           {Supported: true, Note: "VPC new-list（/v4/vpc/new-list，官方 SDK ctvpc），pageSize≤50"},
			cloud.ResourceSubnet:        {Supported: true, Note: "VPC new-list-subnet（/v4/vpc/new-list-subnet，官方 SDK ctvpc），pageSize≤50"},
			cloud.ResourceSecurityGroup: {Supported: true, Note: "VPC new-query-security-groups（/v4/vpc/new-query-security-groups，官方 SDK ctvpc）"},
			cloud.ResourceLoadBalancer:  {Supported: true, Note: "ELB list-loadbalancer（/v4/elb/list-loadbalancer，EOP 签名自实现）"},
			cloud.ResourceEIP:           {Supported: true, Note: "EIP list（/v4/eip/list，EOP 签名自实现），pageSize≤50"},
			cloud.ResourceBucket:        {Supported: false, Note: "ZOS OpenAPI list-buckets（/v4/oss/list-buckets）可拿到桶清单与存储类型；对象数/容量接口路径（putObjectNum/getBucketStatistics）未在公开文档确认，V1 标记缺失由客户导入补齐"},
		},
		Metrics: map[cloud.MetricKind]cloud.Capability{
			cloud.MetricCPU:     {Supported: true, Granularity: "query-items period 15/60 秒；基础监控文档 5 分钟", Retention: "官方文档未标注保留期，待实测复核", Note: "云监控 service=ecs dimension=ecs，维度键 uuid，item=cpu_util（已实测通过）"},
			cloud.MetricMemory:  {Supported: true, RequiresAgent: true, Granularity: "query-items period 60 秒；基础监控文档 5 分钟", Retention: "官方文档未标注保留期，待实测复核", Note: "item=mem_util（已实测通过），镜像需安装 UVP VMTools/监控 Agent，否则无数据"},
			cloud.MetricDisk:    {Supported: true, RequiresAgent: true, Granularity: "query-items period 60 秒；基础监控文档 5 分钟", Retention: "官方文档未标注保留期，待实测复核", Note: "item=disk_util（query-items 名称：磁盘分配率；已实测通过），需安装 UVP VMTools/监控 Agent"},
			cloud.MetricNetwork: {Supported: true, Granularity: "query-items period 60 秒；基础监控文档 5 分钟", Retention: "官方文档未标注保留期，待实测复核", Note: "item=net_in_bytes_rate / net_out_bytes_rate（bps，已实测通过）"},
		},
		Supplements: []cloud.Supplement{
			{Item: "内存/磁盘使用率监控", Reason: "mem_util/disk_util 依赖 UVP VMTools 或监控 Agent，未安装时无数据", Fallback: cloud.FallbackHostCollect},
			{Item: "对象存储桶对象数、容量", Reason: "ZOS OpenAPI 公开文档可确认 list-buckets，但对象数/容量接口路径未确认（putObjectNum/getBucketStatistics 待实测）", Fallback: cloud.FallbackCustomerImport},
			{Item: "安全组规则明细", Reason: "D-02 仅要求安全组清单；规则需另行展开", Fallback: cloud.FallbackCustomerImport},
		},
	}
}

// ListInstances 查询云主机列表（EOP OpenAPI，POST /v4/ecs/list-instances）。
func (p *Provider) ListInstances(ctx context.Context) ([]cloud.Instance, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.Instance, 0)
	for {
		var ro struct {
			Results      []ctyunECSInstance `json:"results"`
			TotalCount   flexInt            `json:"totalCount"`
			CurrentCount flexInt            `json:"currentCount"`
			TotalPage    flexInt            `json:"totalPage"`
		}
		body := map[string]any{
			"regionID": p.region,
			"pageNo":   page,
			"pageSize": pageSize,
		}
		err := p.call(ctx, APIEcsListInstances, func() error {
			return p.eop.do(ctx, APIEcsListInstances, http.MethodPost, p.endpoints[EndpointECS], "/v4/ecs/list-instances", nil, body, &ro)
		})
		if err != nil {
			return nil, err
		}
		if len(ro.Results) == 0 {
			break
		}
		for _, r := range ro.Results {
			vcpus, _ := strconv.Atoi(r.Flavor.FlavorCPU.String())
			inst := cloud.Instance{
				Provider:     cloud.ProviderCtyun,
				ID:           r.InstanceID,
				Name:         r.InstanceName,
				Region:       p.region,
				Zone:         r.AzName,
				Status:       r.InstanceStatus,
				InstanceType: r.Flavor.FlavorName,
				VCPUs:        vcpus,
				MemoryMB:     int64(r.Flavor.FlavorRAM.Int()),
				OSName:       r.Image.ImageName,
				VPCID:        r.VpcID,
				CreatedAt:    cloud.ParseCommonTime(r.CreatedTime),
			}
			if r.PrivateIP != "" {
				inst.PrivateIPs = append(inst.PrivateIPs, r.PrivateIP)
			}
			if r.FloatingIP != "" {
				inst.PublicIPs = append(inst.PublicIPs, r.FloatingIP)
			}
			inst.PrivateIPs = append(inst.PrivateIPs, r.FixedIPList...)
			if len(r.SubnetIDList) > 0 {
				inst.SubnetID = r.SubnetIDList[0]
			}
			for _, nic := range r.NetworkCardList {
				if inst.SubnetID == "" && nic.SubnetID != "" {
					inst.SubnetID = nic.SubnetID
				}
				if nic.IPv4Address != "" {
					inst.PrivateIPs = append(inst.PrivateIPs, nic.IPv4Address)
				}
			}
			for _, sg := range r.SecGroupList {
				if sg.SecurityGroupID != "" {
					inst.SecurityGroupIDs = append(inst.SecurityGroupIDs, sg.SecurityGroupID)
				}
			}
			inst.PrivateIPs = dedupe(inst.PrivateIPs)
			out = append(out, inst)
		}
		if len(ro.Results) < pageSize || (ro.TotalPage.Int() > 0 && page >= ro.TotalPage.Int()) || (ro.TotalCount.Int() > 0 && len(out) >= ro.TotalCount.Int()) {
			break
		}
		page++
	}
	return out, nil
}

// ListDisks 查询云硬盘列表（EOP OpenAPI，POST /v4/ebs/list-ebs）。
// 官方 ctebs SDK 将 provisionedIops 声明为 string，实测 XSSD 盘返回数字（如 3000）会导致 JSON 反序列化失败，
// 因此改为自实现 EOP 调用并忽略无需采集的 provisionedIops 字段。
func (p *Provider) ListDisks(ctx context.Context) ([]cloud.Disk, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.Disk, 0)
	for {
		var ro struct {
			DiskList     []ctyunEBSDisk `json:"diskList"`
			CurrentCount flexInt        `json:"currentCount"`
			TotalCount   flexInt        `json:"totalCount"`
			TotalPage    flexInt        `json:"totalPage"`
		}
		body := map[string]any{
			"regionID": p.region,
			"pageNo":   page,
			"pageSize": pageSize,
		}
		err := p.call(ctx, APIEbsList, func() error {
			return p.eop.do(ctx, APIEbsList, http.MethodPost, p.endpoints[EndpointEBS], "/v4/ebs/list-ebs", nil, body, &ro)
		})
		if err != nil {
			return nil, err
		}
		if len(ro.DiskList) == 0 {
			break
		}
		for _, d := range ro.DiskList {
			disk := cloud.Disk{
				Provider:   cloud.ProviderCtyun,
				ID:         d.DiskID,
				Name:       d.DiskName,
				Region:     p.region,
				Zone:       d.AzName,
				Status:     d.DiskStatus,
				Type:       d.DiskType,
				InstanceID: d.InstanceID,
				SizeGB:     int64(d.DiskSize),
				Encrypted:  d.IsEncrypt.Bool(),
			}
			if d.CreateTime > 0 {
				disk.CreatedAt = time.UnixMilli(int64(d.CreateTime))
			}
			out = append(out, disk)
		}
		if len(ro.DiskList) < pageSize || (ro.TotalPage.Int() > 0 && page >= ro.TotalPage.Int()) {
			break
		}
		page++
	}
	return out, nil
}

// ctyunEBSDisk 云硬盘列表项（仅解析采集所需字段；provisionedIops 等字段类型不稳定，不声明）。
type ctyunEBSDisk struct {
	DiskID     string   `json:"diskID"`
	DiskName   string   `json:"diskName"`
	DiskSize   flexInt  `json:"diskSize"`
	DiskType   string   `json:"diskType"`
	DiskStatus string   `json:"diskStatus"`
	CreateTime flexInt  `json:"createTime"`
	IsEncrypt  flexBool `json:"isEncrypt"`
	InstanceID string   `json:"instanceID"`
	AzName     string   `json:"azName"`
}

// ListVPCs 查询 VPC 列表。
func (p *Provider) ListVPCs(ctx context.Context) ([]cloud.VPC, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.VPC, 0)
	for {
		var resp *ctvpc.VpcListResponse
		err := p.call(ctx, APIVpcList, func() error {
			var callErr ctyunsdk.CtyunRequestError
			resp, callErr = p.vpcAPI.Do(ctx, *p.cred, &ctvpc.VpcListRequest{
				RegionId:   p.region,
				ProjectId:  "0",
				PageNumber: page,
				PageSize:   pageSize,
			})
			if callErr != nil {
				return callErr
			}
			return nil
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || len(resp.Vpcs) == 0 {
			break
		}
		for _, v := range resp.Vpcs {
			out = append(out, cloud.VPC{
				Provider: cloud.ProviderCtyun,
				ID:       v.VpcId,
				Name:     v.Name,
				Region:   p.region,
				CIDR:     v.Cidr,
			})
		}
		if len(resp.Vpcs) < pageSize || (resp.TotalPage > 0 && page >= resp.TotalPage) {
			break
		}
		page++
	}
	return out, nil
}

// ListSubnets 查询子网列表。
func (p *Provider) ListSubnets(ctx context.Context) ([]cloud.Subnet, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.Subnet, 0)
	for {
		var resp *ctvpc.SubnetListResponse
		err := p.call(ctx, APISubnetList, func() error {
			var callErr ctyunsdk.CtyunRequestError
			resp, callErr = p.subnetAPI.Do(ctx, *p.cred, &ctvpc.SubnetListRequest{
				RegionId:   p.region,
				PageNumber: page,
				PageSize:   pageSize,
			})
			if callErr != nil {
				return callErr
			}
			return nil
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || len(resp.Subnets) == 0 {
			break
		}
		for _, s := range resp.Subnets {
			zone := ""
			if len(s.AvailabilityZones) > 0 {
				zone = s.AvailabilityZones[0]
			}
			out = append(out, cloud.Subnet{
				Provider:     cloud.ProviderCtyun,
				ID:           s.SubnetId,
				Name:         s.Name,
				Region:       p.region,
				VPCID:        s.VpcId,
				CIDR:         s.Cidr,
				Zone:         zone,
				AvailableIPs: int64(s.AvailableIpCount),
				CreatedAt:    cloud.ParseCommonTime(s.CreateAt),
			})
		}
		if len(resp.Subnets) < pageSize || (resp.TotalPage > 0 && page >= resp.TotalPage) {
			break
		}
		page++
	}
	return out, nil
}

// ListSecurityGroups 查询安全组列表。
func (p *Provider) ListSecurityGroups(ctx context.Context) ([]cloud.SecurityGroup, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.SecurityGroup, 0)
	for {
		var resp *ctvpc.SecurityGroupQueryResponse
		err := p.call(ctx, APISecurityGroupQuery, func() error {
			var callErr ctyunsdk.CtyunRequestError
			resp, callErr = p.sgAPI.Do(ctx, *p.cred, &ctvpc.SecurityGroupQueryRequest{
				RegionId:   p.region,
				PageNumber: page,
				PageSize:   pageSize,
			})
			if callErr != nil {
				return callErr
			}
			return nil
		})
		if err != nil {
			return nil, err
		}
		if resp == nil || len(resp.SecurityGroups) == 0 {
			break
		}
		for _, g := range resp.SecurityGroups {
			out = append(out, cloud.SecurityGroup{
				Provider:    cloud.ProviderCtyun,
				ID:          g.ID,
				Name:        g.SecurityGroupName,
				Region:      p.region,
				VPCID:       g.VpcID,
				Description: g.Description,
				CreatedAt:   cloud.ParseCommonTime(g.CreationTime),
			})
		}
		if len(resp.SecurityGroups) < pageSize || (resp.TotalPage > 0 && page >= resp.TotalPage) {
			break
		}
		page++
	}
	return out, nil
}

// ListLoadBalancers 查询 ELB 负载均衡列表（EOP OpenAPI）。
func (p *Provider) ListLoadBalancers(ctx context.Context) ([]cloud.LoadBalancer, error) {
	query := url.Values{}
	query.Set("regionID", p.region)
	var lbs []ctyunELB
	err := p.call(ctx, APIElbListLoadbalancer, func() error {
		return p.eop.do(ctx, APIElbListLoadbalancer, http.MethodGet, p.endpoints[EndpointELB], "/v4/elb/list-loadbalancer", query, nil, &lbs)
	})
	if err != nil {
		return nil, err
	}
	out := make([]cloud.LoadBalancer, 0, len(lbs))
	for _, lb := range lbs {
		item := cloud.LoadBalancer{
			Provider: cloud.ProviderCtyun,
			ID:       lb.ID,
			Name:     lb.Name,
			Region:   p.region,
			Type:     lb.AzName,
			Address:  lb.PrivateIPAddress,
			VPCID:    lb.VpcID,
		}
		if lb.PrivateIPAddress != "" {
			item.Addresses = append(item.Addresses, lb.PrivateIPAddress)
		}
		for _, e := range lb.EipInfo {
			if e.EipAddress != "" {
				item.Addresses = append(item.Addresses, e.EipAddress)
			}
		}
		out = append(out, item)
	}
	return out, nil
}

// ListEIPs 查询弹性公网 IP 列表（EOP OpenAPI，POST /v4/eip/list）。
func (p *Provider) ListEIPs(ctx context.Context) ([]cloud.EIP, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.EIP, 0)
	for {
		var ro struct {
			Eips         []ctyunEIP `json:"eips"`
			TotalCount   flexInt    `json:"totalCount"`
			CurrentCount flexInt    `json:"currentCount"`
			TotalPage    flexInt    `json:"totalPage"`
		}
		body := map[string]any{
			"clientToken": newRequestID(),
			"regionID":    p.region,
			"pageNo":      page,
			"pageSize":    pageSize,
		}
		err := p.call(ctx, APIEipList, func() error {
			return p.eop.do(ctx, APIEipList, http.MethodPost, p.endpoints[EndpointVPC], "/v4/eip/list", nil, body, &ro)
		})
		if err != nil {
			return nil, err
		}
		if len(ro.Eips) == 0 {
			break
		}
		for _, e := range ro.Eips {
			bw, _ := strconv.Atoi(e.Bandwidth.String())
			out = append(out, cloud.EIP{
				Provider:     cloud.ProviderCtyun,
				ID:           e.ID,
				Name:         e.Name,
				Region:       p.region,
				Address:      e.EipAddress,
				Status:       e.Status.String(),
				InstanceID:   e.AssociationID,
				InstanceType: e.AssociationType,
				BandwidthMbs: bw,
				CreatedAt:    cloud.ParseCommonTime(e.CreatedAt),
			})
		}
		if len(ro.Eips) < pageSize || (ro.TotalPage.Int() > 0 && page >= ro.TotalPage.Int()) || (ro.TotalCount.Int() > 0 && len(out) >= ro.TotalCount.Int()) {
			break
		}
		page++
	}
	return out, nil
}

// ListBuckets 通过 ZOS OpenAPI 查询桶清单（对象数/容量待补齐）。
func (p *Provider) ListBuckets(ctx context.Context) ([]cloud.Bucket, error) {
	pageSize := 50
	page := 1
	out := make([]cloud.Bucket, 0)
	for {
		query := url.Values{}
		query.Set("regionID", p.region)
		query.Set("pageNo", strconv.Itoa(page))
		query.Set("pageSize", strconv.Itoa(pageSize))
		var ro struct {
			BucketList   []ctyunZOSBucket `json:"bucketList"`
			BucketTotal  flexInt          `json:"bucketTotal"`
			TotalCount   flexInt          `json:"totalCount"`
			CurrentCount flexInt          `json:"currentCount"`
		}
		err := p.call(ctx, APIZOSListBuckets, func() error {
			return p.eop.do(ctx, APIZOSListBuckets, http.MethodGet, p.endpoints[EndpointZOS], "/v4/oss/list-buckets", query, nil, &ro)
		})
		if err != nil {
			return nil, err
		}
		if len(ro.BucketList) == 0 {
			break
		}
		for _, b := range ro.BucketList {
			out = append(out, cloud.Bucket{
				Provider:     cloud.ProviderCtyun,
				Name:         b.Bucket,
				Region:       p.region,
				Location:     b.RegionName,
				StorageClass: b.StorageType,
				CreatedAt:    cloud.ParseCommonTime(b.CreationDate),
				Notes: []string{
					"ZOS OpenAPI 对象数/容量接口（putObjectNum/getBucketStatistics）路径未在公开文档确认，待实测补齐；需客户导入或后续补齐",
				},
			})
		}
		if len(ro.BucketList) < pageSize || (ro.TotalCount.Int() > 0 && len(out) >= ro.TotalCount.Int()) || (ro.BucketTotal.Int() > 0 && len(out) >= ro.BucketTotal.Int()) {
			break
		}
		page++
	}
	return out, nil
}

type metricDef struct {
	Kind cloud.MetricKind
	Name string
	Unit string
}

// 指标名与维度键已通过天翼云云监控 OpenAPI /v4/monitor/query-items（regionID=200000002401, service=ecs,
// dimension=ecs）实测确认：维度键为 uuid，磁盘指标为 disk_util，网络指标为 net_in_bytes_rate/net_out_bytes_rate。
var metricDefs = []metricDef{
	{cloud.MetricCPU, "cpu_util", "%"},
	{cloud.MetricMemory, "mem_util", "%"},
	{cloud.MetricDisk, "disk_util", "%"},
	{cloud.MetricNetwork, "net_in_bytes_rate", "bps"},
	{cloud.MetricNetwork, "net_out_bytes_rate", "bps"},
}

// QueryMetrics 通过云监控 OpenAPI 查询历史指标。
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
	if period < 60 {
		period = 60
	}
	var series []cloud.MetricSeries
	for _, id := range q.ResourceIDs {
		for _, def := range metricDefs {
			if !wanted[def.Kind] {
				continue
			}
			body := map[string]any{
				"regionID":     p.region,
				"service":      "ecs",
				"dimension":    "ecs",
				"itemNameList": []string{def.Name},
				"startTime":    q.Start.Unix(),
				"endTime":      q.End.Unix(),
				"dimensions": []map[string]any{
					{"name": "uuid", "value": []string{id}},
				},
				"fun":    "avg",
				"period": period,
			}
			var ro struct {
				ItemList []struct {
					ItemName string `json:"itemName"`
					ItemUnit string `json:"itemUnit"`
					ItemData []struct {
						Timestamp flexInt   `json:"timestamp"`
						Time      flexInt   `json:"time"`
						Value     flexFloat `json:"value"`
					} `json:"itemData"`
				} `json:"itemList"`
			}
			err := p.call(ctx, APIMonitorHistory, func() error {
				return p.eop.do(ctx, APIMonitorHistory, http.MethodPost, p.endpoints[EndpointMonitor], "/v4.2/monitor/query-history-metric-data", nil, body, &ro)
			})
			if err != nil {
				return series, err
			}
			points := make([]cloud.MetricPoint, 0)
			for _, item := range ro.ItemList {
				for _, dp := range item.ItemData {
					ts := dp.Timestamp.Int()
					if ts == 0 {
						ts = dp.Time.Int()
					}
					if ts == 0 {
						continue
					}
					// 天翼云部分接口返回毫秒时间戳，统一归一化为秒。
					if ts > 1e12 {
						ts /= 1000
					}
					points = append(points, cloud.MetricPoint{
						Timestamp: time.Unix(int64(ts), 0).UTC(),
						Value:     dp.Value.Float64(),
					})
				}
			}
			series = append(series, cloud.MetricSeries{
				Provider:   cloud.ProviderCtyun,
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

// call 统一执行限流 + 重试 + 错误映射。
func (p *Provider) call(ctx context.Context, api string, fn func() error) error {
	return p.retry.Do(ctx, func(attempt int) error {
		if err := p.limiter.Wait(ctx, api); err != nil {
			return err
		}
		if attempt > 0 {
			p.log.Logf("ctyun %s retry attempt=%d", api, attempt)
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
	var apiErr *cloud.APIError
	if errors.As(err, &apiErr) {
		return err
	}
	var ctyunErr ctyunsdk.CtyunRequestError
	if errors.As(err, &ctyunErr) {
		status := 0
		if resp := ctyunErr.CtyunResponse(); resp != nil && resp.Response != nil {
			status = resp.Response.StatusCode
		}
		code := ctyunErr.ErrorCode()
		if status == 0 && code == "" {
			return cloud.NewNetworkError(cloud.ProviderCtyun, api, ctyunErr, p.secrets...)
		}
		return cloud.NewAPIError(cloud.ProviderCtyun, api, status, code, ctyunErr.Error(), "", p.secrets...)
	}
	return cloud.NewNetworkError(cloud.ProviderCtyun, api, err, p.secrets...)
}

func dedupe(in []string) []string {
	seen := map[string]struct{}{}
	out := in[:0]
	for _, s := range in {
		if s == "" {
			continue
		}
		if _, ok := seen[s]; ok {
			continue
		}
		seen[s] = struct{}{}
		out = append(out, s)
	}
	return out
}

// 自定义 EOP 接口的响应模型。
type ctyunECSInstance struct {
	InstanceID     string   `json:"instanceID"`
	InstanceName   string   `json:"instanceName"`
	InstanceStatus string   `json:"instanceStatus"`
	AzName         string   `json:"azName"`
	CreatedTime    string   `json:"createdTime"`
	VpcID          string   `json:"vpcID"`
	PrivateIP      string   `json:"privateIP"`
	FloatingIP     string   `json:"floatingIp"`
	FixedIPList    []string `json:"fixedIpList"`
	SubnetIDList   []string `json:"subnetIDList"`
	Flavor         struct {
		FlavorCPU  flexString `json:"flavorCPU"`
		FlavorRAM  flexInt    `json:"flavorRAM"`
		FlavorName string     `json:"flavorName"`
	} `json:"flavor"`
	Image struct {
		ImageName string `json:"imageName"`
	} `json:"image"`
	SecGroupList []struct {
		SecurityGroupID   string `json:"securityGroupID"`
		SecurityGroupName string `json:"securityGroupName"`
	} `json:"secGroupList"`
	NetworkCardList []struct {
		IPv4Address string `json:"IPv4Address"`
		SubnetID    string `json:"subnetID"`
	} `json:"networkCardList"`
}

type ctyunELB struct {
	ID               string `json:"ID"`
	Name             string `json:"name"`
	AzName           string `json:"azName"`
	VpcID            string `json:"vpcID"`
	PrivateIPAddress string `json:"privateIpAddress"`
	PrivateIPv6      string `json:"ipv6Address"`
	EipInfo          []struct {
		EipID      string  `json:"eipID"`
		EipAddress string  `json:"eipAddress"`
		Bandwidth  flexInt `json:"bandwidth"`
	} `json:"eipInfo"`
}

type ctyunEIP struct {
	ID              string     `json:"ID"`
	Name            string     `json:"name"`
	EipAddress      string     `json:"eipAddress"`
	AssociationID   string     `json:"associationID"`
	AssociationType string     `json:"associationType"`
	PrivateIP       string     `json:"privateIpAddress"`
	Bandwidth       flexString `json:"bandwidth"`
	Status          flexString `json:"status"`
	CreatedAt       string     `json:"createdAt"`
}

type ctyunZOSBucket struct {
	Bucket       string `json:"bucket"`
	RegionID     string `json:"regionID"`
	RegionName   string `json:"regionName"`
	StorageType  string `json:"storageType"`
	CreationDate string `json:"creationDate"`
	ProjectID    string `json:"projectID"`
	IsEncrypted  bool   `json:"isEncrypted"`
	AZPolicy     string `json:"AZPolicy"`
}

// flexInt 兼容数字与字符串形式的整数。
type flexInt int64

func (f *flexInt) UnmarshalJSON(b []byte) error {
	s := string(b)
	if len(s) >= 2 && s[0] == '"' {
		s = s[1 : len(s)-1]
	}
	if s == "" || s == "null" {
		*f = 0
		return nil
	}
	v, err := strconv.ParseInt(s, 10, 64)
	if err != nil {
		fl, ferr := strconv.ParseFloat(s, 64)
		if ferr != nil {
			return err
		}
		v = int64(fl)
	}
	*f = flexInt(v)
	return nil
}

func (f flexInt) Int() int { return int(f) }

// flexBool 兼容 JSON 布尔值与字符串/数字形式（部分云接口字段类型不稳定）。
type flexBool bool

func (b *flexBool) UnmarshalJSON(data []byte) error {
	s := strings.ToLower(strings.Trim(string(data), `"`))
	switch s {
	case "true", "1", "yes":
		*b = true
	default:
		*b = false
	}
	return nil
}

func (b flexBool) Bool() bool { return bool(b) }
