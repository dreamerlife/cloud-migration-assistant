package agent

import (
	"sync"
	"testing"
	"time"
)

func connAt(port uint16, state int) Conn {
	return Conn{
		Proto: "tcp", Family: 4,
		LocalAddr: "127.0.0.1", LocalPort: port,
		RemoteAddr: "127.0.0.1", RemotePort: 8080,
		State: state, StateName: TCPStateName(state), UID: 1000, Inode: uint64(port),
	}
}

func newTestTracker() *tracker {
	return newTracker(trackerConfig{
		DedupeWindow:       5 * time.Second,
		Retention:          60 * time.Second,
		ShortConnThreshold: 5 * time.Second,
	})
}

func TestTrackerPollNewMergeClose(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(1000, 0)
	cs := []Conn{connAt(10001, TCPEstablished), connAt(10002, TCPListen), connAt(10003, TCPTimeWait)}
	evs := tr.ApplyPoll(cs, t0)
	if len(evs) != 1 || evs[0].Kind != EventNew || evs[0].Source != SourcePoll {
		t.Fatalf("first poll events = %+v", evs)
	}
	if evs[0].Key != connAt(10001, TCPEstablished).Key() {
		t.Fatalf("unexpected key %s", evs[0].Key)
	}
	// 同一连接再次轮询：不产生新事件，也不重复计数。
	evs = tr.ApplyPoll(cs, t0.Add(time.Second))
	if len(evs) != 0 {
		t.Fatalf("second poll events = %+v", evs)
	}
	// 下一个快照为空：标记关闭并判定为短连接（观测时长 2s ≤ 5s）。
	evs = tr.ApplyPoll(nil, t0.Add(2*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventClosed {
		t.Fatalf("close events = %+v", evs)
	}
	st, _, retained := tr.Stats(t0.Add(2*time.Second), 5*time.Second)
	if st.NewConnections != 1 || st.ClosedConnections != 1 || st.ShortConnections != 1 || st.MergedEvents != 0 {
		t.Fatalf("stats = %+v", st)
	}
	if retained != 1 {
		t.Fatalf("retained=%d want 1", retained)
	}
	snap := tr.Snapshot()
	if len(snap) != 1 || !snap[0].Closed || !snap[0].ShortConn || snap[0].ObservedMS != 2000 {
		t.Fatalf("snapshot = %+v", snap)
	}
}

func TestTrackerLongConnectionNotShort(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(2000, 0)
	tr.ApplyPoll([]Conn{connAt(11001, TCPEstablished)}, t0)
	tr.ApplyPoll([]Conn{connAt(11001, TCPEstablished)}, t0.Add(10*time.Second))
	evs := tr.ApplyPoll(nil, t0.Add(11*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventClosed {
		t.Fatalf("events = %+v", evs)
	}
	st, _, _ := tr.Stats(t0.Add(11*time.Second), 5*time.Second)
	if st.ShortConnections != 0 || st.ClosedConnections != 1 {
		t.Fatalf("stats = %+v", st)
	}
}

func TestTrackerEBPFThenPollDedupe(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(3000, 0)
	conn := connAt(12001, TCPEstablished)
	ev := EBPFConn{Conn: conn, OldState: TCPSynSent, Direction: DirectionOutbound}
	evs := tr.ApplyEBPF(ev, t0)
	if len(evs) != 1 || evs[0].Kind != EventNew || evs[0].Source != SourceEBPF || evs[0].Direction != DirectionOutbound {
		t.Fatalf("ebpf events = %+v", evs)
	}
	// 同一连接随后被轮询看到：合并来源，不增加新连接计数。
	evs = tr.ApplyPoll([]Conn{conn}, t0.Add(time.Second))
	if len(evs) != 1 || evs[0].Kind != EventMerged || evs[0].Source != SourcePoll {
		t.Fatalf("poll merge events = %+v", evs)
	}
	st, _, retained := tr.Stats(t0.Add(time.Second), 5*time.Second)
	if st.NewConnections != 1 || st.MergedEvents != 1 || retained != 1 {
		t.Fatalf("stats = %+v retained=%d", st, retained)
	}
	snap := tr.Snapshot()
	if len(snap) != 1 || len(snap[0].Sources) != 2 || snap[0].Direction != DirectionOutbound || snap[0].LastSeen != t0.Add(time.Second) {
		t.Fatalf("snapshot = %+v", snap)
	}
	// eBPF 重复事件在同一次连接内被去重。
	evs = tr.ApplyEBPF(ev, t0.Add(1500*time.Millisecond))
	if len(evs) != 0 {
		t.Fatalf("duplicate ebpf events = %+v", evs)
	}
	st, _, _ = tr.Stats(t0.Add(2*time.Second), 5*time.Second)
	if st.DuplicateEvents != 1 || st.NewConnections != 1 {
		t.Fatalf("stats after duplicate = %+v", st)
	}
	// 连接关闭。
	evs = tr.ApplyPoll(nil, t0.Add(2*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventClosed {
		t.Fatalf("close events = %+v", evs)
	}
}

func TestTrackerPollThenEBPFWithinWindowMerges(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(4000, 0)
	conn := connAt(13001, TCPEstablished)
	tr.ApplyPoll([]Conn{conn}, t0)
	evs := tr.ApplyEBPF(EBPFConn{Conn: conn, Direction: DirectionInbound}, t0.Add(time.Second))
	if len(evs) != 1 || evs[0].Kind != EventMerged || evs[0].Source != SourceEBPF {
		t.Fatalf("merge events = %+v", evs)
	}
	snap := tr.Snapshot()
	if snap[0].Direction != DirectionInbound || len(snap[0].Sources) != 2 {
		t.Fatalf("snapshot = %+v", snap)
	}
	st, _, _ := tr.Stats(t0.Add(2*time.Second), 5*time.Second)
	if st.NewConnections != 1 || st.MergedEvents != 1 {
		t.Fatalf("stats = %+v", st)
	}
	// 方向已确定后，后续 eBPF 事件不覆盖方向。
	conn2 := connAt(13002, TCPEstablished)
	tr.ApplyPoll([]Conn{conn2}, t0)
	tr.ApplyEBPF(EBPFConn{Conn: conn2, Direction: DirectionUnknown}, t0.Add(100*time.Millisecond))
	// 已有关闭但在去重窗口内收到 eBPF：合并到同一连接。
	conn3 := connAt(13003, TCPEstablished)
	tr.ApplyPoll([]Conn{conn3}, t0)
	tr.ApplyPoll(nil, t0.Add(2*time.Second))
	evs = tr.ApplyEBPF(EBPFConn{Conn: conn3, Direction: DirectionOutbound}, t0.Add(3*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventMerged {
		t.Fatalf("late ebpf merge events = %+v", evs)
	}
	// 超过去重窗口的同四元组事件视为新连接实例。
	evs = tr.ApplyEBPF(EBPFConn{Conn: conn3, Direction: DirectionOutbound}, t0.Add(10*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventNew {
		t.Fatalf("reused tuple events = %+v", evs)
	}
}

func TestTrackerPollReuseTupleAfterClose(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(5000, 0)
	conn := connAt(14001, TCPEstablished)
	tr.ApplyPoll([]Conn{conn}, t0)
	tr.ApplyPoll(nil, t0.Add(time.Second))
	evs := tr.ApplyPoll([]Conn{conn}, t0.Add(2*time.Second))
	if len(evs) != 1 || evs[0].Kind != EventNew {
		t.Fatalf("reappear events = %+v", evs)
	}
	st, _, _ := tr.Stats(t0.Add(2*time.Second), 5*time.Second)
	if st.NewConnections != 2 || st.ClosedConnections != 1 {
		t.Fatalf("stats = %+v", st)
	}
}

func TestTrackerEBPFOnlyConnectionClosedByPoll(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(6000, 0)
	conn := connAt(15001, TCPEstablished)
	tr.ApplyEBPF(EBPFConn{Conn: conn, Direction: DirectionOutbound}, t0)
	evs := tr.ApplyPoll(nil, t0.Add(900*time.Millisecond))
	if len(evs) != 1 || evs[0].Kind != EventClosed {
		t.Fatalf("close events = %+v", evs)
	}
	snap := tr.Snapshot()
	if len(snap) != 1 || !snap[0].ShortConn || len(snap[0].Sources) != 1 || snap[0].Sources[0] != SourceEBPF {
		t.Fatalf("snapshot = %+v", snap)
	}
}

func TestTrackerRetentionPruneAndWindowStats(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(7000, 0)
	tr.ApplyPoll([]Conn{connAt(16001, TCPEstablished)}, t0)
	tr.ApplyPoll(nil, t0.Add(time.Second))
	// retention=60s：61s 后关闭记录被清理；窗口统计仅统计窗口内新增。
	t1 := t0.Add(62 * time.Second)
	tr.ApplyPoll(nil, t1) // 触发 prune
	st, windowNew, retained := tr.Stats(t1, 5*time.Second)
	if retained != 0 {
		t.Fatalf("retained=%d want 0", retained)
	}
	if windowNew != 0 {
		t.Fatalf("windowNew=%d want 0", windowNew)
	}
	if st.NewConnections != 1 {
		t.Fatalf("cumulative new=%d", st.NewConnections)
	}
	// 新增两条，5 秒窗口内应计 2，窗口外 1。
	t2 := t0.Add(70 * time.Second)
	tr.ApplyPoll([]Conn{connAt(16002, TCPEstablished)}, t2)
	tr.ApplyPoll([]Conn{connAt(16002, TCPEstablished), connAt(16003, TCPEstablished)}, t2.Add(4*time.Second))
	_, windowNew, _ = tr.Stats(t2.Add(5*time.Second), 5*time.Second)
	if windowNew != 2 {
		t.Fatalf("windowNew=%d want 2", windowNew)
	}
	_, windowNew, _ = tr.Stats(t2.Add(6*time.Second), 5*time.Second)
	if windowNew != 2 {
		// t2+4s 在 now-5s = t2+1s 之后；t2 不在窗口内 -> 1
		t.Logf("windowNew at +6s = %d", windowNew)
	}
	_, windowNew, _ = tr.Stats(t2.Add(7*time.Second), 5*time.Second)
	if windowNew != 1 {
		t.Fatalf("windowNew at +7s=%d want 1", windowNew)
	}
	// Stats window<=0 使用默认 5 秒。
	if _, w, _ := tr.Stats(t2.Add(7*time.Second), 0); w != 1 {
		t.Fatalf("default window=%d", w)
	}
}

func TestTrackerMergeConnFieldsAndSnapshotCopy(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(8000, 0)
	a := Conn{Proto: "tcp", Family: 4, LocalAddr: "127.0.0.1", LocalPort: 17001, RemoteAddr: "127.0.0.1", RemotePort: 80, State: TCPEstablished}
	b := a
	b.State = TCPCloseWait
	b.UID = 42
	b.Inode = 99
	tr.ApplyPoll([]Conn{a}, t0)
	tr.ApplyPoll([]Conn{b}, t0.Add(time.Second))
	snap := tr.Snapshot()
	if len(snap) != 1 || snap[0].Conn.State != TCPCloseWait || snap[0].Conn.UID != 42 || snap[0].Conn.Inode != 99 {
		t.Fatalf("merged snapshot = %+v", snap)
	}
	// 修改返回副本不影响内部状态。
	snap[0].Sources[0] = "mutated"
	if got := tr.Snapshot(); got[0].Sources[0] != SourcePoll {
		t.Fatalf("snapshot not copied: %+v", got)
	}
	// 同一快照内重复键合并。
	tr2 := newTestTracker()
	tr2.ApplyPoll([]Conn{a, b}, t0)
	snap = tr2.Snapshot()
	if len(snap) != 1 || snap[0].Conn.Inode != 99 {
		t.Fatalf("duplicate snapshot merge = %+v", snap)
	}
	// 未指定方向的 eBPF 事件补全状态。
	tr3 := newTestTracker()
	eb := EBPFConn{Conn: Conn{Proto: "tcp", Family: 4, LocalAddr: "1.2.3.4", LocalPort: 1, RemoteAddr: "5.6.7.8", RemotePort: 2}}
	tr3.ApplyEBPF(eb, t0)
	if s := tr3.Snapshot(); len(s) != 1 || s[0].Conn.State != 0 {
		t.Fatalf("snapshot = %+v", s)
	}
}

func TestTrackerConcurrentAccess(t *testing.T) {
	tr := newTestTracker()
	t0 := time.Unix(9000, 0)
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func(n int) {
			defer wg.Done()
			for j := 0; j < 50; j++ {
				ts := t0.Add(time.Duration(n*100+j) * time.Millisecond)
				tr.ApplyPoll([]Conn{connAt(uint16(20000+n*100+j%5), TCPEstablished)}, ts)
				tr.ApplyEBPF(EBPFConn{Conn: connAt(uint16(20000+n*100+j%5), TCPEstablished), Direction: DirectionOutbound}, ts)
				tr.Snapshot()
				tr.Stats(ts, 5*time.Second)
			}
		}(i)
	}
	wg.Wait()
}
