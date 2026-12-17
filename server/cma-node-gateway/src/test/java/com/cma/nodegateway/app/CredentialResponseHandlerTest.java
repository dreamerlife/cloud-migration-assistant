package com.cma.nodegateway.app;

import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.Heartbeat;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class CredentialResponseHandlerTest {

    @Mock
    private NodeCredentialService credentials;

    @Test
    void supportsCredentialResponseOnly() {
        CredentialResponseHandler handler = new CredentialResponseHandler(credentials);
        assertTrue(handler.supports(NodeMessage.BodyCase.CREDENTIAL_RESPONSE));
        assertFalse(handler.supports(NodeMessage.BodyCase.HEARTBEAT));
    }

    @Test
    void dispatchesResponseToCredentialService() {
        CredentialResponseHandler handler = new CredentialResponseHandler(credentials);
        UUID nodeId = UUID.randomUUID();
        NodeRecord node = new NodeRecord(nodeId, UUID.randomUUID(), UUID.randomUUID(), "collect", "节点", "1.0.0",
                null, null, Instant.now(), null, 0, null);
        CredentialResponse response = CredentialResponse.newBuilder()
                .setRequestId("req-1").setAlias("a").setAction("store").setOk(true).build();
        NodeMessage message = NodeMessage.newBuilder().setCredentialResponse(response).build();

        handler.handle(node, message);

        verify(credentials).complete(nodeId, response);
    }

    @Test
    void ignoresMessagesWithoutCredentialResponse() {
        CredentialResponseHandler handler = new CredentialResponseHandler(credentials);
        NodeRecord node = new NodeRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "collect", "节点",
                "1.0.0", null, null, Instant.now(), null, 0, null);
        handler.handle(node, NodeMessage.newBuilder().setHeartbeat(Heartbeat.newBuilder().setTs(1)).build());
        verifyNoInteractions(credentials);
    }
}
