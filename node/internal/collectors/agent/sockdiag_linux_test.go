//go:build linux

package agent

import (
	"net"
	"testing"
	"time"
)

func TestCollectSockDiagPlatformLive(t *testing.T) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer func() { _ = ln.Close() }()
	accepted := make(chan net.Conn, 1)
	go func() {
		c, err := ln.Accept()
		if err == nil {
			accepted <- c
		}
	}()
	client, err := net.DialTimeout("tcp4", ln.Addr().String(), 2*time.Second)
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	defer func() { _ = client.Close() }()
	var server net.Conn
	select {
	case server = <-accepted:
		defer func() { _ = server.Close() }()
	case <-time.After(2 * time.Second):
		t.Fatal("accept timeout")
	}
	clientPort := uint16(client.LocalAddr().(*net.TCPAddr).Port)
	serverPort := uint16(ln.Addr().(*net.TCPAddr).Port)

	conns, err := collectSockDiagPlatform(afInet, protoTCP)
	if err != nil {
		t.Fatalf("collectSockDiagPlatform: %v", err)
	}
	foundClient, foundServer := false, false
	for _, c := range conns {
		if c.State != TCPEstablished {
			continue
		}
		if c.LocalPort == clientPort && c.RemotePort == serverPort {
			foundClient = true
		}
		if c.LocalPort == serverPort && c.RemotePort == clientPort {
			foundServer = true
		}
	}
	if !foundClient || !foundServer {
		t.Fatalf("loopback connection not found in sock_diag dump (client=%v server=%v, total=%d)", foundClient, foundServer, len(conns))
	}
}
