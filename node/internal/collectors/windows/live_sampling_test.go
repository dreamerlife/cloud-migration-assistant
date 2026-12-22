package windows

import (
	"context"
	"os"
	"testing"
	"time"

	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
)

// TestLiveWindowsMetricSampling 在显式设置 CMA_WINDOWS_SAMPLING_LIVE=1 时，对 4 台真实 Windows
// 主机执行预热 1 轮 + 连续 3 个 60 秒周期采样，验证九项指标、单次 ≤ 15 秒（不进入默认 CI）。
func TestLiveWindowsMetricSampling(t *testing.T) {
	if os.Getenv("CMA_WINDOWS_SAMPLING_LIVE") != "1" {
		t.Skip("set CMA_WINDOWS_SAMPLING_LIVE=1 to verify real Windows sampling")
	}
	hosts := loadLiveWindowsHosts(t)
	required := map[string]bool{
		metrics.MetricCPU: true, metrics.MetricMem: true, metrics.MetricDiskUsed: true,
		metrics.MetricDiskIOPSR: true, metrics.MetricDiskIOPSW: true,
		metrics.MetricDiskBPSR: true, metrics.MetricDiskBPSW: true,
		metrics.MetricNetRX: true, metrics.MetricNetTX: true,
	}
	for _, host := range hosts {
		host := host
		t.Run(host.name, func(t *testing.T) {
			t.Parallel()
			cred := Credential{Type: CredentialWinRMPassword, Username: host.user, Secret: []byte(host.password)}
			collector := New(Options{Credentials: staticProvider{cred: cred}, DialTimeout: 60 * time.Second})
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
			defer cancel()
			req := executor.Request{
				TaskID: "live-sampling-" + host.name, ProjectID: "live", Method: "winrm",
				Target: host.ip + ":" + host.port, CredentialAlias: host.name, Operator: "live-verify",
			}
			session, err := collector.Open(ctx, req)
			if err != nil {
				t.Fatalf("open failed: %v", err)
			}
			defer func() { _ = session.Close() }()
			runner := &guardedRunner{session: session}
			sampler := NewMetricSampler()

			warmup, err := sampler.Sample(ctx, runner, time.Now().UTC())
			if err != nil {
				t.Fatalf("warmup sample failed: %v", err)
			}
			warmupValues := samplesByMetric(warmup)
			if _, ok := warmupValues[metrics.MetricMem]; !ok {
				t.Fatalf("warmup missing mem: samples=%v gaps=%+v", metricSequence(warmup), warmup.Gaps)
			}
			if _, ok := warmupValues[metrics.MetricDiskUsed]; !ok {
				t.Fatalf("warmup missing disk_used: samples=%v gaps=%+v", metricSequence(warmup), warmup.Gaps)
			}
			t.Logf("warmup %s samples=%v gaps=%+v", host.name, warmupValues, warmup.Gaps)

			for cycle := 1; cycle <= 3; cycle++ {
				time.Sleep(60 * time.Second)
				start := time.Now()
				round, err := sampler.Sample(ctx, runner, time.Now().UTC())
				elapsed := time.Since(start)
				if err != nil {
					t.Fatalf("cycle %d failed: %v", cycle, err)
				}
				if elapsed > 15*time.Second {
					t.Errorf("cycle %d took %s, want <= 15s", cycle, elapsed)
				}
				values := samplesByMetric(round)
				for metric := range required {
					if _, ok := values[metric]; !ok {
						t.Errorf("cycle %d missing %s: samples=%v gaps=%+v", cycle, metric, metricSequence(round), round.Gaps)
					}
				}
				if len(round.Gaps) != 0 {
					t.Errorf("cycle %d unexpected gaps: %+v", cycle, round.Gaps)
				}
				t.Logf("PASS %s cycle=%d elapsed=%s samples=%v", host.name, cycle, elapsed, values)
			}
		})
	}
}
