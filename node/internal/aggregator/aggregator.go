// Package aggregator 指标预聚合：将节点侧 10 秒/60 秒原始样本按主机与 UTC 分钟桶对齐，
// 计算平均值与最大值，按 ≤ 5000 点分批编码为 MetricBatch 经本地 SQLite buffer 队列上报（T3-11，P-01）。
package aggregator

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"math"
	"sort"
	"strings"
	"sync"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

// 标准化 9 类指标名称（对齐 V1__init.sql 与 proto/cma/node/v1/node.proto）。
const (
	MetricCPU       = "cpu"
	MetricMem       = "mem"
	MetricDiskIOPSR = "disk_iops_r"
	MetricDiskIOPSW = "disk_iops_w"
	MetricDiskBPSR  = "disk_bps_r"
	MetricDiskBPSW  = "disk_bps_w"
	MetricDiskUsed  = "disk_used"
	MetricNetRX     = "net_rx"
	MetricNetTX     = "net_tx"
)

const (
	// WindowDuration 聚合窗口粒度（1 分钟 UTC 对齐）。
	WindowDuration = time.Minute
	// DefaultMaxBatchPoints 单批 MetricBatch 允许的最大点数。
	DefaultMaxBatchPoints = 5000
	// DefaultAllowedLateness 分钟窗口结束后的默认等待宽限期（吸收轻微乱序/延迟）。
	DefaultAllowedLateness = 30 * time.Second
	// DefaultMaxLateDrop 未开始 flush 前允许接纳的最老样本回溯时长（防止异常历史时间戳占满内存）。
	DefaultMaxLateDrop = 90 * time.Minute
	// DefaultMaxOpenBuckets 内存中允许同时保留的最大 (host_ip, metric, bucket_ts) 桶数量。
	DefaultMaxOpenBuckets = 20000
	// DefaultMaxPendingRetryPoints 入队失败后暂存内存等待重试的最大点数，防止持久失败时无界增长。
	DefaultMaxPendingRetryPoints = 50000
	// DefaultFlushInterval 后台定期检查过期窗口并刷新的间隔。
	DefaultFlushInterval = 5 * time.Second
)

var standardMetrics = map[string]struct{}{
	MetricCPU:       {},
	MetricMem:       {},
	MetricDiskIOPSR: {},
	MetricDiskIOPSW: {},
	MetricDiskBPSR:  {},
	MetricDiskBPSW:  {},
	MetricDiskUsed:  {},
	MetricNetRX:     {},
	MetricNetTX:     {},
}

// IsStandardMetric 判断指标名是否属于标准化 9 类指标。
func IsStandardMetric(name string) bool {
	_, ok := standardMetrics[name]
	return ok
}

// StandardMetrics 返回标准化 9 类指标名称列表（已排序）。
func StandardMetrics() []string {
	return []string{
		MetricCPU,
		MetricDiskBPSR,
		MetricDiskBPSW,
		MetricDiskIOPSR,
		MetricDiskIOPSW,
		MetricDiskUsed,
		MetricMem,
		MetricNetRX,
		MetricNetTX,
	}
}

// Sample 单条原始指标样本（来自 Agent 10s 或无代理 60s 采集）。
// SamplingID / Source 标识无代理采样作业与来源，Agent/云 API 样本留空以保持既有行为。
type Sample struct {
	HostIP     string
	Metric     string
	TS         int64 // Unix 秒
	Value      float64
	SamplingID string
	Source     string
}

// Enqueuer 本地持久上报队列出口（*buffer.Queue 满足该接口，自动分配 seq > 0）。
type Enqueuer interface {
	Enqueue(body *nodev1.NodeMessage) (uint64, error)
}

// Options 聚合器参数；零值使用默认值。
type Options struct {
	// Enqueuer 队列出口；为空时仅执行聚合不入队（可用于离线/单元测试）。
	Enqueuer Enqueuer
	// MaxBatchPoints 每批 MetricBatch 最大点数；<= 0 或 > 5000 时收敛为 5000。
	MaxBatchPoints int
	// AllowedLateness 窗口结束后等待乱序样本的宽限期。
	AllowedLateness time.Duration
	// MaxLateDrop 样本时间早于 now - MaxLateDrop 时直接丢弃并计入 LateDropped。
	MaxLateDrop time.Duration
	// MaxOpenBuckets 内存中允许的最大活跃桶数量，超出时强制刷新最老分钟桶。
	MaxOpenBuckets int
	// MaxPendingRetryPoints 入队失败后暂存内存等待重试的最大点数，超出丢弃最旧点并计数。
	MaxPendingRetryPoints int
	// FlushInterval Run 循环检查过期桶的周期。
	FlushInterval time.Duration
	// Store 可选持久化端口（upload.db）：未封口分钟桶、已封口分钟桶与水位持久化，
	// 异常退出后重启恢复；封口入队与桶状态更新在同一事务提交，避免丢失、重复与统计失真。
	// 为空时沿用纯内存行为（测试与离线聚合）。
	Store StateStore
	// Now 当前时间源，零值取 time.Now。
	Now func() time.Time
	// Logf 日志输出函数，零值不记录。
	Logf func(format string, args ...any)
}

func (o Options) normalized() Options {
	if o.MaxBatchPoints <= 0 || o.MaxBatchPoints > DefaultMaxBatchPoints {
		o.MaxBatchPoints = DefaultMaxBatchPoints
	}
	if o.AllowedLateness < 0 {
		o.AllowedLateness = 0
	}
	if o.AllowedLateness == 0 {
		o.AllowedLateness = DefaultAllowedLateness
	}
	if o.MaxLateDrop <= 0 {
		o.MaxLateDrop = DefaultMaxLateDrop
	}
	if o.MaxOpenBuckets <= 0 {
		o.MaxOpenBuckets = DefaultMaxOpenBuckets
	}
	if o.MaxPendingRetryPoints <= 0 {
		o.MaxPendingRetryPoints = DefaultMaxPendingRetryPoints
	}
	if o.FlushInterval <= 0 {
		o.FlushInterval = DefaultFlushInterval
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	return o
}

// Stats 聚合器运行统计。
type Stats struct {
	Accepted         uint64
	InvalidDropped   uint64
	LateDropped      uint64
	EvictedBuckets   uint64
	RetryDropped     uint64
	FlushedPoints    uint64
	FlushedBatches   uint64
	PendingRetry     int
	OpenBuckets      int
	WatermarkTS      int64
	PersistErrors    uint64
	DuplicateDropped uint64
}

// BucketKey 分钟桶持久化键（与内存 bucketKey 对应）。
type BucketKey struct {
	HostIP     string
	Metric     string
	BucketTS   int64
	SamplingID string
	Source     string
}

// BucketState 分钟桶累计值快照。Sealed=true 表示该分钟已封口入队，保留用于迟到补采合并。
type BucketState struct {
	Key    BucketKey
	Sum    float64
	Max    float64
	Count  int64
	Sealed bool
	// Seen 该桶已吸收观测的指纹集合（幂等去重，随桶状态持久化）。
	Seen []string
}

// StateStore 聚合器持久化端口，由本地 SQLite 队列（buffer.Queue）经适配器实现。
type StateStore interface {
	// LoadMetricState 读取全部分钟桶快照与水位（重启恢复）。
	LoadMetricState() (buckets []BucketState, watermark int64, hasWatermark bool, err error)
	// LoadMetricBucketsByHost 返回指定主机的分钟桶快照（含已封口桶，用于补采合并）。
	LoadMetricBucketsByHost(hostIP string) ([]BucketState, error)
	// SaveMetricBuckets 在事务内写入/更新未封口桶快照并删除指定桶。
	SaveMetricBuckets(upserts []BucketState, deletes []BucketKey) error
	// CommitMetricFlush 在单个事务内完成：写入已封口桶状态、删除指定桶、将 messages 入队（分配 seq）、
	// 可选推进水位。任一步失败整体回滚，调用方保留内存桶等待重试。
	CommitMetricFlush(sealed []BucketState, deleteKeys []BucketKey, messages []*nodev1.NodeMessage,
		watermark int64, advanceWatermark bool) ([]uint64, error)
	// DeleteMetricBucketsBefore 清理超出补采合并保留期的已封口桶。
	DeleteMetricBucketsBefore(bucketTS int64) error
}

type bucketKey struct {
	hostIP     string
	metric     string
	bucketTS   int64
	samplingID string
	source     string
}

type accum struct {
	sum   float64
	max   float64
	count int64
	// seen 该分钟桶已吸收观测的指纹集合（幂等去重）；nil 表示不跟踪指纹（内部测试构造）。
	seen map[string]struct{}
}

func (a *accum) add(avgVal, maxVal float64) {
	if maxVal < avgVal {
		maxVal = avgVal
	}
	if a.count == 0 {
		a.sum = avgVal
		a.max = maxVal
		a.count = 1
		return
	}
	a.sum += avgVal
	if maxVal > a.max {
		a.max = maxVal
	}
	a.count++
}

// addIfNew 按指纹幂等累计：相同观测（同一原始时间与值）重复到达时跳过并返回 false。
func (a *accum) addIfNew(avgVal, maxVal float64, fingerprint string) bool {
	if fingerprint != "" {
		if a.seen == nil {
			a.seen = make(map[string]struct{})
		}
		if _, exists := a.seen[fingerprint]; exists {
			return false
		}
		a.seen[fingerprint] = struct{}{}
	}
	a.add(avgVal, maxVal)
	return true
}

// seenFingerprints 返回有序指纹列表（持久化用）。
func (a *accum) seenFingerprints() []string {
	if len(a.seen) == 0 {
		return nil
	}
	out := make([]string, 0, len(a.seen))
	for fp := range a.seen {
		out = append(out, fp)
	}
	sort.Strings(out)
	return out
}

// observationFingerprint 生成单条原始观测的稳定指纹（主机、指标、原始时间戳、来源与数值）。
// 用于 Agent 重发、断线补采重放与重启恢复后的幂等去重：相同观测只计入一次，避免统计失真。
func observationFingerprint(host, metric string, ts int64, avgVal, maxVal float64, samplingID, source string) string {
	h := sha256.New()
	_, _ = fmt.Fprintf(h, "%s|%s|%d|%s|%s|%.9g|%.9g", host, metric, ts, samplingID, source, avgVal, maxVal)
	return hex.EncodeToString(h.Sum(nil)[:12])
}

func (a accum) toPoint(key bucketKey) *nodev1.MetricPoint {
	return &nodev1.MetricPoint{
		HostIp:     key.hostIP,
		Metric:     key.metric,
		Ts:         key.bucketTS,
		Avg:        a.sum / float64(a.count),
		Max:        a.max,
		SamplingId: key.samplingID,
		Source:     key.source,
	}
}

// AlignMinuteUTC 将 Unix 秒时间戳向下对齐到 UTC 分钟起点。
func AlignMinuteUTC(ts int64) int64 {
	return time.Unix(ts, 0).UTC().Truncate(WindowDuration).Unix()
}

// SplitMetricBatches 将 MetricPoint 切片按每批不超过 maxPerBatch 拆分。
func SplitMetricBatches(points []*nodev1.MetricPoint, maxPerBatch int) [][]*nodev1.MetricPoint {
	if len(points) == 0 {
		return nil
	}
	if maxPerBatch <= 0 || maxPerBatch > DefaultMaxBatchPoints {
		maxPerBatch = DefaultMaxBatchPoints
	}
	batches := make([][]*nodev1.MetricPoint, 0, (len(points)+maxPerBatch-1)/maxPerBatch)
	for start := 0; start < len(points); start += maxPerBatch {
		end := start + maxPerBatch
		if end > len(points) {
			end = len(points)
		}
		chunk := make([]*nodev1.MetricPoint, end-start)
		copy(chunk, points[start:end])
		batches = append(batches, chunk)
	}
	return batches
}

// Aggregator 线程安全的 1 分钟指标预聚合器，实现 agent.MetricSink。
type Aggregator struct {
	opts Options

	mu           sync.Mutex
	buckets      map[bucketKey]*accum
	hasWatermark bool
	watermarkTS  int64 // 已封口并刷新的最大 UTC 分钟桶时间戳
	pendingRetry []*nodev1.MetricPoint
	stats        Stats
}

// New 创建一个指标预聚合器；配置了 Store 时立即恢复上次未封口分钟桶与水位。
func New(opts Options) *Aggregator {
	a := &Aggregator{
		opts:    opts.normalized(),
		buckets: make(map[bucketKey]*accum),
	}
	if a.opts.Store != nil {
		a.restore()
	}
	return a
}

func (a *Aggregator) restore() {
	states, watermark, hasWatermark, err := a.opts.Store.LoadMetricState()
	if err != nil {
		a.stats.PersistErrors++
		a.logf("aggregator: restore persisted state: %v", err)
		return
	}
	for _, st := range states {
		if st.Sealed || st.Count <= 0 {
			continue
		}
		key := bucketKey{hostIP: st.Key.HostIP, metric: st.Key.Metric, bucketTS: st.Key.BucketTS,
			samplingID: st.Key.SamplingID, source: st.Key.Source}
		acc := &accum{sum: st.Sum, max: st.Max, count: st.Count}
		if len(st.Seen) > 0 {
			acc.seen = make(map[string]struct{}, len(st.Seen))
			for _, fp := range st.Seen {
				acc.seen[fp] = struct{}{}
			}
		}
		a.buckets[key] = acc
	}
	a.watermarkTS = watermark
	a.hasWatermark = hasWatermark
}

// Consume 实现 agent.MetricSink 接口：接收 Agent 上报的原始 MetricPoint 并合入分钟桶。
func (a *Aggregator) Consume(hostIP string, points []*nodev1.MetricPoint) {
	host := strings.TrimSpace(hostIP)
	a.mu.Lock()
	nowTS := a.opts.Now().UTC().Unix()
	touched := make(map[bucketKey]struct{})
	for _, p := range points {
		if p == nil {
			a.stats.InvalidDropped++
			continue
		}
		h := host
		if h == "" {
			h = strings.TrimSpace(p.GetHostIp())
		}
		avgVal := p.GetAvg()
		maxVal := p.GetMax()
		if !isValidObservation(h, p.GetMetric(), p.GetTs(), avgVal, maxVal) {
			a.stats.InvalidDropped++
			continue
		}
		source := p.GetSource()
		if source == "" {
			// AgentReport 原始样本未显式携带来源：默认归属 Agent，供控制台来源优先级与接管判定使用。
			source = "agent"
		}
		for _, key := range a.addLocked(h, p.GetMetric(), p.GetTs(), avgVal, maxVal, nowTS,
			p.GetSamplingId(), source) {
			touched[key] = struct{}{}
		}
	}
	a.saveOpenLocked(touched)
	a.mu.Unlock()
}

// Backfill 接纳断网重连后补报的历史样本（T3-14，P-03）：
// 在 MaxLateDrop（默认 90 分钟）窗口内绕过已封口水位，按主机与 UTC 分钟桶聚合。
// 已封口分钟桶直接以 ≤ MaxBatchPoints 分批写入本地持久队列（原始时间戳不变，控制台幂等 upsert）；
// 仍处于开放窗口的分钟桶合并进活跃桶，避免与后续正常刷新产生同分钟重复点。
// 持久化模式下，迟到补采若命中保留窗口内的已封口桶，则与既有累计值合并后重报该分钟，
// 避免仅用补采样本覆盖该分钟已入库数据造成统计失真。
func (a *Aggregator) Backfill(hostIP string, points []*nodev1.MetricPoint) (int, int, error) {
	if a.opts.Store != nil {
		return a.backfillPersisted(hostIP, points)
	}
	host := strings.TrimSpace(hostIP)
	nowTS := a.opts.Now().UTC().Unix()
	minAllowed := int64(0)
	if a.opts.MaxLateDrop > 0 && nowTS > 0 {
		minAllowed = AlignMinuteUTC(nowTS - int64(a.opts.MaxLateDrop/time.Second))
	}

	sealed := make(map[bucketKey]*accum)
	var evicted []*nodev1.MetricPoint
	var invalidDropped, lateDropped, accepted uint64

	a.mu.Lock()
	for _, p := range points {
		if p == nil {
			invalidDropped++
			continue
		}
		h := host
		if h == "" {
			h = strings.TrimSpace(p.GetHostIp())
		}
		avgVal := p.GetAvg()
		maxVal := p.GetMax()
		if !isValidObservation(h, p.GetMetric(), p.GetTs(), avgVal, maxVal) {
			invalidDropped++
			continue
		}
		bucketTS := AlignMinuteUTC(p.GetTs())
		if minAllowed > 0 && bucketTS < minAllowed {
			lateDropped++
			continue
		}
		key := bucketKey{hostIP: h, metric: p.GetMetric(), bucketTS: bucketTS,
			samplingID: p.GetSamplingId(), source: sourceOrDefault(p.GetSource())}
		if !a.hasWatermark || bucketTS > a.watermarkTS {
			// 开放窗口：合入现有分钟桶，与正常 Consume 路径保持一致。
			if acc, ok := a.buckets[key]; ok {
				acc.add(avgVal, maxVal)
				accepted++
				continue
			}
			if len(a.buckets) >= a.opts.MaxOpenBuckets {
				evicted = append(evicted, a.evictOldestBucketLocked()...)
			}
			acc := &accum{}
			acc.add(avgVal, maxVal)
			a.buckets[key] = acc
			accepted++
			continue
		}
		acc := sealed[key]
		if acc == nil {
			acc = &accum{}
			sealed[key] = acc
		}
		acc.add(avgVal, maxVal)
		accepted++
	}
	a.stats.InvalidDropped += invalidDropped
	a.stats.LateDropped += lateDropped
	a.stats.Accepted += accepted
	a.mu.Unlock()

	if len(sealed) == 0 && len(evicted) == 0 {
		return 0, 0, nil
	}
	out := evicted
	for k, acc := range sealed {
		out = append(out, acc.toPoint(k))
	}
	sortPoints(out)
	return a.enqueuePoints(out)
}
func (a *Aggregator) Add(sample Sample) {
	host := strings.TrimSpace(sample.HostIP)
	if !isValidObservation(host, sample.Metric, sample.TS, sample.Value, sample.Value) {
		a.mu.Lock()
		a.stats.InvalidDropped++
		a.mu.Unlock()
		return
	}

	a.mu.Lock()
	nowTS := a.opts.Now().UTC().Unix()
	touched := make(map[bucketKey]struct{})
	for _, key := range a.addLocked(host, sample.Metric, sample.TS, sample.Value, sample.Value, nowTS,
		sample.SamplingID, sample.Source) {
		touched[key] = struct{}{}
	}
	a.saveOpenLocked(touched)
	a.mu.Unlock()
}

// AddBatch 批量添加原始样本。
func (a *Aggregator) AddBatch(samples []Sample) {
	a.mu.Lock()
	nowTS := a.opts.Now().UTC().Unix()
	touched := make(map[bucketKey]struct{})
	for _, s := range samples {
		host := strings.TrimSpace(s.HostIP)
		if !isValidObservation(host, s.Metric, s.TS, s.Value, s.Value) {
			a.stats.InvalidDropped++
			continue
		}
		for _, key := range a.addLocked(host, s.Metric, s.TS, s.Value, s.Value, nowTS,
			s.SamplingID, s.Source) {
			touched[key] = struct{}{}
		}
	}
	a.saveOpenLocked(touched)
	a.mu.Unlock()
}
func sourceOrDefault(source string) string {
	if source == "" {
		return "agent"
	}
	return source
}

func isValidObservation(host, metric string, ts int64, avgVal, maxVal float64) bool {
	if host == "" || !IsStandardMetric(metric) || ts <= 0 {
		return false
	}
	if math.IsNaN(avgVal) || math.IsInf(avgVal, 0) || math.IsNaN(maxVal) || math.IsInf(maxVal, 0) {
		return false
	}
	return true
}

// addLocked 将样本合入内存分钟桶，返回新增/变更的打开桶键（供持久化增量保存）。
// 拒绝已封口或过旧分钟桶；活跃桶数达到上限时先封口最旧桶（持久化模式下要求封口事务成功）。
func (a *Aggregator) addLocked(host, metric string, ts int64, avgVal, maxVal float64, nowTS int64,
	samplingID, source string) []bucketKey {
	bucketTS := AlignMinuteUTC(ts)

	// 拒绝已封口窗口的迟到样本，防止重复上报或内存被历史窗口重新撑开。
	if a.hasWatermark && bucketTS <= a.watermarkTS {
		a.stats.LateDropped++
		return nil
	}
	// 拒绝远早于当前时钟的历史样本，防止在首次 Flush 前被异常旧样本占满内存。
	if a.opts.MaxLateDrop > 0 && nowTS > 0 {
		minAllowed := AlignMinuteUTC(nowTS - int64(a.opts.MaxLateDrop/time.Second))
		if bucketTS < minAllowed {
			a.stats.LateDropped++
			return nil
		}
	}

	src := sourceOrDefault(source)
	key := bucketKey{hostIP: host, metric: metric, bucketTS: bucketTS, samplingID: samplingID,
		source: src}
	fingerprint := observationFingerprint(host, metric, ts, avgVal, maxVal, samplingID, src)
	if acc, ok := a.buckets[key]; ok {
		if !acc.addIfNew(avgVal, maxVal, fingerprint) {
			a.stats.DuplicateDropped++
			return nil
		}
		a.stats.Accepted++
		return []bucketKey{key}
	}

	if len(a.buckets) >= a.opts.MaxOpenBuckets {
		if a.opts.Store != nil {
			// 持久化模式：先事务性封口最旧桶，成功后再接纳新样本，失败则拒绝新样本避免超限或丢失。
			if err := a.evictOldestPersistedLocked(); err != nil {
				a.stats.PersistErrors++
				a.stats.LateDropped++
				a.logf("aggregator: evict oldest bucket: %v", err)
				return nil
			}
		} else {
			evicted := a.evictOldestBucketLocked()
			if len(evicted) > 0 {
				if _, _, err := a.enqueuePointsLocked(evicted); err != nil {
					a.logf("aggregator: flush evicted buckets failed: %v", err)
				}
			}
		}
	}

	acc := &accum{}
	acc.addIfNew(avgVal, maxVal, fingerprint)
	a.buckets[key] = acc
	a.stats.Accepted++
	return []bucketKey{key}
}
func (a *Aggregator) evictOldestBucketLocked() []*nodev1.MetricPoint {
	if len(a.buckets) == 0 {
		return nil
	}
	var oldestTS int64
	first := true
	for k := range a.buckets {
		if first || k.bucketTS < oldestTS {
			oldestTS = k.bucketTS
			first = false
		}
	}
	var out []*nodev1.MetricPoint
	for k, acc := range a.buckets {
		if k.bucketTS == oldestTS {
			out = append(out, acc.toPoint(k))
			delete(a.buckets, k)
			a.stats.EvictedBuckets++
		}
	}
	sortPoints(out)
	return out
}

// FlushExpired 封口并上报所有超过宽限期（now >= bucketTS + 60s + AllowedLateness）的分钟桶。
func (a *Aggregator) FlushExpired(now time.Time) (int, int, error) {
	if a.opts.Store != nil {
		return a.flushExpiredPersisted(now)
	}
	cutoff := now.UTC().Unix() - int64(WindowDuration/time.Second) - int64(a.opts.AllowedLateness/time.Second)

	a.mu.Lock()
	var points []*nodev1.MetricPoint
	for k, acc := range a.buckets {
		if k.bucketTS <= cutoff {
			points = append(points, acc.toPoint(k))
			delete(a.buckets, k)
		}
	}
	if len(points) > 0 {
		sortPoints(points)
	}
	// 推进水位到当前可封口分钟起点，防止后续迟到样本重新打开空/已过期分钟桶。
	alignedCutoff := AlignMinuteUTC(cutoff)
	if cutoff >= 0 && (!a.hasWatermark || alignedCutoff > a.watermarkTS) {
		a.watermarkTS = alignedCutoff
		a.hasWatermark = true
	}
	a.mu.Unlock()

	return a.enqueuePoints(points)
}

// FlushAll 立即封口并上报当前所有活跃分钟桶（节点优雅关闭时调用）。
func (a *Aggregator) FlushAll() (int, int, error) {
	if a.opts.Store != nil {
		return a.flushAllPersisted()
	}
	a.mu.Lock()
	var points []*nodev1.MetricPoint
	if len(a.buckets) > 0 {
		points = make([]*nodev1.MetricPoint, 0, len(a.buckets))
		var maxTS int64
		first := true
		for k, acc := range a.buckets {
			points = append(points, acc.toPoint(k))
			if first || k.bucketTS > maxTS {
				maxTS = k.bucketTS
				first = false
			}
			delete(a.buckets, k)
		}
		sortPoints(points)
		if !a.hasWatermark || maxTS > a.watermarkTS {
			a.watermarkTS = maxTS
			a.hasWatermark = true
		}
	}
	a.mu.Unlock()

	return a.enqueuePoints(points)
}
func (a *Aggregator) enqueuePoints(newPoints []*nodev1.MetricPoint) (int, int, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.enqueuePointsLocked(newPoints)
}

// enqueuePointsLocked 与 enqueuePoints 相同，但要求调用方已持有 a.mu（例如在 addLocked 淘汰路径中）。
func (a *Aggregator) enqueuePointsLocked(newPoints []*nodev1.MetricPoint) (int, int, error) {
	var combined []*nodev1.MetricPoint
	if len(a.pendingRetry) > 0 || len(newPoints) > 0 {
		combined = make([]*nodev1.MetricPoint, 0, len(a.pendingRetry)+len(newPoints))
		combined = append(combined, a.pendingRetry...)
		combined = append(combined, newPoints...)
		a.pendingRetry = nil
	}
	if len(combined) == 0 {
		return 0, 0, nil
	}
	if a.opts.Enqueuer == nil {
		a.stats.FlushedPoints += uint64(len(combined))
		a.stats.FlushedBatches += uint64((len(combined) + a.opts.MaxBatchPoints - 1) / a.opts.MaxBatchPoints)
		return len(combined), (len(combined) + a.opts.MaxBatchPoints - 1) / a.opts.MaxBatchPoints, nil
	}

	batches := SplitMetricBatches(combined, a.opts.MaxBatchPoints)
	flushedPts := 0
	flushedBatches := 0
	for i, batch := range batches {
		msg := &nodev1.NodeMessage{
			Body: &nodev1.NodeMessage_MetricBatch{
				MetricBatch: &nodev1.MetricBatch{Points: batch},
			},
		}
		if _, err := a.opts.Enqueuer.Enqueue(msg); err != nil {
			// 保留当前批及后续未入队点，等待下次重试，确保不丢数据。
			var remaining []*nodev1.MetricPoint
			for _, rem := range batches[i:] {
				remaining = append(remaining, rem...)
			}
			merged := append(remaining, a.pendingRetry...)
			if max := a.opts.MaxPendingRetryPoints; max > 0 && len(merged) > max {
				dropped := len(merged) - max
				merged = merged[dropped:]
				a.stats.RetryDropped += uint64(dropped)
			}
			a.pendingRetry = merged
			a.stats.FlushedPoints += uint64(flushedPts)
			a.stats.FlushedBatches += uint64(flushedBatches)
			return flushedPts, flushedBatches, fmt.Errorf("aggregator: enqueue metric batch: %w", err)
		}
		flushedPts += len(batch)
		flushedBatches++
	}
	a.stats.FlushedPoints += uint64(flushedPts)
	a.stats.FlushedBatches += uint64(flushedBatches)
	return flushedPts, flushedBatches, nil
}

// Run 后台定时刷新过期分钟桶；ctx 取消时执行一次优雅 FlushAll。
func (a *Aggregator) Run(ctx context.Context) {
	ticker := time.NewTicker(a.opts.FlushInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			if pts, batches, err := a.FlushAll(); err != nil {
				a.logf("aggregator: shutdown flush failed (flushed %d pts, %d batches): %v", pts, batches, err)
			} else if pts > 0 {
				a.logf("aggregator: shutdown flushed %d metric point(s) in %d batch(es)", pts, batches)
			}
			return
		case <-ticker.C:
			if _, _, err := a.FlushExpired(a.opts.Now()); err != nil {
				a.logf("aggregator: flush expired failed: %v", err)
			}
		}
	}
}

// Stats 返回当前聚合统计快照。
func (a *Aggregator) Stats() Stats {
	a.mu.Lock()
	defer a.mu.Unlock()
	s := a.stats
	s.OpenBuckets = len(a.buckets)
	s.PendingRetry = len(a.pendingRetry)
	s.WatermarkTS = a.watermarkTS
	return s
}

func (a *Aggregator) logf(format string, args ...any) {
	if a.opts.Logf != nil {
		a.opts.Logf(format, args...)
	}
}

func sortPoints(points []*nodev1.MetricPoint) {
	sort.Slice(points, func(i, j int) bool {
		if points[i].GetTs() != points[j].GetTs() {
			return points[i].GetTs() < points[j].GetTs()
		}
		if points[i].GetHostIp() != points[j].GetHostIp() {
			return points[i].GetHostIp() < points[j].GetHostIp()
		}
		if points[i].GetMetric() != points[j].GetMetric() {
			return points[i].GetMetric() < points[j].GetMetric()
		}
		if points[i].GetSamplingId() != points[j].GetSamplingId() {
			return points[i].GetSamplingId() < points[j].GetSamplingId()
		}
		return points[i].GetSource() < points[j].GetSource()
	})
}
