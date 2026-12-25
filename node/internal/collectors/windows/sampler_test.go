package windows

import (
	"context"
	"encoding/json"
	"errors"
	"math"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"cma/node/internal/collectors/metrics"
	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

type perfRound struct {
	Payload json.RawMessage `json:"payload"`
}

type perfFixture struct {
	Version  string             `json:"version"`
	Locale   string             `json:"locale"`
	Rounds   []perfRound        `json:"rounds"`
	Expected map[string]float64 `json:"expected"`
}

func loadPerfFixture(t *testing.T, version string) perfFixture {
	t.Helper()
	data, err := os.ReadFile(filepath.Join("testdata", "perf-"+version+".json"))
	if err != nil {
		t.Fatal(err)
	}
	var file perfFixture
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("parse perf fixture %s: %v", version, err)
	}
	if len(file.Rounds) < 2 {
		t.Fatalf("perf fixture %s requires 2 rounds", version)
	}
	return file
}

func compactPayload(t *testing.T, raw json.RawMessage) string {
	t.Helper()
	data, err := json.Marshal(raw)
	if err != nil {
		t.Fatalf("compact payload: %v", err)
	}
	out := string(data)
	if strings.ContainsAny(out, "\n\r") {
		t.Fatalf("payload must be single-line JSON: %q", out)
	}
	return out
}

func payloadRunner(t *testing.T, raw json.RawMessage) *fixtureRunner {
	t.Helper()
	return &fixtureRunner{commands: map[string]fixtureResult{
		CmdPerfSample: {Stdout: compactPayload(t, raw)},
	}}
}

func payloadMap(t *testing.T, raw json.RawMessage) map[string]json.RawMessage {
	t.Helper()
	var out map[string]json.RawMessage
	if err := json.Unmarshal(raw, &out); err != nil {
		t.Fatalf("decode payload object: %v", err)
	}
	return out
}

func marshalPayloadMap(t *testing.T, payload map[string]json.RawMessage) json.RawMessage {
	t.Helper()
	data, err := json.Marshal(payload)
	if err != nil {
		t.Fatalf("encode payload object: %v", err)
	}
	return data
}

func dropTotalInstance(t *testing.T, raw json.RawMessage) json.RawMessage {
	t.Helper()
	var items []map[string]json.RawMessage
	if err := json.Unmarshal(raw, &items); err != nil {
		t.Fatalf("decode counters: %v", err)
	}
	kept := make([]map[string]json.RawMessage, 0, len(items))
	for _, item := range items {
		var name string
		if err := json.Unmarshal(item["Name"], &name); err != nil {
			t.Fatalf("decode counter name: %v", err)
		}
		if strings.EqualFold(strings.TrimSpace(name), "_Total") {
			continue
		}
		kept = append(kept, item)
	}
	data, err := json.Marshal(kept)
	if err != nil {
		t.Fatalf("encode counters: %v", err)
	}
	return data
}

func samplesByMetric(round SamplingRound) map[string]float64 {
	out := make(map[string]float64, len(round.Samples))
	for _, sample := range round.Samples {
		out[sample.Metric] = sample.Value
	}
	return out
}

func metricSequence(round SamplingRound) []string {
	out := make([]string, 0, len(round.Samples))
	for _, sample := range round.Samples {
		out = append(out, sample.Metric)
	}
	return out
}

func hasSamplingGap(round SamplingRound, item, reasonContains string) bool {
	for _, gap := range round.Gaps {
		if gap.Item == item && strings.Contains(gap.Reason, reasonContains) {
			return true
		}
	}
	return false
}

func assertMetricValue(t *testing.T, got map[string]float64, metric string, want float64) {
	t.Helper()
	value, ok := got[metric]
	if !ok {
		t.Fatalf("missing metric %q in %v", metric, got)
	}
	if math.Abs(value-want) > 1e-6 {
		t.Fatalf("metric %s = %v, want %v", metric, value, want)
	}
}

func TestWhitelistAllowsWindowsSamplingCommand(t *testing.T) {
	if err := whitelist.Check(whitelist.OSWindows, CmdPerfSample, false); err != nil {
		t.Fatalf("sampling command must be whitelisted: %v", err)
	}
	denied := []string{
		CmdPerfSample + " extra",
		CmdPerfSample + "; Remove-Item C:\\x",
		CmdPerfSample + "\nGet-Process",
		"powershell -Command " + CmdPerfSample,
	}
	for _, command := range denied {
		if err := whitelist.Check(whitelist.OSWindows, command, false); !errors.Is(err, whitelist.ErrDenied) {
			t.Fatalf("expected whitelist denial for %q, got %v", command, err)
		}
	}
}

func TestMetricSamplerFourWindowsVersions(t *testing.T) {
	versions := []string{"windows2012r2", "windows2016", "windows2019", "windows2022"}
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	for _, version := range versions {
		t.Run(version, func(t *testing.T) {
			fixture := loadPerfFixture(t, version)
			if fixture.Locale != "zh-CN" {
				t.Fatalf("fixture locale = %q, want zh-CN", fixture.Locale)
			}
			sampler := NewMetricSampler()
			ctx := context.Background()

			runner1 := payloadRunner(t, fixture.Rounds[0].Payload)
			first, err := sampler.Sample(ctx, runner1, t0)
			if err != nil {
				t.Fatalf("first round: %v", err)
			}
			if got := metricSequence(first); len(got) != 2 || got[0] != metrics.MetricMem || got[1] != metrics.MetricDiskUsed {
				t.Fatalf("first round metrics = %v, want [mem disk_used]", got)
			}
			if len(first.Gaps) != 0 {
				t.Fatalf("first round unexpected gaps: %+v", first.Gaps)
			}
			if len(runner1.executed) != 1 || runner1.executed[0] != CmdPerfSample {
				t.Fatalf("first round executed = %v, want single sampling command", runner1.executed)
			}
			firstValues := samplesByMetric(first)
			assertMetricValue(t, firstValues, metrics.MetricMem, fixture.Expected[metrics.MetricMem])
			assertMetricValue(t, firstValues, metrics.MetricDiskUsed, fixture.Expected[metrics.MetricDiskUsed])

			runner2 := payloadRunner(t, fixture.Rounds[1].Payload)
			second, err := sampler.Sample(ctx, runner2, t0.Add(60*time.Second))
			if err != nil {
				t.Fatalf("second round: %v", err)
			}
			wantOrder := []string{
				metrics.MetricMem, metrics.MetricDiskUsed, metrics.MetricCPU,
				metrics.MetricDiskIOPSR, metrics.MetricDiskIOPSW, metrics.MetricDiskBPSR, metrics.MetricDiskBPSW,
				metrics.MetricNetRX, metrics.MetricNetTX,
			}
			gotOrder := metricSequence(second)
			if len(gotOrder) != len(wantOrder) {
				t.Fatalf("second round metrics = %v, want %v", gotOrder, wantOrder)
			}
			for i := range wantOrder {
				if gotOrder[i] != wantOrder[i] {
					t.Fatalf("second round metric order = %v, want %v", gotOrder, wantOrder)
				}
			}
			if len(second.Gaps) != 0 {
				t.Fatalf("second round unexpected gaps: %+v", second.Gaps)
			}
			wantTS := t0.Add(60 * time.Second).Unix()
			for _, sample := range second.Samples {
				if sample.TS != wantTS {
					t.Fatalf("sample %s ts = %d, want %d", sample.Metric, sample.TS, wantTS)
				}
			}
			values := samplesByMetric(second)
			for metric, want := range fixture.Expected {
				assertMetricValue(t, values, metric, want)
			}
		})
	}
}

func TestMetricSamplerWindowsCounterResetRebuildsBaseline(t *testing.T) {
	fixture := loadPerfFixture(t, "windows2019")
	sampler := NewMetricSampler()
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	if _, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[0].Payload), t0); err != nil {
		t.Fatalf("round1: %v", err)
	}
	if _, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[1].Payload), t0.Add(60*time.Second)); err != nil {
		t.Fatalf("round2: %v", err)
	}

	reset, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[0].Payload), t0.Add(120*time.Second))
	if err != nil {
		t.Fatalf("reset round: %v", err)
	}
	if got := metricSequence(reset); len(got) != 2 || got[0] != metrics.MetricMem || got[1] != metrics.MetricDiskUsed {
		t.Fatalf("reset round metrics = %v, want [mem disk_used]", got)
	}
	for _, item := range []string{"cpu", "disk_io", "net"} {
		if !hasSamplingGap(reset, item, "counter reset") {
			t.Fatalf("reset round missing %s counter reset gap: %+v", item, reset.Gaps)
		}
	}

	recovered, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[1].Payload), t0.Add(180*time.Second))
	if err != nil {
		t.Fatalf("recovery round: %v", err)
	}
	if len(recovered.Samples) != 9 || len(recovered.Gaps) != 0 {
		t.Fatalf("recovery round samples=%d gaps=%+v, want 9 samples no gaps", len(recovered.Samples), recovered.Gaps)
	}
	values := samplesByMetric(recovered)
	for metric, want := range fixture.Expected {
		assertMetricValue(t, values, metric, want)
	}
}

func TestMetricSamplerWindowsMissingCounters(t *testing.T) {
	fixture := loadPerfFixture(t, "windows2012r2")
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	t.Run("missing disk and net sections", func(t *testing.T) {
		sampler := NewMetricSampler()
		if _, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[0].Payload), t0); err != nil {
			t.Fatalf("round1: %v", err)
		}
		payload := payloadMap(t, fixture.Rounds[1].Payload)
		delete(payload, "disk")
		delete(payload, "net")
		round, err := sampler.Sample(ctx, payloadRunner(t, marshalPayloadMap(t, payload)), t0.Add(60*time.Second))
		if err != nil {
			t.Fatalf("missing round: %v", err)
		}
		if !hasSamplingGap(round, "disk_io", "missing disk counters") {
			t.Fatalf("expected disk_io missing gap, got %+v", round.Gaps)
		}
		if !hasSamplingGap(round, "net", "missing network counters") {
			t.Fatalf("expected net missing gap, got %+v", round.Gaps)
		}
		if got := metricSequence(round); len(got) != 3 {
			t.Fatalf("missing round metrics = %v, want [mem disk_used cpu]", got)
		}
	})

	t.Run("missing instantaneous counters", func(t *testing.T) {
		sampler := NewMetricSampler()
		payload := payloadMap(t, fixture.Rounds[0].Payload)
		delete(payload, "mem")
		delete(payload, "volumes")
		delete(payload, "cpu")
		round, err := sampler.Sample(ctx, payloadRunner(t, marshalPayloadMap(t, payload)), t0)
		if err != nil {
			t.Fatalf("missing instantaneous round: %v", err)
		}
		if len(round.Samples) != 0 {
			t.Fatalf("missing instantaneous round samples = %v, want none", metricSequence(round))
		}
		for _, item := range []string{"mem", "disk_used", "cpu"} {
			if !hasSamplingGap(round, item, "missing") && !hasSamplingGap(round, item, "incomplete") {
				t.Fatalf("expected %s gap, got %+v", item, round.Gaps)
			}
		}
	})

	t.Run("fallback without _Total instances", func(t *testing.T) {
		payload1 := payloadMap(t, fixture.Rounds[0].Payload)
		payload2 := payloadMap(t, fixture.Rounds[1].Payload)
		for _, payload := range []map[string]json.RawMessage{payload1, payload2} {
			payload["cpu"] = dropTotalInstance(t, payload["cpu"])
			payload["disk"] = dropTotalInstance(t, payload["disk"])
		}
		sampler := NewMetricSampler()
		if _, err := sampler.Sample(ctx, payloadRunner(t, marshalPayloadMap(t, payload1)), t0); err != nil {
			t.Fatalf("fallback round1: %v", err)
		}
		round, err := sampler.Sample(ctx, payloadRunner(t, marshalPayloadMap(t, payload2)), t0.Add(60*time.Second))
		if err != nil {
			t.Fatalf("fallback round2: %v", err)
		}
		if len(round.Gaps) != 0 {
			t.Fatalf("fallback round unexpected gaps: %+v", round.Gaps)
		}
		values := samplesByMetric(round)
		for metric, want := range fixture.Expected {
			assertMetricValue(t, values, metric, want)
		}
	})
}

func TestMetricSamplerWindowsNonPositiveElapsed(t *testing.T) {
	fixture := loadPerfFixture(t, "windows2012r2")
	sampler := NewMetricSampler()
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	if _, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[0].Payload), t0); err != nil {
		t.Fatalf("round1: %v", err)
	}
	sameTime, err := sampler.Sample(ctx, payloadRunner(t, fixture.Rounds[1].Payload), t0)
	if err != nil {
		t.Fatalf("same time round: %v", err)
	}
	if got := metricSequence(sameTime); len(got) != 2 {
		t.Fatalf("same time round metrics = %v, want [mem disk_used]", got)
	}
	for _, item := range []string{"cpu", "disk_io", "net"} {
		if !hasSamplingGap(sameTime, item, "non-positive sample interval") {
			t.Fatalf("missing %s non-positive interval gap: %+v", item, sameTime.Gaps)
		}
	}
}

type errorRunner struct {
	result executor.CommandResult
	err    error
}

func (r errorRunner) Run(context.Context, string, bool) (executor.CommandResult, error) {
	return r.result, r.err
}

func TestMetricSamplerWindowsCommandErrors(t *testing.T) {
	sampler := NewMetricSampler()
	ctx := context.Background()
	if _, err := sampler.Sample(ctx, nil, time.Unix(1000, 0)); err == nil {
		t.Fatal("expected error for nil runner")
	}
	boom := errors.New("winrm session broken")
	if _, err := sampler.Sample(ctx, errorRunner{err: boom}, time.Unix(1000, 0)); !errors.Is(err, boom) {
		t.Fatalf("expected runner error, got %v", err)
	}
	cancelled, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := sampler.Sample(cancelled, errorRunner{err: boom}, time.Unix(1000, 0)); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context.Canceled, got %v", err)
	}
	if _, err := sampler.Sample(ctx, errorRunner{result: executor.CommandResult{ExitCode: 1}}, time.Unix(1000, 0)); err == nil ||
		!strings.Contains(err.Error(), "exit 1") {
		t.Fatalf("expected exit code error, got %v", err)
	}
	if _, err := sampler.Sample(ctx, errorRunner{}, time.Unix(1000, 0)); err == nil ||
		!strings.Contains(err.Error(), "empty sampling output") {
		t.Fatalf("expected empty output error, got %v", err)
	}
	if _, err := sampler.Sample(ctx, errorRunner{result: executor.CommandResult{Stdout: []byte("{not-json")}}, time.Unix(1000, 0)); err == nil ||
		!strings.Contains(err.Error(), "decode sampling payload") {
		t.Fatalf("expected decode error, got %v", err)
	}
}
