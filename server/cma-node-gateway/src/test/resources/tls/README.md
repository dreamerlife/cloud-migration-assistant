# 测试用 mTLS 证书

仅供 `cma-node-gateway` 单元测试使用，由本机临时生成的测试 CA 签发（CN=cma-test-ca，有效期 10 年）：

- `ca.crt`：测试 CA
- `server.crt` / `server.key`：测试 gRPC 服务端（CN=localhost，SAN 含 localhost、127.0.0.1）
- `client.crt` / `client.key`：测试节点客户端（CN=test-node）

不用于任何真实环境；生产证书由控制台签发（T1-08）并通过环境变量注入路径（`GRPC_TLS_*`）。
