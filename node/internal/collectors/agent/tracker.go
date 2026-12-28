package agent

import (
	"sort"
	"sync"
	"time"
)

type trackerConfig struct {
	DedupeWindow       time.Duration
	Retention          time.Duration
	ShortConnThreshold time.Duration
}

type trackerStats struct {
	NewConnections    uint64
	MergedEvents      uint64
	DuplicateEvents   uint64
	ClosedConnections uint64
	ShortConnections  uint64
}

// tracker 维护连接快照、轮询/eBPF 事件去重合并与窗口统计。
type tracker struct {
	mu        sync.Mutex
	cfg       trackerConfig
	records   map[string]*Record
	newTimes  []time.Time
	lastPrune time.Time
	stats     trackerStats
}

func newTracker(cfg trackerConfig) *tracker {
	if cfg.DedupeWindow <= 0 {
		cfg.DedupeWindow = DefaultDedupeWindow
	}
	if cfg.Retention <= 0 {
		cfg.Retention = DefaultRetention
	}
	if cfg.ShortConnThreshold <= 0 {
		cfg.ShortConnThreshold = DefaultShortConnThreshold
	}
	return &tracker{
		cfg:     cfg,
		records: make(map[string]*Record),
	}
}

func addSource(rec *Record, src string) bool {
	for _, s := range rec.Sources {
		if s == src {
			return false
		}
	}
	rec.Sources = append(rec.Sources, src)
	return true
}

func copySources(s []string) []string {
	if len(s) == 0 {
		return nil
	}
	out := make([]string, len(s))
	copy(out, s)
	return out
}

func mergeConnFields(dst *Conn, src Conn) {
	if src.State > 0 {
		dst.State = src.State
		dst.StateName = src.StateName
	}
	if src.UID != 0 {
		dst.UID = src.UID
	}
	if src.Inode != 0 {
		dst.Inode = src.Inode
	}
	if src.PID != 0 && dst.PID == 0 {
		dst.PID = src.PID
	}
	if dst.LocalAddr == "" {
		dst.LocalAddr = src.LocalAddr
	}
	if dst.RemoteAddr == "" {
		dst.RemoteAddr = src.RemoteAddr
	}
}

func newRecordFromConn(conn Conn, src string, now time.Time) *Record {
	return &Record{
		Key:       conn.Key(),
		Conn:      conn,
		Sources:   []string{src},
		FirstSeen: now,
		LastSeen:  now,
	}
}

func newRecordFromEBPF(ev EBPFConn, now time.Time) *Record {
	conn := ev.Conn
	if conn.PID == 0 {
		// eBPF 的 pid 为线程 ID，进程名/启动参数需按进程 ID（tgid）读取 /proc/<pid>。
		if ev.TGID != 0 {
			conn.PID = ev.TGID
		} else {
			conn.PID = ev.PID
		}
	}
	rec := newRecordFromConn(conn, SourceEBPF, now)
	rec.Direction = ev.Direction
	return rec
}

func (t *tracker) pruneLocked(now time.Time) {
	// 清理不需要每个事件都执行：最多每 1 秒执行一次，避免在高频 eBPF 事件下
	// 每次事件都遍历全部保留记录造成 O(n^2) 的 CPU 开销。
	if !t.lastPrune.IsZero() && now.Sub(t.lastPrune) < time.Second {
		return
	}
	t.lastPrune = now
	for key, rec := range t.records {
		if rec.Closed && now.Sub(rec.ClosedAt) > t.cfg.Retention {
			delete(t.records, key)
		}
	}
	minKeep := t.cfg.Retention
	if minKeep < 5*time.Minute {
		minKeep = 5 * time.Minute
	}
	cutoff := now.Add(-minKeep)
	idx := 0
	for idx < len(t.newTimes) && t.newTimes[idx].Before(cutoff) {
		idx++
	}
	if idx > 0 {
		t.newTimes = append(t.newTimes[:0], t.newTimes[idx:]...)
	}
}

func (t *tracker) emitEvent(kind, source string, rec *Record, now time.Time) Event {
	return Event{
		Kind:      kind,
		Source:    source,
		Key:       rec.Key,
		Conn:      rec.Conn,
		Direction: rec.Direction,
		Sources:   copySources(rec.Sources),
		FirstSeen: rec.FirstSeen,
		LastSeen:  rec.LastSeen,
		Time:      now,
	}
}

// ApplyPoll 将一次轮询快照合并进跟踪器：检测新连接与已关闭连接，并与 eBPF 事件去重。
func (t *tracker) ApplyPoll(conns []Conn, now time.Time) []Event {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.pruneLocked(now)

	cur := make(map[string]Conn, len(conns))
	for _, cn := range conns {
		if !cn.Trackable() {
			continue
		}
		key := cn.Key()
		if existing, ok := cur[key]; ok {
			mergeConnFields(&existing, cn)
			cur[key] = existing
		} else {
			cur[key] = cn
		}
	}

	var events []Event
	for key, cn := range cur {
		rec, ok := t.records[key]
		if !ok || rec.Closed {
			if ok && rec.Closed {
				// 同一四元组在关闭后再次出现，视为新的连接实例。
				t.records[key] = newRecordFromConn(cn, SourcePoll, now)
			} else {
				t.records[key] = newRecordFromConn(cn, SourcePoll, now)
			}
			newRec := t.records[key]
			rec = newRec
			t.stats.NewConnections++
			t.newTimes = append(t.newTimes, now)
			events = append(events, t.emitEvent(EventNew, SourcePoll, rec, now))
			continue
		}
		rec.LastSeen = now
		mergeConnFields(&rec.Conn, cn)
		if addSource(rec, SourcePoll) {
			t.stats.MergedEvents++
			events = append(events, t.emitEvent(EventMerged, SourcePoll, rec, now))
		}
	}

	for key, rec := range t.records {
		if rec.Closed {
			continue
		}
		if _, ok := cur[key]; ok {
			continue
		}
		// 本轮快照中不再存在：标记关闭。eBPF 已发现但轮询未再看到的短连接
		// 也会在这里关闭，从而获得不超过一个轮询周期的观测时长。
		rec.Closed = true
		rec.ClosedAt = now
		rec.LastSeen = now
		rec.ObservedMS = now.Sub(rec.FirstSeen).Milliseconds()
		if now.Sub(rec.FirstSeen) <= t.cfg.ShortConnThreshold {
			rec.ShortConn = true
			t.stats.ShortConnections++
		}
		t.stats.ClosedConnections++
		events = append(events, t.emitEvent(EventClosed, "", rec, now))
	}
	return events
}

// ApplyEBPF 将 eBPF connect/accept 事件合并进跟踪器（按连接键与时间窗口去重）。
func (t *tracker) ApplyEBPF(ev EBPFConn, now time.Time) []Event {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.pruneLocked(now)

	key := ev.Key()
	rec, ok := t.records[key]
	if ok {
		mergeFresh := !rec.Closed || now.Sub(rec.ClosedAt) <= t.cfg.DedupeWindow
		if mergeFresh {
			if addSource(rec, SourceEBPF) {
				if now.Before(rec.FirstSeen) {
					rec.FirstSeen = now
				}
				if now.After(rec.LastSeen) {
					rec.LastSeen = now
				}
				if rec.Direction == "" || rec.Direction == DirectionUnknown {
					rec.Direction = ev.Direction
				}
				if rec.Conn.State == 0 {
					rec.Conn.State = ev.State
					rec.Conn.StateName = ev.StateName
				}
				t.stats.MergedEvents++
				return []Event{t.emitEvent(EventMerged, SourceEBPF, rec, now)}
			}
			t.stats.DuplicateEvents++
			return nil
		}
		// 关闭超过去重窗口后同四元组再次出现：视为新连接实例。
	}
	newRec := newRecordFromEBPF(ev, now)
	t.records[key] = newRec
	t.stats.NewConnections++
	t.newTimes = append(t.newTimes, now)
	return []Event{t.emitEvent(EventNew, SourceEBPF, newRec, now)}
}

// Snapshot 返回当前保留的连接记录副本（按首次发现时间排序）。
func (t *tracker) Snapshot() []Record {
	t.mu.Lock()
	defer t.mu.Unlock()
	out := make([]Record, 0, len(t.records))
	for _, rec := range t.records {
		cp := *rec
		cp.Sources = copySources(rec.Sources)
		out = append(out, cp)
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].FirstSeen.Equal(out[j].FirstSeen) {
			return out[i].Key < out[j].Key
		}
		return out[i].FirstSeen.Before(out[j].FirstSeen)
	})
	return out
}

// Stats 返回跟踪器统计；window 内新增连接数按事件时间滑动窗口计算。
func (t *tracker) Stats(now time.Time, window time.Duration) (trackerStats, uint64, int) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if window <= 0 {
		window = DefaultShortConnThreshold
	}
	since := now.Add(-window)
	var windowNew uint64
	for i := len(t.newTimes) - 1; i >= 0; i-- {
		if t.newTimes[i].Before(since) {
			break
		}
		windowNew++
	}
	return t.stats, windowNew, len(t.records)
}
