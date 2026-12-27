package main

import (
	"cma/node/internal/aggregator"
	"cma/node/internal/buffer"
	nodev1 "cma/node/internal/pb/nodev1"
)

// queueAggregatorStore 把 upload.db 的聚合器持久化方法适配为 aggregator.StateStore。
// 未封口分钟桶、已封口分钟桶与水位都保存在节点本地 SQLite；封口入队与桶状态更新同事务提交。
type queueAggregatorStore struct {
	queue *buffer.Queue
}

func (s queueAggregatorStore) LoadMetricState() ([]aggregator.BucketState, int64, bool, error) {
	buckets, watermark, hasWatermark, err := s.queue.LoadMetricState()
	if err != nil {
		return nil, 0, false, err
	}
	out := make([]aggregator.BucketState, 0, len(buckets))
	for _, bucket := range buckets {
		out = append(out, fromBufferBucket(bucket))
	}
	return out, watermark, hasWatermark, nil
}

func (s queueAggregatorStore) LoadMetricBucketsByHost(hostIP string) ([]aggregator.BucketState, error) {
	buckets, err := s.queue.LoadMetricBucketsByHost(hostIP)
	if err != nil {
		return nil, err
	}
	out := make([]aggregator.BucketState, 0, len(buckets))
	for _, bucket := range buckets {
		out = append(out, fromBufferBucket(bucket))
	}
	return out, nil
}

func (s queueAggregatorStore) SaveMetricBuckets(upserts []aggregator.BucketState,
	deletes []aggregator.BucketKey) error {
	bucketUpserts := make([]buffer.MetricBucketState, 0, len(upserts))
	for _, state := range upserts {
		bucketUpserts = append(bucketUpserts, toBufferBucket(state))
	}
	bucketDeletes := make([]buffer.MetricBucketKey, 0, len(deletes))
	for _, key := range deletes {
		bucketDeletes = append(bucketDeletes, toBufferKey(key))
	}
	return s.queue.SaveMetricBuckets(bucketUpserts, bucketDeletes)
}

func (s queueAggregatorStore) CommitMetricFlush(sealed []aggregator.BucketState,
	deleteKeys []aggregator.BucketKey, messages []*nodev1.NodeMessage, watermark int64,
	advanceWatermark bool) ([]uint64, error) {
	bucketSealed := make([]buffer.MetricBucketState, 0, len(sealed))
	for _, state := range sealed {
		bucketSealed = append(bucketSealed, toBufferBucket(state))
	}
	bucketDeletes := make([]buffer.MetricBucketKey, 0, len(deleteKeys))
	for _, key := range deleteKeys {
		bucketDeletes = append(bucketDeletes, toBufferKey(key))
	}
	return s.queue.CommitMetricFlush(bucketSealed, bucketDeletes, messages, watermark, advanceWatermark)
}

func (s queueAggregatorStore) DeleteMetricBucketsBefore(bucketTS int64) error {
	return s.queue.DeleteMetricBucketsBefore(bucketTS)
}

func toBufferKey(key aggregator.BucketKey) buffer.MetricBucketKey {
	return buffer.MetricBucketKey{
		HostIP: key.HostIP, Metric: key.Metric, BucketTS: key.BucketTS,
		SamplingID: key.SamplingID, Source: key.Source,
	}
}

func toBufferBucket(state aggregator.BucketState) buffer.MetricBucketState {
	return buffer.MetricBucketState{
		Key: toBufferKey(state.Key), Sum: state.Sum, Max: state.Max, Count: state.Count,
		Sealed: state.Sealed, Seen: state.Seen,
	}
}

func fromBufferBucket(state buffer.MetricBucketState) aggregator.BucketState {
	key := state.Key
	return aggregator.BucketState{
		Key: aggregator.BucketKey{
			HostIP: key.HostIP, Metric: key.Metric, BucketTS: key.BucketTS,
			SamplingID: key.SamplingID, Source: key.Source,
		},
		Sum: state.Sum, Max: state.Max, Count: state.Count, Sealed: state.Sealed, Seen: state.Seen,
	}
}
