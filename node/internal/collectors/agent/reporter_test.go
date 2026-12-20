package agent

import (
	"context"
	"errors"
	"net"
	"os"
	"path/filepath"
	"testing"

	nodev1 "cma/node/internal/pb/nodev1"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/test/bufconn"
)

type mockAgentServer struct {
	nodev1.UnimplementedAgentServiceServer
	received []*nodev1.AgentReport
	action   string
}

func (m *mockAgentServer) Report(stream nodev1.AgentService_ReportServer) error {
	for {
		rep, err := stream.Recv()
		if err != nil {
			break
		}
		m.received = append(m.received, rep)
	}
	return stream.SendAndClose(&nodev1.AgentAck{Ok: true, ControlAction: m.action})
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
	if len(mock.received) != 2 {
		t.Fatalf("received = %d, want 2 (capabilities + metrics)", len(mock.received))
	}
	if mock.received[0].Capabilities == nil || !mock.received[0].Capabilities.Fallback {
		t.Fatalf("first report must carry capabilities with fallback=true")
	}
	if !stopped {
		t.Fatalf("expected ControlActionStop to trigger OnStop")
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

func TestReporterUninstallControlAction(t *testing.T) {
	lis := bufconn.Listen(1024 * 1024)
	srv := grpc.NewServer()
	mock := &mockAgentServer{action: ControlActionUninstall}
	nodev1.RegisterAgentServiceServer(srv, mock)
	go func() { _ = srv.Serve(lis) }()
	defer srv.Stop()

	dir := t.TempDir()
	workDir := filepath.Join(dir, "work")
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		t.Fatal(err)
	}
	stopped := false
	ctrl := &ControlHandler{
		WorkDir: workDir,
		OnStop:  func() { stopped = true },
	}
	r := NewReporter(ReporterConfig{HostIP: "10.0.0.10"}, ctrl)
	r.dialFn = func(context.Context) (*grpc.ClientConn, error) {
		return grpc.NewClient("passthrough:///bufnet",
			grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }),
			grpc.WithTransportCredentials(insecure.NewCredentials()),
		)
	}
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
