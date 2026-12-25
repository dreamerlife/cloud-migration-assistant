package linux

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
	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/whitelist"
)

func TestOverlayRootUsageDoesNotChangeInventory(t *testing.T) {
	output := "overlay overlay 1000 425 575 43% /\noverlay overlay 200 120 80 60% /other\n"
	if got, ok := rootDiskUsage(output); !ok || got != 42.5 {
		t.Fatalf("root usage=%v ok=%v", got, ok)
	}
	if len(parseDF(output)) != 0 {
		t.Fatal("overlay must remain excluded from disk inventory")
	}
}

type perfRound struct {
	Commands map[string]fixtureResult `json:"commands"`
}

type perfFixture struct {
	Distro   string             `json:"distro"`
	Rounds   []perfRound        `json:"rounds"`
	Expected map[string]float64 `json:"expected"`
}

func loadPerfFixture(t *testing.T, distro string) perfFixture {
	t.Helper()
	data, err := os.ReadFile(filepath.Join("testdata", "perf-"+distro+".json"))
	if err != nil {
		t.Fatal(err)
	}
	var file perfFixture
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("parse perf fixture %s: %v", distro, err)
	}
	if len(file.Rounds) < 2 {
		t.Fatalf("perf fixture %s requires 2 rounds", distro)
	}
	return file
}

func cloneCommands(src map[string]fixtureResult) map[string]fixtureResult {
	out := make(map[string]fixtureResult, len(src))
	for key, value := range src {
		out[key] = value
	}
	return out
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

func TestMetricSamplerFourDistros(t *testing.T) {
	distros := []string{"centos7", "rhel8", "ubuntu2204", "openeuler2203"}
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	for _, distro := range distros {
		t.Run(distro, func(t *testing.T) {
			fixture := loadPerfFixture(t, distro)
			sampler := NewMetricSampler()
			ctx := context.Background()

			runner1 := &fixtureRunner{commands: fixture.Rounds[0].Commands}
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
			firstValues := samplesByMetric(first)
			assertMetricValue(t, firstValues, metrics.MetricMem, fixture.Expected[metrics.MetricMem])
			assertMetricValue(t, firstValues, metrics.MetricDiskUsed, fixture.Expected[metrics.MetricDiskUsed])
			if len(runner1.executed) != 5 {
				t.Fatalf("first round executed %d commands, want 5: %v", len(runner1.executed), runner1.executed)
			}

			runner2 := &fixtureRunner{commands: fixture.Rounds[1].Commands}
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

func TestMetricSamplerCounterResetRebuildsBaseline(t *testing.T) {
	fixture := loadPerfFixture(t, "centos7")
	sampler := NewMetricSampler()
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	if _, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[0].Commands}, t0); err != nil {
		t.Fatalf("round1: %v", err)
	}
	if _, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0.Add(60*time.Second)); err != nil {
		t.Fatalf("round2: %v", err)
	}

	// 计数器回退（例如目标主机重启）：跳过本轮差分值并重建基线。
	reset, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[0].Commands}, t0.Add(120*time.Second))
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

	recovered, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0.Add(180*time.Second))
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

func TestMetricSamplerMissingItemsAndRecovery(t *testing.T) {
	fixture := loadPerfFixture(t, "centos7")
	sampler := NewMetricSampler()
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	if _, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[0].Commands}, t0); err != nil {
		t.Fatalf("round1: %v", err)
	}

	missingDisk := cloneCommands(fixture.Rounds[1].Commands)
	delete(missingDisk, CommandProcDiskstats)
	second, err := sampler.Sample(ctx, &fixtureRunner{commands: missingDisk}, t0.Add(60*time.Second))
	if err != nil {
		t.Fatalf("missing disk round: %v", err)
	}
	if !hasSamplingGap(second, "disk_io", "cat /proc/diskstats failed (exit 127)") {
		t.Fatalf("expected disk_io missing gap, got %+v", second.Gaps)
	}
	for _, metric := range []string{
		metrics.MetricDiskIOPSR, metrics.MetricDiskIOPSW, metrics.MetricDiskBPSR, metrics.MetricDiskBPSW,
	} {
		if _, ok := samplesByMetric(second)[metric]; ok {
			t.Fatalf("missing disk round must not fabricate %s: %+v", metric, second.Samples)
		}
	}
	if len(second.Samples) != 5 {
		t.Fatalf("missing disk round samples = %v, want 5", metricSequence(second))
	}

	// 缺失一轮后保留上次有效基线，下一轮按实际 120 秒间隔计算磁盘速率。
	third, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0.Add(120*time.Second))
	if err != nil {
		t.Fatalf("recovery round: %v", err)
	}
	if len(third.Gaps) != 0 {
		t.Fatalf("recovery round unexpected gaps: %+v", third.Gaps)
	}
	thirdValues := samplesByMetric(third)
	assertMetricValue(t, thirdValues, metrics.MetricDiskIOPSR, 0.5)
	assertMetricValue(t, thirdValues, metrics.MetricDiskIOPSW, 0.25)
	assertMetricValue(t, thirdValues, metrics.MetricDiskBPSR, 5120.0)
	assertMetricValue(t, thirdValues, metrics.MetricDiskBPSW, 2560.0)
	assertMetricValue(t, thirdValues, metrics.MetricCPU, 0.0)
	assertMetricValue(t, thirdValues, metrics.MetricNetRX, 0.0)
}

func TestMetricSamplerInvalidOutputAndMissingRoot(t *testing.T) {
	fixture := loadPerfFixture(t, "centos7")
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	commands := cloneCommands(fixture.Rounds[0].Commands)
	commands[CommandProcMeminfo] = fixtureResult{Stdout: "garbage without memtotal\n"}
	commands[CommandDfPT] = fixtureResult{Stdout: "Filesystem Type 1024-blocks Used Available Capacity Mounted on\n" +
		"/dev/sda1 xfs 1038336 180224 858112 18% /boot\n"}
	sampler := NewMetricSampler()
	round, err := sampler.Sample(ctx, &fixtureRunner{commands: commands}, t0)
	if err != nil {
		t.Fatalf("invalid round: %v", err)
	}
	if len(round.Samples) != 0 {
		t.Fatalf("invalid round samples = %v, want none", metricSequence(round))
	}
	if !hasSamplingGap(round, "mem", "invalid /proc/meminfo output") {
		t.Fatalf("expected mem parse gap, got %+v", round.Gaps)
	}
	if !hasSamplingGap(round, "disk_used", "root mountpoint not found") {
		t.Fatalf("expected disk_used gap, got %+v", round.Gaps)
	}

	// 下一轮恢复有效输出：mem / disk_used 立即恢复，其他有效组件的基线未受无效输出影响。
	recovered, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0.Add(60*time.Second))
	if err != nil {
		t.Fatalf("recovery round: %v", err)
	}
	if len(recovered.Gaps) != 0 {
		t.Fatalf("recovery round unexpected gaps: %+v", recovered.Gaps)
	}
	values := samplesByMetric(recovered)
	for metric, want := range fixture.Expected {
		assertMetricValue(t, values, metric, want)
	}
}

func TestMetricSamplerNonPositiveElapsed(t *testing.T) {
	fixture := loadPerfFixture(t, "centos7")
	sampler := NewMetricSampler()
	ctx := context.Background()
	t0 := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)

	if _, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[0].Commands}, t0); err != nil {
		t.Fatalf("round1: %v", err)
	}
	sameTime, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0)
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

	next, err := sampler.Sample(ctx, &fixtureRunner{commands: fixture.Rounds[1].Commands}, t0.Add(60*time.Second))
	if err != nil {
		t.Fatalf("next round: %v", err)
	}
	if len(next.Samples) != 9 || len(next.Gaps) != 0 {
		t.Fatalf("next round samples=%d gaps=%+v, want 9 samples no gaps", len(next.Samples), next.Gaps)
	}
	for _, sample := range next.Samples {
		if math.IsNaN(sample.Value) || math.IsInf(sample.Value, 0) || sample.Value < 0 {
			t.Fatalf("invalid sample value: %+v", sample)
		}
	}
}

type errorRunner struct {
	err error
}

func (r errorRunner) Run(context.Context, string, bool) (executor.CommandResult, error) {
	return executor.CommandResult{}, r.err
}

func TestMetricSamplerRunnerError(t *testing.T) {
	sampler := NewMetricSampler()
	ctx := context.Background()
	boom := errors.New("session broken")
	if _, err := sampler.Sample(ctx, errorRunner{err: boom}, time.Unix(1000, 0)); !errors.Is(err, boom) {
		t.Fatalf("expected runner error, got %v", err)
	}
	if _, err := sampler.Sample(ctx, nil, time.Unix(1000, 0)); err == nil {
		t.Fatal("expected error for nil runner")
	}
	cancelled, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := sampler.Sample(cancelled, errorRunner{err: boom}, time.Unix(1000, 0)); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context.Canceled, got %v", err)
	}
}

// auditRunner 模拟 executor 的受控命令执行：白名单精确校验 + 审计条目（含任务与采样标识）。
type auditRunner struct {
	session    executor.Session
	host       string
	operator   string
	taskID     string
	samplingID string
	now        time.Time
	entries    []*nodev1.AuditEntry
}

func (r *auditRunner) Run(ctx context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check("linux", command, sudo); err != nil {
		r.entries = append(r.entries, &nodev1.AuditEntry{
			Host: r.host, Command: command, Operator: r.operator, Ts: r.now.Unix(),
			Result: executor.AuditResultDenied, TaskId: r.taskID, SamplingId: r.samplingID,
		})
		return executor.CommandResult{}, err
	}
	result, err := r.session.Exec(ctx, command, sudo)
	status := executor.AuditResultOK
	switch {
	case err != nil && errors.Is(ctx.Err(), context.DeadlineExceeded):
		status = executor.AuditResultTimeout
	case err != nil || result.ExitCode != 0:
		status = executor.AuditResultError
	}
	r.entries = append(r.entries, &nodev1.AuditEntry{
		Host: r.host, Command: command, Operator: r.operator, Ts: r.now.Unix(),
		Result: status, TaskId: r.taskID, SamplingId: r.samplingID,
	})
	return result, err
}

func TestMetricSamplerThroughTwoLevelJumpHostsWithAudit(t *testing.T) {
	fixture := loadPerfFixture(t, "centos7")
	target := startTestSSHServer(t, "target-user", "target-secret", fixture.Rounds[0].Commands)
	jump2 := startTestSSHServer(t, "jump2-user", "jump2-secret", nil)
	jump1 := startTestSSHServer(t, "jump1-user", "jump1-secret", nil)
	knownHosts := writeKnownHosts(t, jump1, jump2, target)

	provider := &mapCredentials{creds: map[string]Credential{
		"jump1-cred":  {Type: CredentialSSHPassword, Username: "jump1-user", Secret: []byte("jump1-secret")},
		"jump2-cred":  {Type: CredentialSSHPassword, Username: "jump2-user", Secret: []byte("jump2-secret")},
		"target-cred": {Type: CredentialSSHPassword, Username: "target-user", Secret: []byte("target-secret")},
	}}
	fixed := time.Date(2026, 12, 22, 4, 0, 0, 0, time.UTC)
	collector := New(Options{
		Credentials: provider, KnownHostsPath: knownHosts,
		Now: func() time.Time { return fixed },
	})
	req := executor.Request{
		TaskID: "task-1", ProjectID: "project-1", Method: "ssh", Target: target.addr(),
		CredentialAlias: "target-cred",
		JumpHosts: []executor.JumpHost{
			{Address: jump1.addr(), CredentialAlias: "jump1-cred"},
			{Address: jump2.addr(), CredentialAlias: "jump2-cred"},
		},
	}
	ctx := context.Background()
	session, err := collector.Open(ctx, req)
	if err != nil {
		t.Fatalf("open through two jumps failed: %v", err)
	}
	runner := &auditRunner{
		session: session, host: target.addr(), operator: "user-1",
		taskID: "task-1", samplingID: "sampling-1", now: fixed,
	}
	sampler := NewMetricSampler()
	start := time.Now()
	round, err := sampler.Sample(ctx, runner, fixed)
	if err != nil {
		t.Fatalf("sample through two jumps failed: %v", err)
	}
	if elapsed := time.Since(start); elapsed > 10*time.Second {
		t.Fatalf("single sampling round took %s, want <= 10s", elapsed)
	}
	if len(round.Gaps) != 0 {
		t.Fatalf("unexpected gaps: %+v", round.Gaps)
	}
	if got := metricSequence(round); len(got) != 2 || got[0] != metrics.MetricMem || got[1] != metrics.MetricDiskUsed {
		t.Fatalf("first round metrics = %v, want [mem disk_used]", got)
	}
	if jump1.forwardCount.Load() < 1 || jump2.forwardCount.Load() < 1 {
		t.Fatalf("expected forwarding through both jumps: jump1=%d jump2=%d",
			jump1.forwardCount.Load(), jump2.forwardCount.Load())
	}
	wantCommands := map[string]bool{
		CommandProcMeminfo: true, CommandDfPT: true, CommandProcStat: true,
		CommandProcDiskstats: true, CommandProcNetDev: true,
	}
	if len(runner.entries) != len(wantCommands) {
		t.Fatalf("audit entries = %d, want %d: %+v", len(runner.entries), len(wantCommands), runner.entries)
	}
	seen := map[string]bool{}
	for _, entry := range runner.entries {
		if !wantCommands[entry.GetCommand()] {
			t.Fatalf("unexpected audited command: %+v", entry)
		}
		if entry.GetHost() != target.addr() || entry.GetOperator() != "user-1" ||
			entry.GetTaskId() != "task-1" || entry.GetSamplingId() != "sampling-1" ||
			entry.GetResult() != executor.AuditResultOK || entry.GetTs() != fixed.Unix() {
			t.Fatalf("unexpected audit entry: %+v", entry)
		}
		seen[entry.GetCommand()] = true
	}
	for command := range wantCommands {
		if !seen[command] {
			t.Fatalf("command %q was not audited: %+v", command, runner.entries)
		}
	}
	if err := session.Close(); err != nil {
		t.Fatalf("close session: %v", err)
	}
	waitFor(t, func() bool {
		return jump1.activeConns.Load() == 0 && jump2.activeConns.Load() == 0 && target.activeConns.Load() == 0
	}, "connections should be closed after session close")
}
