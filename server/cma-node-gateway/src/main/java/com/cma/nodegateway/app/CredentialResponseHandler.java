package com.cma.nodegateway.app;

import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import org.springframework.stereotype.Component;

/** 节点回传的凭据确认（CredentialResponse，seq = 0）分发到等待中的请求（T2-01） */
@Component
public class CredentialResponseHandler implements NodeReportHandler {

    private final NodeCredentialService credentials;

    public CredentialResponseHandler(NodeCredentialService credentials) {
        this.credentials = credentials;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.CREDENTIAL_RESPONSE;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (message.hasCredentialResponse()) {
            credentials.complete(node.id(), message.getCredentialResponse());
        }
    }
}
