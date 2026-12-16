package com.cma.nodegateway.api;

import com.cma.common.ApiResponse;
import com.cma.nodegateway.app.NodeRegistrationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 节点注册接口（T1-08，架构 7.3）：免认证，令牌鉴权。
 * 节点在此提交 CSR 换取 mTLS 证书，私钥在节点生成，不经过控制台。
 */
@RestController
@RequestMapping("/api/v1/nodes")
public class NodeRegistrationController {

    private final NodeRegistrationService registration;

    public NodeRegistrationController(NodeRegistrationService registration) {
        this.registration = registration;
    }

    @PostMapping("/register")
    public ApiResponse<NodeDtos.NodeRegistrationResponse> register(
            @Valid @RequestBody NodeDtos.NodeRegistrationRequest request) {
        return ApiResponse.ok(NodeDtos.NodeRegistrationResponse.of(
                registration.register(request.token(), request.name(), request.csrPem())));
    }
}
