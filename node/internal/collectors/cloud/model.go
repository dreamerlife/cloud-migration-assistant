package cloud

import "time"

// ProviderKind 云厂商标识。
type ProviderKind string

// 四家云厂商。
const (
	ProviderAliyun  ProviderKind = "aliyun"
	ProviderHuawei  ProviderKind = "huawei"
	ProviderTencent ProviderKind = "tencent"
	ProviderCtyun   ProviderKind = "ctyun"
)

// ResourceKind D-02 要求的资源类型。
type ResourceKind string

// D-02 资源类型枚举。
const (
	ResourceInstance      ResourceKind = "instance"
	ResourceDisk          ResourceKind = "disk"
	ResourceVPC           ResourceKind = "vpc"
	ResourceSubnet        ResourceKind = "subnet"
	ResourceSecurityGroup ResourceKind = "security_group"
	ResourceLoadBalancer  ResourceKind = "load_balancer"
	ResourceEIP           ResourceKind = "eip"
	ResourceBucket        ResourceKind = "bucket"
)

// MetricKind D-02 要求的近 14 天监控指标类别。
type MetricKind string

// D-02 监控指标类别。
const (
	MetricCPU     MetricKind = "cpu"
	MetricMemory  MetricKind = "memory"
	MetricDisk    MetricKind = "disk"
	MetricNetwork MetricKind = "network"
)

// Capability 描述某一资源或监控指标的数据可得性。
type Capability struct {
	// Supported 是否存在公开只读 API 可拿到该项数据。
	Supported bool `json:"supported"`
	// RequiresAgent 是否依赖云主机内监控 Agent（或 VMTools）才能拿到数据。
	RequiresAgent bool `json:"requires_agent,omitempty"`
	// Granularity 监控指标的最小/原始粒度或接口的默认分页粒度。
	Granularity string `json:"granularity,omitempty"`
	// Retention 监控指标的数据保留期（文档口径）。
	Retention string `json:"retention,omitempty"`
	// Note 说明与限制（分页、跨地域、时延、权限等）。
	Note string `json:"note,omitempty"`
}

// SupplementFallback 缺失项补齐方式（门禁要求：主机内采集或客户导入）。
type SupplementFallback string

// 缺失项补齐方式。
const (
	FallbackHostCollect    SupplementFallback = "host_collect"
	FallbackCustomerImport SupplementFallback = "customer_import"
	FallbackMonitorAPI     SupplementFallback = "monitor_api"
	FallbackNone           SupplementFallback = "none"
)

// Supplement 记录无法通过云只读 API 完整拿到、需要补齐的项与方案。
type Supplement struct {
	Item     string             `json:"item"`
	Reason   string             `json:"reason"`
	Fallback SupplementFallback `json:"fallback"`
}

// Capabilities 一家云的能力声明与需补齐项上报；T3-04~T3-07/T3-10 据此决定采集与提示。
type Capabilities struct {
	Provider    ProviderKind                `json:"provider"`
	Region      string                      `json:"region"`
	Resources   map[ResourceKind]Capability `json:"resources"`
	Metrics     map[MetricKind]Capability   `json:"metrics"`
	Supplements []Supplement                `json:"supplements,omitempty"`
}

// Instance 云主机实例统一模型。
type Instance struct {
	Provider         ProviderKind      `json:"provider"`
	ID               string            `json:"id"`
	Name             string            `json:"name"`
	Region           string            `json:"region"`
	Zone             string            `json:"zone"`
	Status           string            `json:"status"`
	InstanceType     string            `json:"instance_type"`
	OSName           string            `json:"os_name,omitempty"`
	VCPUs            int               `json:"vcpus"`
	MemoryMB         int64             `json:"memory_mb"`
	PrivateIPs       []string          `json:"private_ips,omitempty"`
	PublicIPs        []string          `json:"public_ips,omitempty"`
	VPCID            string            `json:"vpc_id,omitempty"`
	SubnetID         string            `json:"subnet_id,omitempty"`
	SecurityGroupIDs []string          `json:"security_group_ids,omitempty"`
	CreatedAt        time.Time         `json:"created_at,omitempty"`
	Tags             map[string]string `json:"tags,omitempty"`
}

// Disk 云盘统一模型。
type Disk struct {
	Provider   ProviderKind `json:"provider"`
	ID         string       `json:"id"`
	Name       string       `json:"name"`
	Region     string       `json:"region"`
	Zone       string       `json:"zone"`
	Status     string       `json:"status"`
	Type       string       `json:"type"`
	InstanceID string       `json:"instance_id,omitempty"`
	SizeGB     int64        `json:"size_gb"`
	Encrypted  bool         `json:"encrypted"`
	CreatedAt  time.Time    `json:"created_at,omitempty"`
}

// VPC 虚拟私有云统一模型。
type VPC struct {
	Provider  ProviderKind `json:"provider"`
	ID        string       `json:"id"`
	Name      string       `json:"name"`
	Region    string       `json:"region"`
	CIDR      string       `json:"cidr"`
	Status    string       `json:"status,omitempty"`
	IsDefault bool         `json:"is_default"`
	CreatedAt time.Time    `json:"created_at,omitempty"`
}

// Subnet 子网统一模型。
type Subnet struct {
	Provider     ProviderKind `json:"provider"`
	ID           string       `json:"id"`
	Name         string       `json:"name"`
	Region       string       `json:"region"`
	VPCID        string       `json:"vpc_id"`
	CIDR         string       `json:"cidr"`
	Zone         string       `json:"zone,omitempty"`
	Status       string       `json:"status,omitempty"`
	AvailableIPs int64        `json:"available_ips,omitempty"`
	CreatedAt    time.Time    `json:"created_at,omitempty"`
}

// SecurityGroup 安全组统一模型（D-02 仅要求清单，规则在后续任务按需展开）。
type SecurityGroup struct {
	Provider    ProviderKind `json:"provider"`
	ID          string       `json:"id"`
	Name        string       `json:"name"`
	Region      string       `json:"region"`
	VPCID       string       `json:"vpc_id,omitempty"`
	Description string       `json:"description,omitempty"`
	CreatedAt   time.Time    `json:"created_at,omitempty"`
}

// LoadBalancer 负载均衡统一模型。
type LoadBalancer struct {
	Provider  ProviderKind `json:"provider"`
	ID        string       `json:"id"`
	Name      string       `json:"name"`
	Region    string       `json:"region"`
	Type      string       `json:"type,omitempty"`
	Status    string       `json:"status,omitempty"`
	Address   string       `json:"address,omitempty"`
	Addresses []string     `json:"addresses,omitempty"`
	VPCID     string       `json:"vpc_id,omitempty"`
	SubnetID  string       `json:"subnet_id,omitempty"`
	CreatedAt time.Time    `json:"created_at,omitempty"`
}

// EIP 弹性公网 IP 统一模型。
type EIP struct {
	Provider     ProviderKind `json:"provider"`
	ID           string       `json:"id"`
	Name         string       `json:"name"`
	Region       string       `json:"region"`
	Address      string       `json:"address"`
	Status       string       `json:"status,omitempty"`
	InstanceID   string       `json:"instance_id,omitempty"`
	InstanceType string       `json:"instance_type,omitempty"`
	BandwidthMbs int          `json:"bandwidth_mbps,omitempty"`
	CreatedAt    time.Time    `json:"created_at,omitempty"`
}

// BucketStorageClass 桶内某一存储类型的对象数与容量。
type BucketStorageClass struct {
	Class       string `json:"class"`
	ObjectCount int64  `json:"object_count"`
	SizeBytes   int64  `json:"size_bytes"`
}

// Bucket 对象存储桶统一模型；D-02 要求清单及每个桶的对象数、容量、存储类型。
// 对象数与容量未采集时为 nil（JSON 省略），与真实 0 值区分；创建时间缺失时不输出。
type Bucket struct {
	Provider       ProviderKind         `json:"provider"`
	Name           string               `json:"name"`
	Region         string               `json:"region"`
	Location       string               `json:"location,omitempty"`
	StorageClass   string               `json:"storage_class,omitempty"`
	ObjectCount    *int64               `json:"object_count,omitempty"`
	SizeBytes      *int64               `json:"size_bytes,omitempty"`
	StorageClasses []BucketStorageClass `json:"storage_classes,omitempty"`
	CreatedAt      time.Time            `json:"created_at,omitzero"`
	// Notes 记录该桶数据缺失或受限的说明（面向用户的产品级原因，例如对象数/容量需客户导入补齐）。
	Notes []string `json:"notes,omitempty"`
}

// Int64Ptr 返回 int64 指针，用于桶统计等可空字段。
func Int64Ptr(v int64) *int64 { return &v }

// MetricQuery 监控指标查询参数。
type MetricQuery struct {
	ResourceIDs   []string     `json:"resource_ids"`
	Metrics       []MetricKind `json:"metrics"`
	Start         time.Time    `json:"start"`
	End           time.Time    `json:"end"`
	PeriodSeconds int          `json:"period_seconds,omitempty"`
}

// MetricPoint 单个监控数据点。
type MetricPoint struct {
	Timestamp time.Time `json:"timestamp"`
	Value     float64   `json:"value"`
}

// MetricSeries 某个资源的一条监控指标时序。
type MetricSeries struct {
	Provider   ProviderKind  `json:"provider"`
	ResourceID string        `json:"resource_id"`
	Metric     MetricKind    `json:"metric"`
	MetricName string        `json:"metric_name"`
	Unit       string        `json:"unit"`
	Points     []MetricPoint `json:"points"`
}

// Snapshot 一次 D-02 同步的汇总结果，供 T3-04~T3-07 复用。
type Snapshot struct {
	Provider       ProviderKind            `json:"provider"`
	Region         string                  `json:"region"`
	Instances      []Instance              `json:"instances,omitempty"`
	Disks          []Disk                  `json:"disks,omitempty"`
	VPCs           []VPC                   `json:"vpcs,omitempty"`
	Subnets        []Subnet                `json:"subnets,omitempty"`
	SecurityGroups []SecurityGroup         `json:"security_groups,omitempty"`
	LoadBalancers  []LoadBalancer          `json:"load_balancers,omitempty"`
	EIPs           []EIP                   `json:"eips,omitempty"`
	Buckets        []Bucket                `json:"buckets,omitempty"`
	Metrics        []MetricSeries          `json:"metrics,omitempty"`
	Errors         map[ResourceKind]string `json:"errors,omitempty"`
	Capabilities   Capabilities            `json:"capabilities"`
}
