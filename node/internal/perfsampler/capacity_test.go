package perfsampler

import (
	"context"
	"fmt"
	"os"
	"testing"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/collectors/metrics"
	"cma/node/internal/collectors/windows"
	"cma/node/internal/executor"
)

// A-05 只测调度容量。模拟连接耗时与指标，使用真实调度循环、白名单和审计路径。
func TestMixedSamplingCapacity(t *testing.T) {
	if os.Getenv("CMA_SAMPLING_CAPACITY") != "1" {
		t.Skip("set CMA_SAMPLING_CAPACITY=1 for three real-time rounds")
	}
	const hosts = 100
	sink, queue := &fakeMetrics{}, &fakeEnqueuer{}
	opts := Options{
		Store: newMemStore(), Opener: &fakeOpener{}, Enqueuer: queue, Metrics: sink,
		DisableStagger: true, Concurrency: 20, Interval: time.Minute,
		SamplerFactory: func(method string) RoundSampler {
			delay := 250 * time.Millisecond
			commands := []string{"cat /proc/stat", "cat /proc/meminfo", "cat /proc/diskstats", "cat /proc/net/dev", "df -PT"}
			if method == "winrm" {
				delay = 650 * time.Millisecond
				commands = []string{windows.CmdPerfSample}
			}
			return &fakeRoundSampler{fn: func(ctx context.Context, runner executor.CommandRunner, now time.Time) (metrics.SamplingRound, error) {
				round := metrics.SamplingRound{CollectedAt: now}
				select {
				case <-ctx.Done():
					return round, ctx.Err()
				case <-time.After(delay):
				}
				for _, command := range commands {
					if _, err := runner.Run(ctx, command, false); err != nil {
						return round, err
					}
				}
				for _, name := range aggregator.StandardMetrics() {
					round.Samples = append(round.Samples, metrics.MetricSample{Metric: name, TS: now.Unix(), Value: 1})
				}
				return round, nil
			}}
		},
	}
	s, err := New(opts)
	if err != nil {
		t.Fatal(err)
	}
	// 所有作业在测量开始时均已进入首个完整分钟，单独测量调度耗时。
	now := time.Now().Truncate(time.Minute)
	for i := 0; i < hosts; i++ {
		id := fmt.Sprintf("load-%03d", i)
		c := startControl(id, 1, now.Unix(), now.Add(time.Hour).Unix())
		c.HostId, c.Target = id, fmt.Sprintf("192.0.2.%d", i+1)
		if i%10 >= 7 {
			c.Method = "winrm"
		}
		s.HandleStart(c, "capacity")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	done := make(chan struct{})
	go func() { defer close(done); s.Run(ctx) }()
	defer func() { cancel(); <-done }()
	start := time.Now()
	ticker := time.NewTicker(100 * time.Millisecond)
	defer ticker.Stop()
	for round := 1; round <= 3; round++ {
		for s.Stats().Succeeded < uint64(round*hosts) {
			select {
			case <-ctx.Done():
				t.Fatalf("timeout: %+v", s.Stats())
			case <-ticker.C:
			}
		}
		elapsed := time.Since(start) - time.Duration(round-1)*time.Minute
		stats, points, audits := s.Stats(), sink.all(), queue.audits()
		t.Logf("round=%d elapsed=%s peak=%d inflight=%d points=%d audits=%d", round, elapsed, stats.MaxInFlight, stats.InFlight, len(points), len(audits))
		if elapsed > time.Minute || stats.MaxInFlight > 20 || stats.InFlight != 0 || stats.Failed != 0 ||
			len(points) != round*hosts*9 || len(audits) != round*(70*5+30) {
			t.Fatalf("capacity mismatch: %+v", stats)
		}
		counts := map[string]int{}
		for _, point := range points {
			counts[point.SamplingID]++
		}
		for i := 0; i < hosts; i++ {
			if counts[fmt.Sprintf("load-%03d", i)] != 9*round {
				t.Fatalf("host %d missing or duplicate samples", i)
			}
		}
	}
}
