//go:build linux

package agent

import (
	"bytes"
	"context"
	"net"
	"os"
	"testing"
	"time"

	"github.com/cilium/ebpf"
)

// TestEBPFPlatformLive 验证 CO-RE eBPF 程序加载与 connect/accept 事件捕获。
// 需要特权（CAP_BPF/CAP_SYS_ADMIN）且内核有 BTF；通过 CMA_EBPF_LIVE_TEST=1 显式启用。
func TestEBPFPlatformLive(t *testing.T) {
	if os.Getenv("CMA_EBPF_LIVE_TEST") != "1" {
		t.Skip("set CMA_EBPF_LIVE_TEST=1 to run live eBPF test")
	}
	src, err := startEBPFPlatform()
	if err != nil {
		t.Fatalf("startEBPFPlatform: %v", err)
	}
	defer func() { _ = src.Close() }()

	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = ln.Close() }()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				time.Sleep(100 * time.Millisecond)
				_ = c.Close()
			}()
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	got := make(chan EBPFConn, 16)
	go func() {
		_ = src.Read(ctx, func(ev EBPFConn) { got <- ev })
	}()
	time.Sleep(100 * time.Millisecond)

	cl, err := net.DialTimeout("tcp4", ln.Addr().String(), time.Second)
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	clientPort := uint16(cl.LocalAddr().(*net.TCPAddr).Port)
	serverPort := uint16(ln.Addr().(*net.TCPAddr).Port)
	time.Sleep(50 * time.Millisecond)
	_ = cl.Close()

	foundClient, foundServer := false, false
	deadline := time.After(2 * time.Second)
	for !foundClient || !foundServer {
		select {
		case ev := <-got:
			if ev.Proto != "tcp" || ev.State != TCPEstablished {
				continue
			}
			if ev.LocalPort == clientPort && ev.RemotePort == serverPort {
				foundClient = true
			}
			if ev.LocalPort == serverPort && ev.RemotePort == clientPort {
				foundServer = true
			}
		case <-deadline:
			t.Fatalf("eBPF events not received (client=%v server=%v)", foundClient, foundServer)
		}
	}
}

func TestEmbeddedEBPFObjectSpec(t *testing.T) {
	spec, err := ebpf.LoadCollectionSpecFromReader(bytes.NewReader(ebpfObject))
	if err != nil {
		t.Fatalf("load embedded ebpf object: %v", err)
	}
	for _, name := range []string{"handle_inet_sock_set_state_4", "handle_inet_sock_set_state_3"} {
		if spec.Programs[name] == nil {
			t.Fatalf("program %s not found in embedded object", name)
		}
	}
	if spec.Maps["events"] == nil {
		t.Fatal("map events not found in embedded object")
	}
}

// TestStartEBPFPlatformGraceful 在不具备特权/BTF 的环境中验证加载失败返回错误而不 panic；
// 具备条件时验证成功加载并立即释放。
func TestStartEBPFPlatformGraceful(t *testing.T) {
	if os.Getenv("CMA_EBPF_LIVE_TEST") == "1" {
		t.Skip("live test covers success path")
	}
	src, err := startEBPFPlatform()
	if err != nil {
		t.Logf("eBPF unavailable in this environment (expected without privileges/BTF): %v", err)
		return
	}
	if err := src.Close(); err != nil {
		t.Fatalf("close ebpf source: %v", err)
	}
}
