package buffer

import (
	"errors"
	"fmt"
	"time"
)

// PerfSamplerJobRecord 无代理持续采样作业的持久化记录（payload 由 perfsampler 负责编解码）。
type PerfSamplerJobRecord struct {
	SamplingID string
	Payload    []byte
	UpdatedAt  time.Time
}

// SavePerfSamplerJob 新增或更新一条采样作业记录（upload.db 的 perf_sampler_job 表）。
func (q *Queue) SavePerfSamplerJob(samplingID string, payload []byte, updatedAt time.Time) error {
	if samplingID == "" {
		return errors.New("buffer: perf sampler sampling_id is required")
	}
	if len(payload) == 0 {
		return errors.New("buffer: perf sampler payload is required")
	}
	if updatedAt.IsZero() {
		updatedAt = q.opts.Now()
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	if _, err := q.db.Exec(`INSERT INTO perf_sampler_job (sampling_id, payload, updated_at) VALUES (?, ?, ?)
		ON CONFLICT(sampling_id) DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at`,
		samplingID, payload, updatedAt.Unix()); err != nil {
		return fmt.Errorf("buffer: save perf sampler job: %w", err)
	}
	return nil
}

// LoadPerfSamplerJobs 读取全部采样作业记录（节点重启恢复用）。
func (q *Queue) LoadPerfSamplerJobs() ([]PerfSamplerJobRecord, error) {
	q.mu.Lock()
	defer q.mu.Unlock()
	rows, err := q.db.Query(`SELECT sampling_id, payload, updated_at FROM perf_sampler_job ORDER BY updated_at, sampling_id`)
	if err != nil {
		return nil, fmt.Errorf("buffer: query perf sampler jobs: %w", err)
	}
	defer func() { _ = rows.Close() }()
	var records []PerfSamplerJobRecord
	for rows.Next() {
		var (
			samplingID string
			payload    []byte
			updatedAt  int64
		)
		if err := rows.Scan(&samplingID, &payload, &updatedAt); err != nil {
			return nil, fmt.Errorf("buffer: scan perf sampler job: %w", err)
		}
		records = append(records, PerfSamplerJobRecord{
			SamplingID: samplingID,
			Payload:    payload,
			UpdatedAt:  time.Unix(updatedAt, 0),
		})
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("buffer: read perf sampler jobs: %w", err)
	}
	return records, nil
}

// DeletePerfSamplerJob 删除超过保留期的终态采样作业记录。
func (q *Queue) DeletePerfSamplerJob(samplingID string) error {
	if samplingID == "" {
		return nil
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	if _, err := q.db.Exec(`DELETE FROM perf_sampler_job WHERE sampling_id = ?`, samplingID); err != nil {
		return fmt.Errorf("buffer: delete perf sampler job: %w", err)
	}
	return nil
}
