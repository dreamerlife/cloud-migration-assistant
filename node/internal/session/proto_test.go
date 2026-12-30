package session

import (
	"testing"

	"google.golang.org/protobuf/proto"

	nodev1 "cma/node/internal/pb/nodev1"
)

// 验证 make proto 生成的协议代码可用（T0-03）
func TestHelloRoundTrip(t *testing.T) {
	addr := "10.0.0.9:8443"
	sent := &nodev1.NodeMessage{Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{
		NodeId: "n-1", Mode: nodev1.NodeMode_NODE_MODE_COLLECT, Version: "1.0.0", Protocols: []string{"cma.node.v1"},
		AgentAdvertiseAddr: &addr,
	}}}
	b, err := proto.Marshal(sent)
	if err != nil {
		t.Fatal(err)
	}
	var got nodev1.NodeMessage
	if err := proto.Unmarshal(b, &got); err != nil {
		t.Fatal(err)
	}
	if got.GetHello().GetNodeId() != "n-1" || got.GetHello().GetMode() != nodev1.NodeMode_NODE_MODE_COLLECT {
		t.Fatalf("unexpected hello: %v", got.GetHello())
	}
	if got.GetHello().GetAgentAdvertiseAddr() != addr {
		t.Fatalf("agent_advertise_addr = %q, want %q", got.GetHello().GetAgentAdvertiseAddr(), addr)
	}

	// 旧节点不填该字段时保持未设置，不破坏旧协议兼容。
	legacy := &nodev1.NodeMessage{Body: &nodev1.NodeMessage_Hello{Hello: &nodev1.Hello{
		NodeId: "n-2", Mode: nodev1.NodeMode_NODE_MODE_COLLECT, Version: "0.9.0", Protocols: []string{"cma.node.v1"},
	}}}
	b, err = proto.Marshal(legacy)
	if err != nil {
		t.Fatal(err)
	}
	var legacyGot nodev1.NodeMessage
	if err := proto.Unmarshal(b, &legacyGot); err != nil {
		t.Fatal(err)
	}
	if legacyGot.GetHello().AgentAdvertiseAddr != nil || legacyGot.GetHello().GetAgentAdvertiseAddr() != "" {
		t.Fatalf("legacy hello should not carry agent advertise addr: %v", legacyGot.GetHello())
	}
}

func TestConnectMethodName(t *testing.T) {
	if nodev1.NodeService_Connect_FullMethodName != "/cma.node.v1.NodeService/Connect" {
		t.Fatalf("unexpected method name %q", nodev1.NodeService_Connect_FullMethodName)
	}
}
