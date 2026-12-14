package com.cma.nodegateway;

import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.Hello;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.NodeMode;
import com.cma.node.v1.NodeServiceGrpc;
import com.cma.node.v1.Welcome;
import io.grpc.MethodDescriptor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证构建时由 proto/cma/node/v1 生成的协议代码可用（T0-03） */
class NodeProtocolCodegenTest {

    @Test
    void helloRoundTrip() throws Exception {
        NodeMessage sent = NodeMessage.newBuilder()
                .setHello(Hello.newBuilder().setNodeId("n-1").setMode(NodeMode.NODE_MODE_COLLECT)
                        .setVersion("1.0.0").addProtocols("cma.node.v1"))
                .build();
        NodeMessage received = NodeMessage.parseFrom(sent.toByteArray());
        assertEquals(NodeMessage.BodyCase.HELLO, received.getBodyCase());
        assertEquals("n-1", received.getHello().getNodeId());
        assertEquals(NodeMode.NODE_MODE_COLLECT, received.getHello().getMode());
    }

    @Test
    void welcomeRoundTrip() throws Exception {
        ConsoleMessage sent = ConsoleMessage.newBuilder()
                .setWelcome(Welcome.newBuilder().setProtocol("cma.node.v1").setHeartbeatSeconds(30))
                .build();
        assertEquals(30, ConsoleMessage.parseFrom(sent.toByteArray()).getWelcome().getHeartbeatSeconds());
    }

    @Test
    void connectIsBidiStreaming() {
        assertEquals("cma.node.v1.NodeService/Connect", NodeServiceGrpc.getConnectMethod().getFullMethodName());
        assertEquals(MethodDescriptor.MethodType.BIDI_STREAMING, NodeServiceGrpc.getConnectMethod().getType());
    }
}
