package perfsampler

import (
	"context"
	"fmt"
	"testing"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/buffer"
	nodev1 "cma/node/internal/pb/nodev1"
)

type samplingReceiver struct {
	queue *buffer.Queue
	last  uint64
	times []int64
}

func (r *samplingReceiver) Send(seq uint64, message *nodev1.NodeMessage) error {
	if seq != r.last+1 {
		return fmt.Errorf("out of order: %d after %d", seq, r.last)
	}
	for _, point := range message.GetMetricBatch().GetPoints() {
		if point.GetSamplingId() != "offline" || point.GetSource() != "ssh" {
			return fmt.Errorf("lost sampling identity at seq %d", seq)
		}
		r.times = append(r.times, point.GetTs())
	}
	r.last = seq
	_, err := r.queue.Ack(seq)
	return err
}

// A-05 用可控时钟推进 50 分钟，验证真实 SQLite 队列跨重开续传。传输和接收端为测试替身。
func TestSamplingOfflineFiftyMinutes(t *testing.T) {
	start := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	clock := newTestClock(start)
	dir := t.TempDir()
	open := func() *buffer.Queue {
		q, err := buffer.Open(dir, buffer.Options{Now: clock.Now})
		if err != nil {
			t.Fatal(err)
		}
		return q
	}
	queue := open()
	agg := aggregator.New(aggregator.Options{Enqueuer: queue, Now: clock.Now})
	opts := baseOptions(clock)
	opts.Store, opts.Enqueuer, opts.Metrics = newMemStore(), queue, agg
	opts.Opener, opts.SamplerFactory = &fakeOpener{}, successSampler(1)
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	s.HandleStart(startControl("offline", 1, start.Unix(), start.Add(14*24*time.Hour).Unix()), "task")
	for range 50 {
		tickWait(s)
		clock.Advance(time.Minute)
		if _, _, err := agg.FlushExpired(clock.Now()); err != nil {
			t.Fatal(err)
		}
	}
	s.Close()
	if _, _, err := agg.FlushAll(); err != nil {
		t.Fatal(err)
	}
	if err := queue.Close(); err != nil {
		t.Fatal(err)
	}
	receiver := &samplingReceiver{queue: open()}
	defer func() { _ = receiver.queue.Close() }()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	sent, err := receiver.queue.Drain(ctx, receiver)
	if err != nil || len(receiver.times) != 50 {
		t.Fatalf("sent=%d minutes=%d err=%v", sent, len(receiver.times), err)
	}
	for i, ts := range receiver.times {
		if ts != start.Unix()+int64(i)*60 {
			t.Fatalf("minute %d: unexpected timestamp %d", i, ts)
		}
	}
	if again, err := receiver.queue.Drain(ctx, receiver); err != nil || again != 0 {
		t.Fatalf("acknowledged data replayed: count=%d err=%v", again, err)
	}
	t.Logf("ordered frames=%d unique minute buckets=%d replay=0", sent, len(receiver.times))
}
