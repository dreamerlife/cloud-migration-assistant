package agent

import (
	"context"
	"errors"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/test/bufconn"
)

type mockAgentServer struct {
	nodev1.UnimplementedAgentServiceServer
	received       []*nodev1.AgentReport
	action         string
	controlID      string
	instanceID     string
	expiresAt      int64
	ackErr         error
	reject         bool
	resultFailures int
	resultAttempts int
	resultTimeout  bool
	onResult       func()
}

func (m *mockAgentServer) Report(stream nodev1.AgentService_ReportServer) error {
	hasResult := false
	var resultReport *nodev1.AgentReport
	for {
		rep, err := stream.Recv()
		if err != nil {
			break
		}
		if rep.GetControlResult() != nil {
			hasResult = true
			resultReport = rep
			continue
		}
		m.received = append(m.received, rep)
	}
	if m.ackErr != nil {
		return m.ackErr
	}
	if hasResult {
		m.resultAttempts++
		if m.resultAttempts <= m.resultFailures {
			if m.resultTimeout {
				select {
				case <-stream.Context().Done():
					return stream.Context().Err()
				case <-time.After(2 * time.Second):
					return errors.New("control result timeout simulation")
				}
			}
			return errors.New("transient control result failure")
		}
		if m.onResult != nil {
			m.onResult()
		}
		if resultReport != nil {
			m.received = append(m.received, resultReport)
		}
	}
	ack := &nodev1.AgentAck{Ok: !m.reject}
	// 执行结果回传流不再携带控制指令，避免同一指令递归下发。
	if !hasResult {
		ack.ControlAction = m.action
		ack.ControlId = m.controlID
		ack.InstanceId = m.instanceID
		ack.ExpiresAt = m.expiresAt
	}
	return stream.SendAndClose(ack)
}

func (m *mockAgentServer) controlResults() []*nodev1.AgentControlResult {
	var out []*nodev1.AgentControlResult
	for _, rep := range m.received {
		if cr := rep.GetControlResult(); cr != nil {
			out = append(out, cr)
		}
	}
	return out
}

func TestReporterFlushOnceAndControl(t *testing.T) {
	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	mock := &mockAgentServer{action: ControlActionStop}
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()

	stopped := false
	ctrl := &ControlHandler{
		OnStop: func() { stopped = true },
	}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", MaxQueue: 10}, ctrl)
	r.dialFn = func(ctx context.Context) (*grpc.ClientConn, error) {
		return grpc.NewClient("passthrough:///bufnet",
			grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }),
			grpc.WithTransportCredentials(insecure.NewCredentials()),
		)
	}

	r.Enqueue(&nodev1.AgentReport{
		HostIp:  "10.0.0.10",
		Metrics: ToProtoMetrics("10.0.0.10", []MetricSample{{Metric: MetricCPU, TS: 100, Value: 12.5}}),
	})
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux", Arch: "amd64", Mode: ModePoll, Fallback: true}); err != nil {
		t.Fatalf("FlushOnce: %v", err)
	}
	// 首次流：能力 + 指标（2 条）；控制指令执行结果经独立短流回传（第 3 条）。
	if len(mock.received) != 3 {
		t.Fatalf("received = %d, want 3 (capabilities + metrics + control result)", len(mock.received))
	}
	if mock.received[0].Capabilities == nil || !mock.received[0].Capabilities.Fallback {
		t.Fatalf("first report must carry capabilities with fallback=true")
	}
	if !stopped {
		t.Fatalf("expected ControlActionStop to trigger OnStop")
	}
	results := mock.controlResults()
	if len(results) != 1 || results[0].GetAction() != ControlActionStop || !results[0].GetOk() {
		t.Fatalf("control result not reported: %+v", results)
	}
	if r.Sent() != 2 {
		t.Fatalf("sent = %d, want 2", r.Sent())
	}
}

func TestReporterFailedFlushKeepsQueueAndCapabilities(t *testing.T) {
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", MaxQueue: 4}, nil)
	r.dialFn = func(context.Context) (*grpc.ClientConn, error) {
		return nil, errors.New("collector offline")
	}
	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10"})
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux", Mode: ModePoll, Fallback: true}); err == nil {
		t.Fatal("expected flush error when dial fails")
	}
	if r.QueueLen() != 1 || r.Sent() != 0 {
		t.Fatalf("queue=%d sent=%d, want 1/0", r.QueueLen(), r.Sent())
	}

	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	mock := &mockAgentServer{}
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()
	r.dialFn = func(context.Context) (*grpc.ClientConn, error) {
		return grpc.NewClient("passthrough:///bufnet",
			grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }),
			grpc.WithTransportCredentials(insecure.NewCredentials()),
		)
	}
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux", Mode: ModePoll, Fallback: true}); err != nil {
		t.Fatalf("FlushOnce retry: %v", err)
	}
	if len(mock.received) != 2 || r.Sent() != 2 || r.QueueLen() != 0 {
		t.Fatalf("received=%d sent=%d queue=%d, want 2/2/0", len(mock.received), r.Sent(), r.QueueLen())
	}
	// 能力只随首次成功上报发送一次。
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux", Mode: ModePoll, Fallback: true}); err != nil {
		t.Fatalf("second FlushOnce: %v", err)
	}
	if len(mock.received) != 2 || r.Sent() != 2 {
		t.Fatalf("capabilities resent: received=%d sent=%d", len(mock.received), r.Sent())
	}
}

func TestReporterAckFailureRequeuesAllUnconfirmedReportsInOrder(t *testing.T) {
	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	mock := &mockAgentServer{ackErr: errors.New("ack lost")}
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()

	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", MaxQueue: 10}, nil)
	r.dialFn = func(ctx context.Context) (*grpc.ClientConn, error) {
		return grpc.NewClient("passthrough:///bufnet",
			grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }),
			grpc.WithTransportCredentials(insecure.NewCredentials()),
		)
	}
	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: 101})
	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: 102})
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux"}); err == nil {
		t.Fatal("expected ack failure")
	}
	if r.QueueLen() != 2 || r.Sent() != 0 {
		t.Fatalf("queue=%d sent=%d, want 2/0 after ack failure", r.QueueLen(), r.Sent())
	}

	// 失败重试期间新采样继续入队，重试应保持旧批次在前、新批次在后。
	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: 103})
	mock.ackErr = nil
	mock.reject = true
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err == nil || r.Sent() != 0 || r.QueueLen() != 3 {
		t.Fatal("negative ack counted as online")
	}
	mock.reject = false
	mock.received = nil
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux"}); err != nil {
		t.Fatalf("retry FlushOnce: %v", err)
	}
	if r.QueueLen() != 0 || r.Sent() != 4 {
		t.Fatalf("queue=%d sent=%d, want 0/4 (capabilities + 3 reports)", r.QueueLen(), r.Sent())
	}
	// 首个 received 为 capabilities 上报，其后按原时间顺序为 101/102/103。
	if len(mock.received) != 4 {
		t.Fatalf("received=%d, want 4", len(mock.received))
	}
	for i, want := range []int64{101, 102, 103} {
		if got := mock.received[i+1].GetCollectedAt(); got != want {
			t.Fatalf("report[%d] collected_at=%d, want %d", i+1, got, want)
		}
	}
}

func TestReporterUninstallControlAction(t *testing.T) {
	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	mock := &mockAgentServer{action: ControlActionUninstall}
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()

	dir := agentTestDir(t)
	workDir := filepath.Join(dir, "work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(workDir, ".cma-agent"), []byte("work"), 0600); err != nil {
		t.Fatal(err)
	}
	stopped := false
	ctrl := &ControlHandler{
		WorkDir: workDir,
		OnStop:  func() { stopped = true },
	}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10"}, ctrl)
	r.dialFn = newBufconnDialer(lis)
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "linux"}); err != nil {
		t.Fatalf("FlushOnce: %v", err)
	}
	if !stopped {
		t.Fatal("expected uninstall to stop agent")
	}
	if _, err := os.Stat(workDir); !os.IsNotExist(err) {
		t.Fatalf("workDir still exists after uninstall")
	}
}

func newBufconnDialer(lis *bufconn.Listener) func(context.Context) (*grpc.ClientConn, error) {
	return func(context.Context) (*grpc.ClientConn, error) {
		return grpc.NewClient("passthrough:///bufnet",
			grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }),
			grpc.WithTransportCredentials(insecure.NewCredentials()),
		)
	}
}

func startMockAgentServer(t *testing.T, mock *mockAgentServer) *bufconn.Listener {
	t.Helper()
	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	t.Cleanup(srv.Stop)
	return lis
}

// 控制指令实例隔离与有效期：发给其他安装实例或已过期的指令不得执行，并回传明确失败原因。
func TestReporterControlInstanceIsolationAndExpiry(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	mock := &mockAgentServer{action: ControlActionStop, controlID: "ctl-other", instanceID: "inst-other",
		expiresAt: now.Add(time.Minute).Unix()}
	lis := startMockAgentServer(t, mock)
	stopped := 0
	ctrl := &ControlHandler{OnStop: func() { stopped++ }}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", InstanceID: "inst-mine", Now: func() time.Time { return now }}, ctrl)
	r.dialFn = newBufconnDialer(lis)

	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: 1})
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err != nil {
		t.Fatalf("FlushOnce for other instance: %v", err)
	}
	if stopped != 0 || len(mock.controlResults()) != 0 {
		t.Fatalf("control for other instance executed: stopped=%d results=%d", stopped, len(mock.controlResults()))
	}
	for _, rep := range mock.received {
		if rep.GetHostIp() != "" && rep.GetInstanceId() != "inst-mine" {
			t.Fatalf("report not stamped with instance id: %+v", rep)
		}
	}

	// 绑定本实例但已过期：不执行，回传失败结果（不停止 Agent）。
	mock.instanceID = "inst-mine"
	mock.expiresAt = now.Add(-time.Minute).Unix()
	r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: 2})
	if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err != nil {
		t.Fatalf("FlushOnce expired: %v", err)
	}
	if stopped != 0 {
		t.Fatal("expired control must not stop agent")
	}
	results := mock.controlResults()
	if len(results) != 1 || results[0].GetOk() || !strings.Contains(results[0].GetError(), "过期") {
		t.Fatalf("expired control result = %+v", results)
	}
}

// 同一 control_id 重复下发只执行一次；执行失败时回传产品级原因并保持 Agent 运行，不反复重试。
func TestReporterControlDeduplicateAndReportFailure(t *testing.T) {
	dir := agentTestDir(t)
	unowned := filepath.Join(dir, "not-agent")
	if err := os.MkdirAll(unowned, 0o755); err != nil {
		t.Fatal(err)
	}
	mock := &mockAgentServer{action: ControlActionUninstall, controlID: "ctl-fail", instanceID: "inst-mine",
		expiresAt: time.Now().Add(time.Minute).Unix()}
	lis := startMockAgentServer(t, mock)
	stopped := 0
	ctrl := &ControlHandler{ConfigDir: unowned, OnStop: func() { stopped++ }}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", InstanceID: "inst-mine"}, ctrl)
	r.dialFn = newBufconnDialer(lis)

	for i := 0; i < 2; i++ {
		r.Enqueue(&nodev1.AgentReport{HostIp: "10.0.0.10", CollectedAt: int64(i + 1)})
		if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err != nil {
			t.Fatalf("FlushOnce #%d: %v", i+1, err)
		}
	}
	if stopped != 0 {
		t.Fatal("failed control must not stop agent")
	}
	results := mock.controlResults()
	if len(results) != 1 {
		t.Fatalf("duplicate control executed %d times, want 1", len(results))
	}
	if results[0].GetOk() || results[0].GetError() != "Agent 目录归属校验未通过" || results[0].GetControlId() != "ctl-fail" {
		t.Fatalf("unexpected failure result: %+v", results[0])
	}
	if err := checkAgentDir(unowned, "config"); err == nil {
		t.Fatal("control mutated unowned directory")
	}
}

// 控制回执瞬时失败或超时后短退避重试，最终成功回传并继续停止流程。
func TestControlResultRetriesTransientFailureAndTimeout(t *testing.T) {
	for _, tc := range []struct {
		name     string
		timeout  bool
		failures int
	}{
		{name: "transient ack failure", failures: 2},
		{name: "timeout then success", timeout: true, failures: 1},
	} {
		t.Run(tc.name, func(t *testing.T) {
			mock := &mockAgentServer{action: ControlActionUninstall, controlID: "ctl-retry",
				resultFailures: tc.failures, resultTimeout: tc.timeout}
			lis := startMockAgentServer(t, mock)
			stopped := false
			r := NewReporter(ReporterConfig{
				HostIP:                  "10.0.0.10",
				MaxQueue:                4,
				ControlResultAttempts:   3,
				ControlResultRetryDelay: time.Millisecond,
				ControlResultTimeout:    80 * time.Millisecond,
			}, &ControlHandler{OnStop: func() { stopped = true }})
			r.dialFn = newBufconnDialer(lis)

			if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err != nil {
				t.Fatalf("FlushOnce: %v", err)
			}
			if attempts := mock.resultAttempts; attempts != tc.failures+1 {
				t.Fatalf("result attempts = %d, want %d", attempts, tc.failures+1)
			}
			results := mock.controlResults()
			if len(results) != 1 || !results[0].GetOk() || results[0].GetControlId() != "ctl-retry" {
				t.Fatalf("control result not delivered: %+v", results)
			}
			if !stopped {
				t.Fatal("successful uninstall should stop agent")
			}
		})
	}
}

// 卸载顺序：先回传执行结果，再启动延迟清理，最后停止进程。
func TestUninstallSendsResultBeforeDeferredCleanupAndStop(t *testing.T) {
	var order []string
	mock := &mockAgentServer{action: ControlActionUninstall, controlID: "ctl-order",
		onResult: func() { order = append(order, "result") }}
	lis := startMockAgentServer(t, mock)
	binDir := makeOwnedDir(t, "bin", "cma-agent.exe")
	remove := func(path string) error {
		if filepath.Base(path) == "cma-agent.exe" {
			return errors.New("sharing violation")
		}
		return os.Remove(path)
	}
	ctrl := &ControlHandler{
		BinDir:     binDir,
		RemoveFunc: remove,
		DeferRemove: func(string, []string) error {
			order = append(order, "defer")
			return nil
		},
		OnStop: func() { order = append(order, "stop") },
	}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10", MaxQueue: 4, ControlResultRetryDelay: time.Millisecond}, ctrl)
	r.dialFn = newBufconnDialer(lis)

	if err := r.FlushOnce(context.Background(), Capabilities{OS: "windows"}); err != nil {
		t.Fatalf("FlushOnce: %v", err)
	}
	if got, want := strings.Join(order, ","), "result,defer,stop"; got != want {
		t.Fatalf("uninstall order = %s, want %s", got, want)
	}
	if results := mock.controlResults(); len(results) != 1 || !results[0].GetOk() {
		t.Fatalf("control result missing: %+v", results)
	}
}
