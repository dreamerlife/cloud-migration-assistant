package cloud

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"sort"
	"strings"
	"time"

	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
)

// CredentialLookup 从节点本地 vault 读取云平台只读 AK/SK（不落控制台库/日志）。
type CredentialLookup interface {
	Lookup(alias string) (Credential, error)
}

// Credential 云平台只读凭据（仅节点内存使用）。
type Credential struct {
	Type      string
	AccessKey string
	SecretKey string
	ProjectID string
}

// ProviderFactory 按厂商与凭据构造只读 Provider（T3-04~T3-07 复用）。
type ProviderFactory func(creds Credentials, opts Options) (Provider, error)

// SyncOptions 云 API 同步执行器配置。
type SyncOptions struct {
	Credentials CredentialLookup
	Factories   map[ProviderKind]ProviderFactory
	// ProviderOptions 透传给各云 Provider 的选项（测试可注入 mock Transport/假时钟/重试策略；生产留空）。
	ProviderOptions Options
	Logf            func(format string, args ...any)
}

// SyncCollector 实现 executor.Collector，处理 CollectTask(method="cloud_api")。
// Target 格式为 "<provider>:<region>"，例如 "aliyun:cn-hangzhou"。
type SyncCollector struct {
	creds           CredentialLookup
	factories       map[ProviderKind]ProviderFactory
	providerOptions Options
	logf            func(format string, args ...any)
}

// NewSyncCollector 创建云 API 同步执行器。
func NewSyncCollector(opts SyncOptions) *SyncCollector {
	factories := make(map[ProviderKind]ProviderFactory, len(opts.Factories))
	for k, v := range opts.Factories {
		factories[k] = v
	}
	logf := opts.Logf
	if logf == nil {
		logf = func(string, ...any) {}
	}
	return &SyncCollector{
		creds:           opts.Credentials,
		factories:       factories,
		providerOptions: opts.ProviderOptions,
		logf:            logf,
	}
}

// ParseCloudTarget 解析 "<provider>:<region>" 格式的目标。
func ParseCloudTarget(target string) (ProviderKind, string, error) {
	raw := strings.TrimSpace(target)
	provStr, region, ok := strings.Cut(raw, ":")
	if !ok || strings.TrimSpace(provStr) == "" || strings.TrimSpace(region) == "" {
		return "", "", fmt.Errorf("cloud: invalid target %q (expected provider:region)", raw)
	}
	return ProviderKind(strings.ToLower(strings.TrimSpace(provStr))), strings.TrimSpace(region), nil
}

type cloudSession struct {
	provider ProviderKind
	region   string
}

func (s *cloudSession) OS() string { return "cloud_api" }
func (s *cloudSession) Exec(context.Context, string, bool) (executor.CommandResult, error) {
	return executor.CommandResult{}, errors.New("cloud: exec not supported on cloud_api session")
}
func (s *cloudSession) Close() error { return nil }

// Open 解析目标地域并返回轻量会话。
func (c *SyncCollector) Open(_ context.Context, req executor.Request) (executor.Session, error) {
	provider, region, err := ParseCloudTarget(req.Target)
	if err != nil {
		return nil, err
	}
	if _, ok := c.factories[provider]; !ok {
		return nil, fmt.Errorf("cloud: unsupported provider %q", provider)
	}
	return &cloudSession{provider: provider, region: region}, nil
}

// Collect 调用对应云 Provider 的 CollectAll，将实例转换为 HostRecord(source=cloud_api)。
// 任意错误与日志均经过 Redact 脱敏，确保 AK/SK 绝不泄露。
func (c *SyncCollector) Collect(ctx context.Context, req executor.Request, _ executor.Session, _ executor.CommandRunner) (executor.CollectResult, error) {
	providerKind, region, err := ParseCloudTarget(req.Target)
	if err != nil {
		return executor.CollectResult{}, err
	}
	factory, ok := c.factories[providerKind]
	if !ok {
		return executor.CollectResult{}, fmt.Errorf("cloud: unsupported provider %q", providerKind)
	}
	if c.creds == nil {
		return executor.CollectResult{}, errors.New("cloud: credential provider not configured")
	}
	cred, err := c.creds.Lookup(req.CredentialAlias)
	if err != nil {
		return executor.CollectResult{}, fmt.Errorf("cloud: lookup credential %q: %s", req.CredentialAlias, Redact(err.Error()))
	}
	creds := Credentials{
		Provider:  providerKind,
		AccessKey: cred.AccessKey,
		SecretKey: cred.SecretKey,
		Region:    region,
		ProjectID: cred.ProjectID,
	}
	providerOpts := c.providerOptions
	providerOpts.Logf = func(format string, args ...any) {
		c.logf("%s", Redact(fmt.Sprintf(format, args...)))
	}
	prov, err := factory(creds, providerOpts)
	if err != nil {
		return executor.CollectResult{}, fmt.Errorf("cloud: init %s/%s: %s", providerKind, region, Redact(err.Error()))
	}

	days := req.PerfDays
	if days <= 0 {
		days = 14
	}
	now := time.Now()
	snap := CollectAll(ctx, prov, MetricQuery{
		Start:         now.Add(-time.Duration(days) * 24 * time.Hour),
		End:           now,
		PeriodSeconds: DefaultPeriodSeconds,
	})
	hosts, err := SnapshotToHostRecords(snap, now)
	if err != nil {
		return executor.CollectResult{}, err
	}
	metrics := SnapshotToMetricPoints(snap)
	c.logf("cloud sync completed: provider=%s region=%s instances=%d disks=%d vpcs=%d buckets=%d supplements=%d metrics=%d errors=%d",
		providerKind, region, len(snap.Instances), len(snap.Disks), len(snap.VPCs),
		len(snap.Buckets), len(snap.Capabilities.Supplements), len(metrics), len(snap.Errors))
	errorKinds := sortedErrorKinds(snap.Errors)
	for _, kind := range errorKinds {
		c.logf("cloud sync resource error: provider=%s region=%s kind=%s error=%s",
			providerKind, region, kind,
			sanitizeLogText(snap.Errors[ResourceKind(kind)], creds.AccessKey, creds.SecretKey))
	}
	empty := snapshotEmpty(snap)
	if empty {
		c.logf("cloud sync warning: provider=%s region=%s collected empty snapshot (errors=%d)",
			providerKind, region, len(snap.Errors))
	}
	// 实例采集失败，或整份快照为空却伴随采集错误时，不再把本次同步当作成功；
	// 已采集到的部分结果仍随结果返回，由执行器上报后保留采集证据。
	if snap.Errors[ResourceInstance] != "" || (empty && len(snap.Errors) > 0) {
		reason := "empty snapshot with collection errors"
		if snap.Errors[ResourceInstance] != "" {
			reason = "instance collection failed"
		}
		summary := formatSnapshotErrors(snap.Errors, creds.AccessKey, creds.SecretKey)
		err := fmt.Errorf("cloud sync %s for %s/%s: %s", reason, providerKind, region, summary)
		c.logf("cloud sync failed: %s", Redact(err.Error(), creds.AccessKey, creds.SecretKey))
		return executor.CollectResult{Hosts: hosts, Metrics: metrics}, err
	}
	return executor.CollectResult{Hosts: hosts, Metrics: metrics}, nil
}

// snapshotEmpty 判断本次快照是否没有采集到任何主机或资源数据。
func snapshotEmpty(snap *Snapshot) bool {
	if snap == nil {
		return true
	}
	return len(snap.Instances) == 0 && len(snap.Disks) == 0 && len(snap.VPCs) == 0 && len(snap.Subnets) == 0 &&
		len(snap.SecurityGroups) == 0 && len(snap.LoadBalancers) == 0 && len(snap.EIPs) == 0 &&
		len(snap.Buckets) == 0 && len(snap.Metrics) == 0
}

func sortedErrorKinds(errs map[ResourceKind]string) []string {
	if len(errs) == 0 {
		return nil
	}
	kinds := make([]string, 0, len(errs))
	for kind := range errs {
		kinds = append(kinds, string(kind))
	}
	sort.Strings(kinds)
	return kinds
}

// formatSnapshotErrors 汇总按资源类型脱敏后的失败原因，供任务失败详情与日志使用。
func formatSnapshotErrors(errs map[ResourceKind]string, secrets ...string) string {
	if len(errs) == 0 {
		return "none"
	}
	parts := make([]string, 0, len(errs))
	for _, kind := range sortedErrorKinds(errs) {
		parts = append(parts, kind+"="+sanitizeLogText(errs[ResourceKind(kind)], secrets...))
	}
	return strings.Join(parts, "; ")
}

// sanitizeLogText 替换换行/制表符并截断过长错误文本，同时按凭据脱敏。
func sanitizeLogText(text string, secrets ...string) string {
	out := Redact(text, secrets...)
	out = strings.NewReplacer("\r", " ", "\n", " ", "\t", " ").Replace(out)
	out = strings.TrimSpace(out)
	const maxRunes = 160
	if len([]rune(out)) <= maxRunes {
		return out
	}
	return string([]rune(out)[:maxRunes]) + "…"
}

// resourceItems 对成功采集但为空的资源集合输出空数组（而非 null），
// 使控制台能区分「云上已无该类资源」与「采集失败/未知」并清理陈旧资源；失败项保持 nil。
func resourceItems[T any](items []T, errs map[ResourceKind]string, kind ResourceKind) []T {
	if items == nil && errs[kind] == "" {
		return []T{}
	}
	return items
}

// SnapshotToHostRecords 将云快照转换为控制台 HostRecord（source=cloud_api）。
// 首个记录（或无实例时 cloud.summary=true 的地域摘要记录）携带 cloud_resources 与 ADR-13 supplements 供控制台入库；
// 摘要记录仅用于携带云资源与缺失项，控制台不会为其创建主机。
func SnapshotToHostRecords(snap *Snapshot, collectedAt time.Time) ([]executor.HostRecord, error) {
	if snap == nil {
		return nil, nil
	}
	resources := map[string]any{
		"disks":           resourceItems(snap.Disks, snap.Errors, ResourceDisk),
		"vpcs":            resourceItems(snap.VPCs, snap.Errors, ResourceVPC),
		"subnets":         resourceItems(snap.Subnets, snap.Errors, ResourceSubnet),
		"security_groups": resourceItems(snap.SecurityGroups, snap.Errors, ResourceSecurityGroup),
		"load_balancers":  resourceItems(snap.LoadBalancers, snap.Errors, ResourceLoadBalancer),
		"eips":            resourceItems(snap.EIPs, snap.Errors, ResourceEIP),
		"buckets":         resourceItems(snap.Buckets, snap.Errors, ResourceBucket),
	}
	supplements := snap.Capabilities.Supplements

	if len(snap.Instances) == 0 {
		payload, err := json.Marshal(map[string]any{
			"cloud": map[string]any{
				"provider": string(snap.Provider),
				"region":   snap.Region,
				"summary":  true, // 无实例地域的资源/缺失项摘要，控制台据此入库云资源但不创建主机
				"errors":   snap.Errors,
			},
			"cloud_resources": resources,
			"supplements":     supplements,
		})
		if err != nil {
			return nil, fmt.Errorf("cloud: marshal empty region payload: %w", err)
		}
		return []executor.HostRecord{{
			Hostname:    fmt.Sprintf("%s-%s-summary", snap.Provider, snap.Region),
			Source:      "cloud_api",
			PayloadJSON: payload,
			CollectedAt: collectedAt,
		}}, nil
	}

	out := make([]executor.HostRecord, 0, len(snap.Instances))
	for i, inst := range snap.Instances {
		ip := ""
		if len(inst.PrivateIPs) > 0 {
			ip = inst.PrivateIPs[0]
		} else if len(inst.PublicIPs) > 0 {
			ip = inst.PublicIPs[0]
		}
		doc := map[string]any{
			"system": map[string]any{
				"hostname": inst.Name,
				"os_name":  inst.OSName,
			},
			"resources": map[string]any{
				"vcpu":      inst.VCPUs,
				"mem_bytes": inst.MemoryMB * 1024 * 1024,
			},
			"cloud": map[string]any{
				"provider":           string(inst.Provider),
				"region":             inst.Region,
				"zone":               inst.Zone,
				"instance_id":        inst.ID,
				"instance_type":      inst.InstanceType,
				"status":             inst.Status,
				"vpc_id":             inst.VPCID,
				"subnet_id":          inst.SubnetID,
				"security_group_ids": inst.SecurityGroupIDs,
				"tags":               inst.Tags,
			},
		}
		// 云侧公网地址（EIP/固定公网 IP）：供控制台跨网采集匹配与清单展示；为空时省略，控制台保持原值。
		if len(inst.PublicIPs) > 0 {
			doc["cloud"].(map[string]any)["public_ips"] = inst.PublicIPs
		}
		if i == 0 {
			doc["cloud_resources"] = resources
			doc["supplements"] = supplements
			if len(snap.Errors) > 0 {
				doc["cloud_errors"] = snap.Errors
			}
		}
		payload, err := json.Marshal(doc)
		if err != nil {
			return nil, fmt.Errorf("cloud: marshal instance %s: %w", inst.ID, err)
		}
		out = append(out, executor.HostRecord{
			IP:          ip,
			Hostname:    inst.Name,
			Source:      "cloud_api",
			PayloadJSON: payload,
			CollectedAt: collectedAt,
		})
	}
	return out, nil
}

// SnapshotToMetricPoints 将云监控序列转换为 proto MetricPoint。
func SnapshotToMetricPoints(snap *Snapshot) []*nodev1.MetricPoint {
	if snap == nil {
		return nil
	}
	ipByID := make(map[string]string, len(snap.Instances))
	for _, inst := range snap.Instances {
		if len(inst.PrivateIPs) > 0 {
			ipByID[inst.ID] = inst.PrivateIPs[0]
		} else if len(inst.PublicIPs) > 0 {
			ipByID[inst.ID] = inst.PublicIPs[0]
		}
	}
	var out []*nodev1.MetricPoint
	for _, series := range snap.Metrics {
		hostIP := ipByID[series.ResourceID]
		// 指标按主机 IP 入库；无 IP 的实例跳过指标，避免控制台按 inet[] 解析时整批失败。
		if hostIP == "" || net.ParseIP(hostIP) == nil {
			continue
		}
		metricName := normalizeMetricName(series.Metric, series.MetricName)
		for _, pt := range series.Points {
			out = append(out, &nodev1.MetricPoint{
				HostIp: hostIP,
				Metric: metricName,
				Ts:     pt.Timestamp.Unix(),
				Avg:    pt.Value,
				Max:    pt.Value,
				Source: "cloud_api",
			})
		}
	}
	return out
}

func normalizeMetricName(kind MetricKind, metricName string) string {
	switch kind {
	case MetricMemory:
		return "mem"
	case MetricDisk:
		return "disk_used"
	case MetricNetwork:
		name := strings.ToLower(metricName)
		if strings.Contains(name, "out") || strings.Contains(name, "tx") ||
			strings.Contains(name, "egress") || strings.Contains(name, "send") {
			return "net_tx"
		}
		return "net_rx"
	default:
		return string(kind)
	}
}
