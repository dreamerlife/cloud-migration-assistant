package aggregator

import (
	"fmt"
	"sort"
	"strings"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
)

func bucketKeyToStateKey(k bucketKey) BucketKey {
	return BucketKey{HostIP: k.hostIP, Metric: k.metric, BucketTS: k.bucketTS, SamplingID: k.samplingID, Source: k.source}
}

func stateKeyToBucketKey(k BucketKey) bucketKey {
	return bucketKey{hostIP: k.HostIP, metric: k.Metric, bucketTS: k.BucketTS, samplingID: k.SamplingID, source: k.Source}
}

func stateFromAccum(k bucketKey, acc *accum, sealed bool) BucketState {
	return BucketState{
		Key:    bucketKeyToStateKey(k),
		Sum:    acc.sum,
		Max:    acc.max,
		Count:  acc.count,
		Sealed: sealed,
		Seen:   acc.seenFingerprints(),
	}
}

// saveOpenLocked 把新增/变更的未封口桶增量写入持久化存储（调用方持有 a.mu）。
func (a *Aggregator) saveOpenLocked(touched map[bucketKey]struct{}) {
	if a.opts.Store == nil || len(touched) == 0 {
		return
	}
	upserts := make([]BucketState, 0, len(touched))
	for key := range touched {
		acc := a.buckets[key]
		if acc == nil || acc.count <= 0 {
			continue
		}
		upserts = append(upserts, stateFromAccum(key, acc, false))
	}
	if len(upserts) == 0 {
		return
	}
	if err := a.opts.Store.SaveMetricBuckets(upserts, nil); err != nil {
		a.stats.PersistErrors++
		a.logf("aggregator: persist open buckets: %v", err)
	}
}

func (a *Aggregator) buildMetricMessages(points []*nodev1.MetricPoint) []*nodev1.NodeMessage {
	if a.opts.Enqueuer == nil || len(points) == 0 {
		return nil
	}
	batches := SplitMetricBatches(points, a.opts.MaxBatchPoints)
	msgs := make([]*nodev1.NodeMessage, 0, len(batches))
	for _, batch := range batches {
		msgs = append(msgs, &nodev1.NodeMessage{
			Body: &nodev1.NodeMessage_MetricBatch{MetricBatch: &nodev1.MetricBatch{Points: batch}},
		})
	}
	return msgs
}

// commitFlushLocked 在持有 a.mu 时事务性封口给定分钟桶：写入已封口桶状态、入队 MetricBatch，
// 可选推进水位；成功后从内存移除这些桶。失败时内存与存储均保持原状态等待重试。
func (a *Aggregator) commitFlushLocked(keys []bucketKey, watermark int64, advanceWatermark bool,
	evict bool) (int, int, error) {
	if len(keys) == 0 {
		return 0, 0, nil
	}
	sorted := append([]bucketKey(nil), keys...)
	sort.Slice(sorted, func(i, j int) bool {
		if sorted[i].bucketTS != sorted[j].bucketTS {
			return sorted[i].bucketTS < sorted[j].bucketTS
		}
		return keyLess(sorted[i], sorted[j])
	})
	points := make([]*nodev1.MetricPoint, 0, len(sorted))
	sealed := make([]BucketState, 0, len(sorted))
	for _, key := range sorted {
		acc := a.buckets[key]
		if acc == nil {
			continue
		}
		points = append(points, acc.toPoint(key))
		sealed = append(sealed, stateFromAccum(key, acc, true))
	}
	if len(points) == 0 {
		return 0, 0, nil
	}
	msgs := a.buildMetricMessages(points)
	if _, err := a.opts.Store.CommitMetricFlush(sealed, nil, msgs, watermark, advanceWatermark); err != nil {
		a.stats.PersistErrors++
		return 0, 0, fmt.Errorf("aggregator: commit metric flush: %w", err)
	}
	for _, key := range sorted {
		if _, ok := a.buckets[key]; ok {
			delete(a.buckets, key)
			if evict {
				a.stats.EvictedBuckets++
			}
		}
	}
	batches := len(msgs)
	if batches == 0 {
		batches = len(SplitMetricBatches(points, a.opts.MaxBatchPoints))
	}
	a.stats.FlushedPoints += uint64(len(points))
	a.stats.FlushedBatches += uint64(batches)
	if advanceWatermark && (!a.hasWatermark || watermark > a.watermarkTS) {
		a.watermarkTS = watermark
		a.hasWatermark = true
	}
	return len(points), batches, nil
}

// evictOldestPersistedLocked 持久化模式下先事务性封口最旧分钟桶以腾出内存空间（不推进水位）。
func (a *Aggregator) evictOldestPersistedLocked() error {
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
	var keys []bucketKey
	for k := range a.buckets {
		if k.bucketTS == oldestTS {
			keys = append(keys, k)
		}
	}
	_, _, err := a.commitFlushLocked(keys, 0, false, true)
	return err
}

func keyLess(a, b bucketKey) bool {
	if a.hostIP != b.hostIP {
		return a.hostIP < b.hostIP
	}
	if a.metric != b.metric {
		return a.metric < b.metric
	}
	if a.samplingID != b.samplingID {
		return a.samplingID < b.samplingID
	}
	return a.source < b.source
}

// flushExpiredPersisted 持久化模式下封口过期分钟桶：与入队同一事务提交，成功后推进水位；
// 封口桶保留在存储中供迟到补采合并，超过 MaxLateDrop + 10 分钟后清理。
func (a *Aggregator) flushExpiredPersisted(now time.Time) (int, int, error) {
	cutoff := now.UTC().Unix() - int64(WindowDuration/time.Second) - int64(a.opts.AllowedLateness/time.Second)
	alignedCutoff := AlignMinuteUTC(cutoff)

	a.mu.Lock()
	defer a.mu.Unlock()

	var keys []bucketKey
	for k := range a.buckets {
		if k.bucketTS <= cutoff {
			keys = append(keys, k)
		}
	}
	advance := cutoff >= 0 && (!a.hasWatermark || alignedCutoff > a.watermarkTS)
	flushedPts, batches := 0, 0
	if len(keys) > 0 {
		pts, b, err := a.commitFlushLocked(keys, alignedCutoff, advance, false)
		if err != nil {
			return 0, 0, err
		}
		flushedPts, batches = pts, b
	} else if advance {
		// 没有待封口数据时仅推进并持久化水位，保持迟到样本拒绝语义并在重启后生效。
		if _, err := a.opts.Store.CommitMetricFlush(nil, nil, nil, alignedCutoff, true); err != nil {
			a.stats.PersistErrors++
			return 0, 0, fmt.Errorf("aggregator: persist watermark: %w", err)
		}
		a.watermarkTS = alignedCutoff
		a.hasWatermark = true
	}
	if a.opts.MaxLateDrop > 0 {
		before := AlignMinuteUTC(now.UTC().Unix() - int64(a.opts.MaxLateDrop/time.Second) - 600)
		if err := a.opts.Store.DeleteMetricBucketsBefore(before); err != nil {
			a.stats.PersistErrors++
			a.logf("aggregator: cleanup sealed buckets: %v", err)
		}
	}
	return flushedPts, batches, nil
}

// flushAllPersisted 持久化模式下立即封口全部活跃桶（优雅关闭）：与入队同一事务提交。
func (a *Aggregator) flushAllPersisted() (int, int, error) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if len(a.buckets) == 0 {
		return 0, 0, nil
	}
	keys := make([]bucketKey, 0, len(a.buckets))
	var maxTS int64
	first := true
	for k := range a.buckets {
		keys = append(keys, k)
		if first || k.bucketTS > maxTS {
			maxTS = k.bucketTS
			first = false
		}
	}
	advance := !a.hasWatermark || maxTS > a.watermarkTS
	return a.commitFlushLocked(keys, maxTS, advance, false)
}

// sealedObservation 一条待合并进已封口分钟桶的补采观测。
type sealedObservation struct {
	ts          int64
	avgVal      float64
	maxVal      float64
	fingerprint string
}

// backfillPersisted 持久化模式下的断网补采：
//   - 开放窗口内合入活跃桶并持久化（不立即入队），并按观测指纹幂等去重；
//   - 已封口窗口内若命中保留中的已封口桶（同一主机/指标/分钟/来源），逐条按指纹去重后与既有累计值
//     合并并重报该分钟，避免仅用补采样本覆盖已入库统计值或重放导致重复计数；未命中时按补采样本
//     生成新点幂等写入。
func (a *Aggregator) backfillPersisted(hostIP string, points []*nodev1.MetricPoint) (int, int, error) {
	host := strings.TrimSpace(hostIP)
	nowTS := a.opts.Now().UTC().Unix()
	minAllowed := int64(0)
	if a.opts.MaxLateDrop > 0 && nowTS > 0 {
		minAllowed = AlignMinuteUTC(nowTS - int64(a.opts.MaxLateDrop/time.Second))
	}

	a.mu.Lock()
	defer a.mu.Unlock()

	openTouched := make(map[bucketKey]struct{})
	sealedIncoming := make(map[bucketKey][]sealedObservation)
	var invalidDropped, lateDropped uint64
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
		if !a.hasWatermark || bucketTS > a.watermarkTS {
			// 开放分钟桶：复用正常路径（含迟到丢弃、淘汰、指纹去重与 Accepted 统计）。
			for _, key := range a.addLocked(h, p.GetMetric(), p.GetTs(), avgVal, maxVal, nowTS,
				p.GetSamplingId(), p.GetSource()) {
				openTouched[key] = struct{}{}
			}
			continue
		}
		if minAllowed > 0 && bucketTS < minAllowed {
			lateDropped++
			continue
		}
		src := sourceOrDefault(p.GetSource())
		key := bucketKey{hostIP: h, metric: p.GetMetric(), bucketTS: bucketTS,
			samplingID: p.GetSamplingId(), source: src}
		sealedIncoming[key] = append(sealedIncoming[key], sealedObservation{
			ts: p.GetTs(), avgVal: avgVal, maxVal: maxVal,
			fingerprint: observationFingerprint(h, p.GetMetric(), p.GetTs(), avgVal, maxVal, p.GetSamplingId(), src),
		})
	}
	a.stats.InvalidDropped += invalidDropped
	a.stats.LateDropped += lateDropped
	a.saveOpenLocked(openTouched)

	if len(sealedIncoming) == 0 {
		return 0, 0, nil
	}
	existing, err := a.opts.Store.LoadMetricBucketsByHost(host)
	if err != nil {
		a.stats.PersistErrors++
		return 0, 0, fmt.Errorf("aggregator: load sealed buckets for backfill: %w", err)
	}
	existingByKey := make(map[bucketKey]*accum, len(existing))
	for _, st := range existing {
		if st.Count <= 0 {
			continue
		}
		acc := &accum{sum: st.Sum, max: st.Max, count: st.Count}
		if len(st.Seen) > 0 {
			acc.seen = make(map[string]struct{}, len(st.Seen))
			for _, fp := range st.Seen {
				acc.seen[fp] = struct{}{}
			}
		}
		existingByKey[stateKeyToBucketKey(st.Key)] = acc
	}
	keys := make([]bucketKey, 0, len(sealedIncoming))
	for key := range sealedIncoming {
		keys = append(keys, key)
	}
	sort.Slice(keys, func(i, j int) bool {
		if keys[i].bucketTS != keys[j].bucketTS {
			return keys[i].bucketTS < keys[j].bucketTS
		}
		return keyLess(keys[i], keys[j])
	})
	outPoints := make([]*nodev1.MetricPoint, 0, len(keys))
	upserts := make([]BucketState, 0, len(keys))
	var accepted, duplicates uint64
	for _, key := range keys {
		base := existingByKey[key]
		if base == nil {
			base = &accum{}
		}
		added := 0
		for _, obs := range sealedIncoming[key] {
			if base.addIfNew(obs.avgVal, obs.maxVal, obs.fingerprint) {
				added++
			} else {
				duplicates++
			}
		}
		if added == 0 {
			continue
		}
		accepted += uint64(added)
		outPoints = append(outPoints, base.toPoint(key))
		upserts = append(upserts, stateFromAccum(key, base, true))
	}
	a.stats.Accepted += accepted
	a.stats.DuplicateDropped += duplicates
	if len(outPoints) == 0 {
		return 0, 0, nil
	}
	sortPoints(outPoints)
	msgs := a.buildMetricMessages(outPoints)
	if _, err := a.opts.Store.CommitMetricFlush(upserts, nil, msgs, 0, false); err != nil {
		a.stats.PersistErrors++
		return 0, 0, fmt.Errorf("aggregator: commit backfill: %w", err)
	}
	batches := len(msgs)
	if batches == 0 {
		batches = len(SplitMetricBatches(outPoints, a.opts.MaxBatchPoints))
	}
	a.stats.FlushedPoints += uint64(len(outPoints))
	a.stats.FlushedBatches += uint64(batches)
	return len(outPoints), batches, nil
}
