package session

import (
	"testing"
	"time"
)

func TestHelloDeclaresSamplingCapability(t *testing.T) {
	pki := newTestPKI(t)
	svc := &testNodeService{heartbeatSeconds: 30}
	addr := startGRPCServer(t, pki, svc)

	ready := make(chan string, 1)
	opts := fastOptions()
	opts.SupportsSampling = true
	opts.OnReady = func(protocol string) { ready <- protocol }
	s := NewWithOptions(clientConfig(pki, addr, ""), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	select {
	case <-ready:
	case <-time.After(5 * time.Second):
		t.Fatal("session did not become ready")
	}
	hello := svc.hello()
	if hello == nil || !hello.GetSupportsSampling() {
		t.Fatalf("hello supports_sampling = %v, want true", hello.GetSupportsSampling())
	}
}
