package session

import (
	"testing"
	"time"
)

func startHelloSession(t *testing.T, opts Options, cfgAddr string) *testNodeService {
	t.Helper()
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30}
	addr := startGRPCServer(t, pki, svc)

	ready := make(chan string, 1)
	if opts.OnReady == nil {
		opts.OnReady = func(protocol string) { ready <- protocol }
	}
	cfg := clientConfig(pki, addr, "")
	cfg.AgentAdvertiseAddr = cfgAddr
	s := NewWithOptions(cfg, "collect", opts)
	go s.Run()
	t.Cleanup(func() {
		s.Close()
		s.Wait()
	})
	select {
	case <-ready:
	case <-time.After(5 * time.Second):
		t.Fatal("session did not become ready")
	}
	return svc
}

func TestHelloReportsConfiguredAgentAdvertiseAddr(t *testing.T) {
	svc := startHelloSession(t, fastOptions(), "10.0.0.9:8443")
	hello := svc.hello()
	if hello == nil || hello.AgentAdvertiseAddr == nil || hello.GetAgentAdvertiseAddr() != "10.0.0.9:8443" {
		t.Fatalf("hello agent_advertise_addr = %v, want 10.0.0.9:8443", hello)
	}
}

func TestHelloOmitsAgentAdvertiseAddrWhenUnconfigured(t *testing.T) {
	svc := startHelloSession(t, fastOptions(), "")
	hello := svc.hello()
	if hello == nil {
		t.Fatal("hello not received")
	}
	if hello.AgentAdvertiseAddr != nil || hello.GetAgentAdvertiseAddr() != "" {
		t.Fatalf("hello should not report agent advertise addr: %v", hello.AgentAdvertiseAddr)
	}
}
