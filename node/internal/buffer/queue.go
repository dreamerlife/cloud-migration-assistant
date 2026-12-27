// Package buffer SQLite 上报队列：断连期间缓存，上限 7 天，恢复后按序号续传。
//
// 序号在入队时分配并与消息一起持久化，保证跨连接、跨重启单调递增；
// 控制台按 (node_id, seq) 幂等入账，因此重发不会造成重复数据。
package buffer

import (
	"database/sql"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	"google.golang.org/protobuf/proto"

	// 纯 Go 的 SQLite 驱动：节点以 CGO_ENABLED=0 构建，不能使用 cgo 版本。
	_ "modernc.org/sqlite"

	nodev1 "cma/node/internal/pb/nodev1"
)

const (
	// DefaultRetention 队列保留时长（架构 4.3、PRD 第 4 章可用性）：超过即丢弃并记录。
	DefaultRetention = 7 * 24 * time.Hour
	// DefaultMaxInFlight 一次续传窗口内最多同时在途的消息数。
	DefaultMaxInFlight = 32
	// DefaultAckTimeout 等待一批消息被控制台确认的最长时间；超时后回到外层重新读取队列重发。
	DefaultAckTimeout = 30 * time.Second
	// DefaultAckPollInterval 查询确认进度的间隔。
	DefaultAckPollInterval = 50 * time.Millisecond

	// FileName 队列数据库文件名，位于节点配置的 data_dir 下。
	FileName = "upload.db"

	metaLastSeq      = "last_seq"
	metaDroppedTotal = "dropped_total"
)

// 建表语句：upload_queue 只保留未确认的消息，queue_meta 保存序号水位与丢弃计数。
const schema = `
CREATE TABLE IF NOT EXISTS upload_queue (
    seq        INTEGER PRIMARY KEY,
    payload    BLOB    NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_upload_queue_created_at ON upload_queue (created_at);
CREATE TABLE IF NOT EXISTS queue_meta (
    key   TEXT    PRIMARY KEY,
    value INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS task_checkpoint (
    task_id    TEXT    PRIMARY KEY,
    payload    BLOB    NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS perf_sampler_job (
    sampling_id TEXT    PRIMARY KEY,
    payload     BLOB    NOT NULL,
    updated_at  INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_perf_sampler_job_updated_at ON perf_sampler_job (updated_at);
CREATE TABLE IF NOT EXISTS metric_open_bucket (
    host_ip     TEXT    NOT NULL,
    metric      TEXT    NOT NULL,
    bucket_ts   INTEGER NOT NULL,
    sampling_id TEXT    NOT NULL DEFAULT '',
    source      TEXT    NOT NULL DEFAULT '',
    sum         REAL    NOT NULL,
    max         REAL    NOT NULL,
    count       INTEGER NOT NULL,
    sealed      INTEGER NOT NULL DEFAULT 0,
    seen        TEXT    NOT NULL DEFAULT '',
    updated_at  INTEGER NOT NULL,
    PRIMARY KEY (host_ip, metric, bucket_ts, sampling_id, source)
);
CREATE INDEX IF NOT EXISTS idx_metric_open_bucket_ts ON metric_open_bucket (bucket_ts);
`

// Options 队列参数；零值使用默认值。
type Options struct {
	// Retention 保留时长，零值取 DefaultRetention。
	Retention time.Duration
	// MaxInFlight 续传窗口，零值取 DefaultMaxInFlight。
	MaxInFlight int
	// AckTimeout 等待确认的最长时间，零值取 DefaultAckTimeout。
	AckTimeout time.Duration
	// AckPollInterval 查询确认进度的间隔，零值取 DefaultAckPollInterval。
	AckPollInterval time.Duration
	// Now 当前时间，零值取 time.Now；测试用固定时钟控制 created_at。
	Now func() time.Time
	// OnEnqueue 消息成功入队后回调（参数为分配的序号），用于唤醒已连接会话的续传协程（T2-07）。
	// 回调在队列锁释放后执行，不得阻塞。
	OnEnqueue func(seq uint64)
	// Logf 记录丢弃等事件，零值不记录。
	Logf func(format string, args ...any)
}

func (o Options) normalized() Options {
	if o.Retention <= 0 {
		o.Retention = DefaultRetention
	}
	if o.MaxInFlight <= 0 {
		o.MaxInFlight = DefaultMaxInFlight
	}
	if o.AckTimeout <= 0 {
		o.AckTimeout = DefaultAckTimeout
	}
	if o.AckPollInterval <= 0 {
		o.AckPollInterval = DefaultAckPollInterval
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	return o
}

// Record 一条待发送的上报消息。
type Record struct {
	Seq       uint64
	Body      *nodev1.NodeMessage
	CreatedAt time.Time
}

// Stats 队列概况，供日志与运维排查。
type Stats struct {
	Pending      int
	OldestAt     time.Time
	NewestAt     time.Time
	LastSeq      uint64
	DroppedTotal uint64
}

// Queue 本地上报队列。并发安全：序号分配与入队串行化，连接数固定为 1。
type Queue struct {
	db   *sql.DB
	opts Options
	mu   sync.Mutex
}

// Open 打开（或创建）dataDir 下的队列数据库。
func Open(dataDir string, opts Options) (*Queue, error) {
	if dataDir == "" {
		return nil, errors.New("buffer: data directory is required")
	}
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return nil, fmt.Errorf("buffer: create data directory: %w", err)
	}
	db, err := sql.Open("sqlite", filepath.Join(dataDir, FileName))
	if err != nil {
		return nil, fmt.Errorf("buffer: open database: %w", err)
	}
	// 单连接：避免写锁竞争，序号分配与入队也无需再处理 SQLITE_BUSY。
	db.SetMaxOpenConns(1)
	for _, pragma := range []string{
		"PRAGMA journal_mode=WAL",
		"PRAGMA synchronous=NORMAL",
		"PRAGMA busy_timeout=5000",
	} {
		if _, err := db.Exec(pragma); err != nil {
			_ = db.Close()
			return nil, fmt.Errorf("buffer: apply %s: %w", pragma, err)
		}
	}
	if _, err := db.Exec(schema); err != nil {
		_ = db.Close()
		return nil, fmt.Errorf("buffer: create schema: %w", err)
	}
	return &Queue{db: db, opts: opts.normalized()}, nil
}

// Close 关闭数据库。
func (q *Queue) Close() error { return q.db.Close() }

// Next 实现 session.SeqSource：分配并持久化下一个上报序号。
// 分配失败时返回 0（调用方应改用 Enqueue 以拿到错误）。
func (q *Queue) Next() uint64 {
	q.mu.Lock()
	defer q.mu.Unlock()
	tx, err := q.db.Begin()
	if err != nil {
		q.logf("buffer: allocate sequence: %v", err)
		return 0
	}
	defer func() { _ = tx.Rollback() }()
	seq, err := allocate(tx)
	if err != nil {
		q.logf("buffer: allocate sequence: %v", err)
		return 0
	}
	if err := tx.Commit(); err != nil {
		q.logf("buffer: allocate sequence: %v", err)
		return 0
	}
	return seq
}

// Enqueue 分配序号并把消息写入队列，返回分配的序号。
// 消息体只保留 oneof body，序号由队列决定，不接受调用方预设。
func (q *Queue) Enqueue(body *nodev1.NodeMessage) (uint64, error) {
	if err := validate(body); err != nil {
		return 0, err
	}
	payload, err := proto.Marshal(&nodev1.NodeMessage{Body: body.GetBody()})
	if err != nil {
		return 0, fmt.Errorf("buffer: encode message: %w", err)
	}
	seq, err := q.enqueue(payload)
	if err != nil {
		return 0, err
	}
	if q.opts.OnEnqueue != nil {
		q.opts.OnEnqueue(seq)
	}
	return seq, nil
}

func (q *Queue) enqueue(payload []byte) (uint64, error) {
	q.mu.Lock()
	defer q.mu.Unlock()
	tx, err := q.db.Begin()
	if err != nil {
		return 0, fmt.Errorf("buffer: begin transaction: %w", err)
	}
	defer func() { _ = tx.Rollback() }()
	seq, err := allocate(tx)
	if err != nil {
		return 0, err
	}
	if _, err := tx.Exec(`INSERT INTO upload_queue (seq, payload, created_at) VALUES (?, ?, ?)`,
		int64(seq), payload, q.opts.Now().UnixMilli()); err != nil {
		return 0, fmt.Errorf("buffer: insert message: %w", err)
	}
	if err := tx.Commit(); err != nil {
		return 0, fmt.Errorf("buffer: commit message: %w", err)
	}
	return seq, nil
}

// Pending 按序号升序返回最多 limit 条未确认的消息；limit <= 0 时取续传窗口大小。
func (q *Queue) Pending(limit int) ([]Record, error) {
	if limit <= 0 {
		limit = q.opts.MaxInFlight
	}
	rows, err := q.db.Query(`SELECT seq, payload, created_at FROM upload_queue ORDER BY seq LIMIT ?`, limit)
	if err != nil {
		return nil, fmt.Errorf("buffer: query pending: %w", err)
	}
	defer func() { _ = rows.Close() }()
	var records []Record
	for rows.Next() {
		var (
			seq       int64
			payload   []byte
			createdAt int64
		)
		if err := rows.Scan(&seq, &payload, &createdAt); err != nil {
			return nil, fmt.Errorf("buffer: scan pending: %w", err)
		}
		body := &nodev1.NodeMessage{}
		if err := proto.Unmarshal(payload, body); err != nil {
			return nil, fmt.Errorf("buffer: decode message %d: %w", seq, err)
		}
		records = append(records, Record{Seq: uint64(seq), Body: body, CreatedAt: time.UnixMilli(createdAt)})
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("buffer: read pending: %w", err)
	}
	return records, nil
}

// Ack 确认到 seq 为止的消息并从队列删除，返回删除的行数。
//
// 控制台在同一条流内按收到顺序逐条回 Ack，因此 Ack 序号单调不减，
// 可以按前缀删除；删除后重连不会重发已确认的消息。
func (q *Queue) Ack(seq uint64) (int, error) {
	if seq == 0 {
		return 0, nil
	}
	result, err := q.db.Exec(`DELETE FROM upload_queue WHERE seq <= ?`, int64(seq))
	if err != nil {
		return 0, fmt.Errorf("buffer: acknowledge: %w", err)
	}
	affected, err := result.RowsAffected()
	if err != nil {
		return 0, fmt.Errorf("buffer: acknowledge: %w", err)
	}
	return int(affected), nil
}

// PurgeExpired 丢弃超过保留时长的消息并累加丢弃计数，返回丢弃的行数。
// 丢弃只按入队时间判断，与是否已发送无关。
func (q *Queue) PurgeExpired() (int, error) {
	cutoff := q.opts.Now().Add(-q.opts.Retention).UnixMilli()
	q.mu.Lock()
	defer q.mu.Unlock()
	tx, err := q.db.Begin()
	if err != nil {
		return 0, fmt.Errorf("buffer: begin transaction: %w", err)
	}
	defer func() { _ = tx.Rollback() }()

	var minSeq, maxSeq sql.NullInt64
	if err := tx.QueryRow(`SELECT MIN(seq), MAX(seq) FROM upload_queue WHERE created_at < ?`,
		cutoff).Scan(&minSeq, &maxSeq); err != nil {
		return 0, fmt.Errorf("buffer: inspect expired: %w", err)
	}
	result, err := tx.Exec(`DELETE FROM upload_queue WHERE created_at < ?`, cutoff)
	if err != nil {
		return 0, fmt.Errorf("buffer: delete expired: %w", err)
	}
	affected, err := result.RowsAffected()
	if err != nil {
		return 0, fmt.Errorf("buffer: delete expired: %w", err)
	}
	dropped := int(affected)
	if dropped > 0 {
		if _, err := tx.Exec(`INSERT INTO queue_meta (key, value) VALUES (?, ?)
			ON CONFLICT (key) DO UPDATE SET value = value + excluded.value`,
			metaDroppedTotal, dropped); err != nil {
			return 0, fmt.Errorf("buffer: record dropped: %w", err)
		}
	}
	if err := tx.Commit(); err != nil {
		return 0, fmt.Errorf("buffer: commit purge: %w", err)
	}
	if dropped > 0 {
		q.logf("buffer: dropped %d message(s) older than %s (seq %d..%d)",
			dropped, q.opts.Retention, minSeq.Int64, maxSeq.Int64)
	}
	return dropped, nil
}

// Stats 返回队列概况。
func (q *Queue) Stats() (Stats, error) {
	var stats Stats
	var oldest, newest sql.NullInt64
	if err := q.db.QueryRow(`SELECT COUNT(*), MIN(created_at), MAX(created_at) FROM upload_queue`).
		Scan(&stats.Pending, &oldest, &newest); err != nil {
		return Stats{}, fmt.Errorf("buffer: read stats: %w", err)
	}
	if oldest.Valid {
		stats.OldestAt = time.UnixMilli(oldest.Int64)
	}
	if newest.Valid {
		stats.NewestAt = time.UnixMilli(newest.Int64)
	}
	lastSeq, err := q.meta(metaLastSeq)
	if err != nil {
		return Stats{}, err
	}
	stats.LastSeq = lastSeq
	dropped, err := q.meta(metaDroppedTotal)
	if err != nil {
		return Stats{}, err
	}
	stats.DroppedTotal = dropped
	return stats, nil
}

func (q *Queue) meta(key string) (uint64, error) {
	var value int64
	err := q.db.QueryRow(`SELECT value FROM queue_meta WHERE key = ?`, key).Scan(&value)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	if err != nil {
		return 0, fmt.Errorf("buffer: read %s: %w", key, err)
	}
	return uint64(value), nil
}

func (q *Queue) logf(format string, args ...any) {
	if q.opts.Logf != nil {
		q.opts.Logf(format, args...)
	}
}

// allocate 在事务内把序号水位加一并返回新序号。
func allocate(tx *sql.Tx) (uint64, error) {
	var last int64
	err := tx.QueryRow(`SELECT value FROM queue_meta WHERE key = ?`, metaLastSeq).Scan(&last)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return 0, fmt.Errorf("buffer: read sequence: %w", err)
	}
	next := last + 1
	if _, err := tx.Exec(`INSERT INTO queue_meta (key, value) VALUES (?, ?)
		ON CONFLICT (key) DO UPDATE SET value = excluded.value`, metaLastSeq, next); err != nil {
		return 0, fmt.Errorf("buffer: write sequence: %w", err)
	}
	return uint64(next), nil
}

// validate 与 session.Send 的规则一致：握手、心跳与证书续签不入队列。
func validate(body *nodev1.NodeMessage) error {
	if body == nil {
		return errors.New("buffer: message is required")
	}
	if body.GetHello() != nil {
		return errors.New("buffer: hello must not be queued")
	}
	if body.GetHeartbeat() != nil {
		return errors.New("buffer: heartbeat must not be queued")
	}
	if body.GetCertRenewRequest() != nil {
		return errors.New("buffer: certificate renewal must not be queued")
	}
	if body.GetBody() == nil {
		return errors.New("buffer: message body is required")
	}
	return nil
}
