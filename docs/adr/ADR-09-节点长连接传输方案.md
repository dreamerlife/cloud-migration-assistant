# ADR-09：节点长连接采用 gRPC 双向流 over mTLS，支持 HTTP CONNECT 代理与指数退避重连

| 项 | 内容 |
|---|---|
| 状态 | 已采纳 |
| 日期 | 2026-12-15 |
| 关联任务 | T0-06 |

## 背景

采集节点、迁移执行节点部署在客户内网，不能要求客户开放入向端口，节点须主动向控制台（SaaS 为公网 443，经负载均衡）建立出向长连接（架构 3.3、7.3、ADR-04）。客户网络可能要求通过 HTTP CONNECT 代理出网，链路也可能被负载均衡或代理中断。T0-06 作为迭代 0 的技术门禁，需要验证：节点 ↔ 控制台 gRPC 双向流 over mTLS、经负载均衡 443、经 HTTP CONNECT 代理、断线重连，并在代理环境下 1000 次断线重连全部恢复。

## 决策

- **传输与安全**：采用 gRPC（HTTP/2）双向流 `cma.node.v1.NodeService/Connect`，TLS 1.2+，双向认证（mTLS）。节点侧携带客户端证书、CA 与私钥；控制台侧 gRPC 服务端启用客户端证书强制校验（`ClientAuth.REQUIRE`），并由 `ClientCertificateInterceptor` 兜底拒绝无客户端证书的调用（`UNAUTHENTICATED`）。TLS 在节点与 node-gateway 之间端到端建立，负载均衡只做 TCP 443 透传（HTTP/2 ALPN），不在负载均衡终止节点 TLS。
- **握手与协议协商**：节点首条消息为 `Hello(node_id, mode, version, protocols)`；控制台由 `ProtocolNegotiator` 按服务端优先级在节点提供的协议列表中选择共同版本，回 `Welcome(protocol, heartbeat_seconds)`。当前仅 `cma.node.v1`；后续兼容上一个版本时把新版本放在支持列表前部即可。无共同版本返回 `FAILED_PRECONDITION`，首条不是 `Hello` 或缺 `node_id` 返回 `INVALID_ARGUMENT`。
- **心跳与确认**：节点收到 `Welcome` 后立即发送一次 `Heartbeat`，此后每 `heartbeat_seconds`（30 秒）发送；控制台对 `seq > 0` 的上行消息回复 `Ack(seq)`，按序号幂等确认（重复序号仍回 Ack，但不重复推进已确认序号）。控制台 90 秒未收到心跳判定离线（`NodeSession.isExpired`，离线状态落库由 T1-08 接入）。
- **单节点单活跃流**：`NodeSessionRegistry` 按 `node_id` 注册会话；同一节点建立新流时替换旧会话，并以 `ABORTED` 关闭旧流，避免重连后残留双连接。
- **HTTP CONNECT 代理**：节点配置项 `https_proxy` 支持 `http://[user:pass@]host:port`。节点先与代理建立 TCP 并发送 `CONNECT <console_host>:443 HTTP/1.1`，收到 200 后在该隧道内直接进行 mTLS 握手与 HTTP/2；代理只能看到目标主机与端口，看不到证书与业务数据。代理支持 Basic 认证；非 `http` scheme 报错拒绝（当前不支持 HTTPS 代理或 SOCKS）。
- **重连**：`Run` 循环在连接失败、握手超时或流断开后指数退避重连，初始 1 秒、上限 30 秒；成功完成一次握手后重置为初始值。`Close` 立即中止当前连接并停止重连。
- **实现位置**：
  - 节点：`node/internal/session`（`session.go`：TLS、握手、心跳、退避；`proxy.go`：HTTP CONNECT 隧道；配置项 `node_id`、`https_proxy`）；
  - 控制台：`cma-node-gateway` 的 `NodeConnectService`（gRPC 服务）、`ProtocolNegotiator` / `NodeSession`（domain）、`NodeSessionRegistry`（app）、`ClientCertificateInterceptor`、`NodeGatewayConfiguration`、`NodeGatewayProperties`（infra.grpc）；
  - 控制台配置：`grpc.server.port=9090`（经负载均衡对外 443）、`cma.node-gateway.heartbeat-seconds=30`、`cma.node-gateway.tls.*`（由环境变量 `GRPC_TLS_ENABLED`、`GRPC_TLS_CERT`、`GRPC_TLS_KEY`、`GRPC_TLS_CA` 注入）。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| gRPC 双向流 over mTLS（采纳） | 强类型协议与现有 proto 一致；HTTP/2 多路复用与流控；gRPC 生态成熟；HTTP CONNECT 下透明通过 | 需要负载均衡支持 HTTP/2 / gRPC 透传；部分企业代理可能不支持 CONNECT 443 或做 TLS 中间人 |
| WebSocket over HTTPS | 企业代理与防火墙穿透性通常好 | 需要另定消息封装、序列化、心跳与流控；控制台与节点需维护两套协议栈 |
| 长轮询 / SSE | 实现简单 | 双向实时下发延迟高、连接频繁重建，不满足任务即时下发与状态上报要求 |
| 自研 TCP + TLS 帧协议 | 完全可控 | 重复造轮子，缺少流控与成熟运维工具，协议演进成本高 |

## 验证数据

验证日期 2026-12-15，本机 macOS 14 arm64，Go 1.26 / JDK 21。

- **代理环境 1000 次断线重连（完成标准）**：`node/internal/session/session_test.go` 的 `TestSessionProxyMtls1000Reconnects`。拓扑为：节点 → HTTP CONNECT 代理（要求 Basic 认证）→ TCP 透传中继（模拟按四层转发的负载均衡 443）→ 要求客户端证书的 gRPC 服务端（mTLS 端到端）。服务端在每次发送 `Welcome` 后立即关闭流，前 1000 次连接均强制断开；结果：节点成功完成 **1001 次握手（首次连接 + 1000 次重连全部恢复）**，代理记录 1001 次 CONNECT，最终连接收到心跳 Ack，协商协议均为 `cma.node.v1`。`go test -race -count=1 ./internal/session/` 通过（该用例约 10 秒），session 包语句覆盖率 88.4%。
- **节点侧其他用例**：未使用代理直连的握手/心跳/周期心跳/Ack、服务端主动断开后重连、协议不兼容拒绝并重试、客户端证书不受信任被拒、控制台不可达时 `Close` 及时退出、TLS 配置与代理参数校验等；`session` 包 15 个测试函数（含子用例）全部通过。
- **控制台侧 mTLS 用例**：`NodeConnectServiceMtlsTest`（Netty + shaded gRPC，真实 TLS 1.2+ 与 mTLS）覆盖 Hello/Welcome 协商、心跳与 Ack（含重复序号）、首个消息非 Hello、缺少 node_id、无共同协议、重复 Hello、无客户端证书被拒、重连替换旧流（旧流收到 `ABORTED`）、客户端取消清理会话等 8 个用例全部通过；`cma-node-gateway` 模块共 38 个测试通过。JaCoCo 行覆盖率：domain 层 `ProtocolNegotiator`、`NodeSession` 100%，app 层 `NodeSessionRegistry` 100%，infra 层 `NodeConnectService` 100%（内部流类 82.2%）、`ClientCertificateInterceptor` 88.5%、`NodeGatewayConfiguration` 100%。
- **构建门禁**：`make lint`（ESLint、Checkstyle、go vet、gofmt）通过；`go test -race ./...` 通过；`mvn -B clean verify` 通过。
- **未覆盖项**：未在真实云负载均衡与企业 HTTPS 代理上实测；本地以 TCP 透传中继与自实现 HTTP CONNECT 代理验证协议与链路行为。结论为门禁通过，后续 T1-12 / T9-05 在真实部署环境复核负载均衡的 HTTP/2 透传配置。

## 影响

- 后续 T1-08 在 `NodeService` / 会话注册表基础上接入注册令牌、证书签发、心跳超时落库与按序号幂等写入；T1-09 接入任务下发（CollectTask / MigrationTask / TaskControl）与证书续签。
- 部署时控制台必须通过 `GRPC_TLS_ENABLED=true` 与证书文件挂载启用 mTLS，默认关闭仅用于本地开发；节点需配置 `node_id`、`console`、`cert`、`key`、`ca`，按客户网络需要配置 `https_proxy`。
- 若客户代理不支持 CONNECT 或中断长连接，节点会按 1 s → 30 s 指数退避持续重连；控制台 90 秒无心跳判定离线（T1-08）。如真实环境出现代理无法穿透的情况，再按实施计划第 8 章评估 WebSocket over HTTPS 替代方案。
