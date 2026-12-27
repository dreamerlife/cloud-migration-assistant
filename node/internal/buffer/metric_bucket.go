package buffer

import (
	"database/sql"
	"errors"
	"fmt"
	"strings"

	"google.golang.org/protobuf/proto"

	nodev1 "cma/node/internal/pb/nodev1"
)

// metaAggregatorWatermark 分钟聚合水位（已封口并持久入队的最大分钟桶时间戳）在 queue_meta 中的键。
const metaAggregatorWatermark = "aggregator_watermark"

// MetricBucketKey 分钟指标桶持久化键。
type MetricBucketKey struct {
	HostIP     string
	Metric     string
	BucketTS   int64
	SamplingID string
	Source     string
}

// MetricBucketState 分钟指标桶累计值快照；Sealed=true 表示已封口入队，保留用于迟到补采合并。
// Seen 是该桶已吸收样本的指纹集合（幂等去重：Agent 重发或补采重放不会重复计入）。
type MetricBucketState struct {
	Key    MetricBucketKey
	Sum    float64
	Max    float64
	Count  int64
	Sealed bool
	Seen   []string
}

// LoadMetricState 读取全部分钟桶快照、聚合水位与是否存在水位（重启恢复）。
func (q *Queue) LoadMetricState() ([]MetricBucketState, int64, bool, error) {
	buckets, err := q.loadMetricBuckets("")
	if err != nil {
		return nil, 0, false, err
	}
	watermark, err := q.metricWatermark()
	if err != nil {
		return nil, 0, false, err
	}
	hasWatermark := watermark > 0
	return buckets, watermark, hasWatermark, nil
}

// LoadMetricBucketsByHost 返回指定主机的分钟桶快照（含已封口桶，用于补采合并）。
func (q *Queue) LoadMetricBucketsByHost(hostIP string) ([]MetricBucketState, error) {
	return q.loadMetricBuckets(hostIP)
}

func (q *Queue) loadMetricBuckets(hostIP string) ([]MetricBucketState, error) {
	query := `SELECT host_ip, metric, bucket_ts, sampling_id, source, sum, max, count, sealed, seen FROM metric_open_bucket`
	var args []any
	if hostIP != "" {
		query += ` WHERE host_ip = ?`
		args = append(args, hostIP)
	}
	rows, err := q.db.Query(query, args...)
	if err != nil {
		return nil, fmt.Errorf("buffer: query metric buckets: %w", err)
	}
	defer func() { _ = rows.Close() }()
	var out []MetricBucketState
	for rows.Next() {
		var (
			key    MetricBucketKey
			state  MetricBucketState
			sealed int
			seen   string
		)
		if err := rows.Scan(&key.HostIP, &key.Metric, &key.BucketTS, &key.SamplingID, &key.Source,
			&state.Sum, &state.Max, &state.Count, &sealed, &seen); err != nil {
			return nil, fmt.Errorf("buffer: scan metric bucket: %w", err)
		}
		state.Key = key
		state.Sealed = sealed != 0
		if seen != "" {
			state.Seen = strings.Fields(seen)
		}
		out = append(out, state)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("buffer: read metric buckets: %w", err)
	}
	return out, nil
}

func (q *Queue) metricWatermark() (int64, error) {
	var watermark int64
	err := q.db.QueryRow(`SELECT value FROM queue_meta WHERE key = ?`, metaAggregatorWatermark).Scan(&watermark)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	if err != nil {
		return 0, fmt.Errorf("buffer: read aggregator watermark: %w", err)
	}
	return watermark, nil
}

// SaveMetricBuckets 在单事务内写入/更新分钟桶快照并删除指定桶（未封口桶增量保存）。
func (q *Queue) SaveMetricBuckets(upserts []MetricBucketState, deletes []MetricBucketKey) error {
	if len(upserts) == 0 && len(deletes) == 0 {
		return nil
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	tx, err := q.db.Begin()
	if err != nil {
		return fmt.Errorf("buffer: begin metric bucket save: %w", err)
	}
	defer func() { _ = tx.Rollback() }()
	nowMS := q.opts.Now().UnixMilli()
	for _, state := range upserts {
		if err := upsertMetricBucket(tx, state, nowMS); err != nil {
			return err
		}
	}
	for _, key := range deletes {
		if err := deleteMetricBucket(tx, key); err != nil {
			return err
		}
	}
	if err := tx.Commit(); err != nil {
		return fmt.Errorf("buffer: commit metric bucket save: %w", err)
	}
	return nil
}

// CommitMetricFlush 在单个事务内完成分钟桶封口入队：
// 写入已封口桶状态、删除指定桶、为每条消息分配序号写入 upload_queue、可选推进水位；
// 任一步失败整体回滚（内存桶与存储保持原状态等待重试）。成功后按顺序触发 OnEnqueue。
func (q *Queue) CommitMetricFlush(sealed []MetricBucketState, deleteKeys []MetricBucketKey,
	messages []*nodev1.NodeMessage, watermark int64, advanceWatermark bool) ([]uint64, error) {
	payloads := make([][]byte, 0, len(messages))
	for _, msg := range messages {
		if err := validate(msg); err != nil {
			return nil, err
		}
		payload, err := proto.Marshal(&nodev1.NodeMessage{Body: msg.GetBody()})
		if err != nil {
			return nil, fmt.Errorf("buffer: encode metric message: %w", err)
		}
		payloads = append(payloads, payload)
	}
	if len(sealed) == 0 && len(deleteKeys) == 0 && len(payloads) == 0 && !advanceWatermark {
		return nil, nil
	}

	q.mu.Lock()
	tx, err := q.db.Begin()
	if err != nil {
		q.mu.Unlock()
		return nil, fmt.Errorf("buffer: begin metric flush: %w", err)
	}
	rollback := func(cause error) ([]uint64, error) {
		_ = tx.Rollback()
		q.mu.Unlock()
		return nil, cause
	}
	nowMS := q.opts.Now().UnixMilli()
	for _, state := range sealed {
		if err := upsertMetricBucket(tx, state, nowMS); err != nil {
			return rollback(err)
		}
	}
	for _, key := range deleteKeys {
		if err := deleteMetricBucket(tx, key); err != nil {
			return rollback(err)
		}
	}
	seqs := make([]uint64, 0, len(payloads))
	for _, payload := range payloads {
		seq, err := allocate(tx)
		if err != nil {
			return rollback(err)
		}
		if _, err := tx.Exec(`INSERT INTO upload_queue (seq, payload, created_at) VALUES (?, ?, ?)`,
			int64(seq), payload, nowMS); err != nil {
			return rollback(fmt.Errorf("buffer: insert metric message: %w", err))
		}
		seqs = append(seqs, seq)
	}
	if advanceWatermark {
		if _, err := tx.Exec(`INSERT INTO queue_meta (key, value) VALUES (?, ?)
			ON CONFLICT (key) DO UPDATE SET value = excluded.value`, metaAggregatorWatermark, watermark); err != nil {
			return rollback(fmt.Errorf("buffer: write aggregator watermark: %w", err))
		}
	}
	if err := tx.Commit(); err != nil {
		return rollback(fmt.Errorf("buffer: commit metric flush: %w", err))
	}
	q.mu.Unlock()
	if q.opts.OnEnqueue != nil {
		for _, seq := range seqs {
			q.opts.OnEnqueue(seq)
		}
	}
	return seqs, nil
}

// DeleteMetricBucketsBefore 清理超过补采合并保留期的已封口分钟桶（未封口桶不受影响）。
func (q *Queue) DeleteMetricBucketsBefore(bucketTS int64) error {
	q.mu.Lock()
	defer q.mu.Unlock()
	if _, err := q.db.Exec(`DELETE FROM metric_open_bucket WHERE sealed = 1 AND bucket_ts < ?`, bucketTS); err != nil {
		return fmt.Errorf("buffer: delete expired sealed metric buckets: %w", err)
	}
	return nil
}

func upsertMetricBucket(tx *sql.Tx, state MetricBucketState, nowMS int64) error {
	sealed := 0
	if state.Sealed {
		sealed = 1
	}
	seen := strings.Join(state.Seen, " ")
	if _, err := tx.Exec(`INSERT INTO metric_open_bucket
		(host_ip, metric, bucket_ts, sampling_id, source, sum, max, count, sealed, seen, updated_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (host_ip, metric, bucket_ts, sampling_id, source) DO UPDATE SET
			sum = excluded.sum, max = excluded.max, count = excluded.count,
			sealed = excluded.sealed, seen = excluded.seen, updated_at = excluded.updated_at`,
		state.Key.HostIP, state.Key.Metric, state.Key.BucketTS, state.Key.SamplingID, state.Key.Source,
		state.Sum, state.Max, state.Count, sealed, seen, nowMS); err != nil {
		return fmt.Errorf("buffer: upsert metric bucket: %w", err)
	}
	return nil
}

func deleteMetricBucket(tx *sql.Tx, key MetricBucketKey) error {
	if _, err := tx.Exec(`DELETE FROM metric_open_bucket
		WHERE host_ip = ? AND metric = ? AND bucket_ts = ? AND sampling_id = ? AND source = ?`,
		key.HostIP, key.Metric, key.BucketTS, key.SamplingID, key.Source); err != nil {
		return fmt.Errorf("buffer: delete metric bucket: %w", err)
	}
	return nil
}
