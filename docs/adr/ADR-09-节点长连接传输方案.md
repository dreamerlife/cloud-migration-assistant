# ADR-09：节点长连接采用 gRPC 双向流 over mTLS，支持 HTTP CONNECT 代理与指数退避重连

| 项 | 内容 |
|---|---|
| 状态 | 已采纳（门禁通过） |
| 日期 | 2026-12-15 |
| 关联任务 | T0-06 |

## 背景

采集节点、迁移执行节点部署在客户内网，不能要求客户开放入向端口，节点须主动向控制台（SaaS 为公网 443，经负载均衡）建立出向长连接（架构 3.3、7.3、ADR-04）。客户网络可能要求通过 HTTP CONNECT 代理出网，链路也可能被负载均衡或代理中断。T0-06 作为迭代 0 的技术门禁，需要验证：节点 ↔ 控制台 gRPC 双向流 over mTLS、经负载均衡 443、经 HTTP CONNECT 代理、断线重连，并在代理环境下验证 1000 次断线重连全部恢复，结论写入本 ADR。未通过时需评估 WebSocket over HTTPS 作为替代传输层。

## 决策

- **传输与安全**：采用 gRPC（HTTP/2）双向流 `cma.node.v1.NodeService/Connect`，TLS 1.2+，双向认证（mTLS）。节点侧携带客户端证书、CA 与私钥；控制台侧 gRPC 服务端启用客户端证书强制校验（`ClientAuth.REQUIRE`），并由 `ClientCertificateInterceptor` 兜底拒绝无客户端证书的调用（`UNAUTHENTICATED`）。**负载均衡采用四层 TLS 直通**（如 Nginx `stream`，对外 443，按路径/协议分流），TLS 在节点与 node-gateway 之间端到端建立，负载均衡不在 TLS 层终止。
- **握手与协议协商**：节点首条消息为 `Hello(node_id, mode, version, protocols)`；控制台由 `ProtocolNegotiator` 按服务端优先级在节点提供的协议列表中选择共同版本，回 `Welcome(protocol, heartbeat_seconds)`。当前仅 `cma.node.v1`；后续兼容上一个版本时把新版本放在支持列表前部即可。无共同版本返回 `FAILED_PRECONDITION`，首条不是 `Hello` 或缺 `node_id` 返回 `INVALID_ARGUMENT`。
- **心跳与确认**：节点收到 `Welcome` 后立即发送一次 `Heartbeat`，此后每 `heartbeat_seconds`（默认 30 秒，经 `Welcome` 下发）发送；控制台对 `seq > 0` 的上行消息回复 `Ack(seq)`，按序号幂等确认（重复序号仍回 Ack，但不重复推进已确认序号）。控制台 90 秒未收到心跳判定离线（`NodeSession.isExpired`，离线状态落库由 T1-08 接入）。
- **单节点单活跃流**：`NodeSessionRegistry` 按 `node_id` 注册会话；同一节点建立新流时替换旧会话，并以 `ABORTED` 关闭旧流，避免重连后残留双连接。
- **HTTP CONNECT 代理**：节点配置项 `https_proxy`（或环境变量 `HTTPS_PROXY` / `https_proxy`，配置项优先）支持 `http://[user:pass@]host:port`。节点先与代理建立 TCP 并发送 `CONNECT <console_host>:443 HTTP/1.1`，收到 200 后在该隧道内直接进行 mTLS 握手与 HTTP/2；代理只能看到目标主机与端口，看不到证书与业务数据。代理支持 Basic 认证；非 `http` scheme 报错拒绝（当前不支持 HTTPS 代理或 SOCKS）。代理无需理解 HTTP/2：CONNECT 隧道对 TCP 字节透明，HTTP/2 在节点与控制台之间的 TLS 内部端到端协商。
- **重连**：`Run` 循环在连接失败、握手超时或流断开后指数退避重连，初始 1 秒、上限 30 秒；成功完成一次握手（收到 `Welcome`）后重置为初始值。`Close` 立即中止当前连接并停止重连。`Options.OnDisconnect` 供上层与验证工具感知已建立连接的断开。
- **实现位置**：
  - 节点：`node/internal/session`（`session.go`：TLS、握手、心跳、退避；`proxy.go`：HTTP CONNECT 隧道；配置项 `node_id`、`https_proxy`、环境变量 `HTTPS_PROXY` / `https_proxy`）；
  - 控制台：`cma-node-gateway` 的 `NodeConnectService`（gRPC 服务）、`ProtocolNegotiator` / `NodeSession`（domain）、`NodeSessionRegistry`（app）、`ClientCertificateInterceptor`、`NodeGatewayConfiguration`、`NodeGatewayProperties`（infra.grpc）；本任务只做验证所需的最小实现，注册令牌、证书签发、心跳超时落库等留给 T1-08；
  - 控制台配置：`grpc.server.port=9090`（经负载均衡对外 443）、`cma.node-gateway.heartbeat-seconds=30`、`cma.node-gateway.tls.*`（由环境变量 `GRPC_TLS_ENABLED`、`GRPC_TLS_CERT`、`GRPC_TLS_KEY`、`GRPC_TLS_CA` 注入）。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| gRPC 双向流 over mTLS，负载均衡 TLS 直通（采纳） | 强类型协议与现有 proto 一致；HTTP/2 多路复用与流控；gRPC 生态成熟；HTTP CONNECT 下透明通过；节点证书端到端到控制台，网关可校验节点身份 | 负载均衡需支持 TCP 443 透传与 HTTP/2 ALPN；部分企业代理可能不允许 CONNECT 443 或做 TLS 中间人 |
| 负载均衡终止 TLS 后再连后端控制台 | 可在负载均衡集中管理证书；Nginx HTTP 层 `grpc_pass grpcs://` 可验证连通 | 需要额外签发并轮换 LB 客户端证书；控制台 gRPC 传输层看到的客户端证书为 `lb-client`，节点身份在网关丢失（除非另做身份透传）；两段 TLS 增加排障与性能开销。已实测该方式可连通但身份丢失，故不采用 |
| WebSocket over HTTPS | 企业代理与防火墙穿透性通常好 | 需要另定消息封装、序列化、心跳与流控；控制台与节点需维护两套协议栈；本次门禁通过，无需替代方案 |
| 长轮询 / SSE | 实现简单 | 双向实时下发延迟高、连接频繁重建，不满足任务即时下发与状态上报要求 |
| 自研 TCP + TLS 帧协议 | 完全可控 | 重复造轮子，缺少流控与成熟运维工具，协议演进成本高 |

## 验证数据

验证日期 2026-12-15，本机 macOS 14 arm64，Docker Desktop，Go 1.26 / JDK 21。详细记录与复现步骤见 [ADR-09 验证附件](attachments/ADR-09-verification.md)，原始结果文件在 `node/test/results/`，验证环境在 `deploy/test/t0-06/`。

### 1. 代理环境下 1000 次断线重连（完成标准）：通过

使用 `deploy/test/t0-06/` 的 docker compose 验证环境：节点 Go 压测工具（10 个并发节点，9 个 collect / 1 个 migrate）→ toxiproxy（TCP 层）→ tinyproxy 1.11.0（HTTP/1.1 CONNECT 代理，Basic 无认证）→ nginx 1.31.3 `stream`（对外 443，TLS 直通）→ 控制台容器（`cma-app` Spring Boot，gRPC 9090，mTLS 强制）。

- 100 轮故障注入 × 10 个并发节点 = **1000 次断线**：断负载均衡 30 轮（300 次，30%）、断代理 30 轮（300 次，30%）、网络抖动（toxiproxy 重启）30 轮（300 次，30%）、重启控制台 10 轮（100 次，10%）。
- 结果：**1000/1000 全部恢复，成功率 100%**；恢复耗时（断线检测到重新完成 Hello/Welcome 握手）P50 **1076.9 ms**、P95 **8330.1 ms**、最大 **8609.5 ms**、平均 **1802.2 ms**；总耗时 235.8 秒。
- 按故障类型：断负载均衡 300/300（P50 1070.9 ms、P95 1097.6 ms、最大 1125.1 ms）；断代理 300/300（P50 1084.3 ms、P95 1119.0 ms、最大 1217.4 ms）；网络抖动 300/300（P50 1070.9 ms、P95 1096.4 ms、最大 1138.2 ms）；重启控制台 100/100（P50 8330.1 ms、P95 8609.0 ms、最大 8609.5 ms）。
- 恢复耗时主要由握手成功后的初始退避（1 秒）与容器恢复时间构成；重启控制台约 8 秒来自 Spring Boot 启动时间。
- 原始结果：`node/test/results/t0-06-loadtest.json`（含 100 轮、1000 条事件逐条恢复耗时），日志 `node/test/results/t0-06-loadtest.log`（本地生成，按仓库规则 `*.log` 不入库）。

### 2. 负载均衡 TLS 直通 vs 终止后再连后端：直通采用

- **TLS 直通（采用）**：上述 1000 次断线压测全程使用 nginx `stream` 直通到控制台 mTLS 端口，100% 恢复，节点证书由控制台端到端校验。
- **TLS 终止（实验）**：nginx `stream` 层直接终止 TLS 再 `proxy_ssl` 连后端时，发现需显式 `ssl_alpn h2` 才能满足 gRPC 客户端 ALPN 校验；且 stream 模式下上游未协商 h2 ALPN，gRPC 报 `error reading server preface: EOF`。改用 nginx HTTP 层 `listen 443 ssl; http2 on; grpc_pass grpcs://console:9090`（以独立 `lb-client` 证书回连控制台）后连接可建立（`ready protocol=cma.node.v1`），但控制台传输层看到的客户端证书 CN 为 `lb-client`，节点身份在网关丢失。结论：**负载均衡必须采用 TLS 直通，不终止节点 mTLS**。结果：`node/test/results/t0-06-termination.json`。

### 3. 负载均衡空闲超时对长连接的影响

实验：`lb-idle` 的 nginx `stream` 设置 `proxy_timeout 10s`（远小于默认心跳 30 秒），观察 35 秒：

- 默认心跳 30 秒：连接在约 10.0 s、21.0 s、32.1 s 被负载均衡关闭，节点在 11.1 s、22.1 s、33.1 s 重连成功（共 3 次断线、4 次成功握手），恢复约 1.1 秒（1 秒初始退避 + 握手）。
- 心跳改为 5 秒（`console-fast`，`CMA_NODE_GATEWAY_HEARTBEAT_SECONDS=5`）：35 秒内 0 次断线，连接稳定。
- 结论：**负载均衡空闲超时必须大于心跳间隔**，否则长连接会被周期性关闭并重连；节点心跳 30 秒时，负载均衡空闲超时应 ≥ 60 秒（建议 60 ~ 120 秒；nginx stream 默认 10 分钟可直接使用），并开启代理/负载均衡 TCP keepalive（`proxy_socket_keepalive on`）。结果：`node/test/results/t0-06-idle.json`。

### 4. 代理不支持 HTTP/2 时的表现

- tinyproxy 1.11.0 是 HTTP/1.1 CONNECT 代理，日志显示 `CONNECT console.cma.test:443 HTTP/1.1`，不理解 HTTP/2；但 CONNECT 隧道透传 TCP，HTTP/2 与 mTLS 在节点与控制台之间端到端协商，1000 次断线重连测试 100% 成功，说明**代理无需支持 HTTP/2**。
- 若代理拒绝 CONNECT（非 200 响应，如 405/407），节点在拨号阶段收到 `proxy CONNECT ... rejected: status ...`，本次连接失败并按指数退避重试，不会降级为 HTTP/1.1（gRPC 必须 HTTP/2）；单测 `TestDialViaProxyConnectRejected`、`TestDialViaProxyAuthRejected` 覆盖 405/407。若代理对 TLS 做中间人替换证书，节点按配置 CA 校验失败同样进入退避重试。

### 5. keepalive 参数建议值

| 参数 | 建议值 | 说明 |
|---|---|---|
| 应用层心跳间隔 | 30 秒（`Welcome.heartbeat_seconds`） | 已实现；同时用于活跃判定与维持 NAT/代理会话 |
| 控制台离线判定 | 90 秒（3 × 心跳） | `NodeSession.isExpired` 已实现，落库在 T1-08 |
| 负载均衡空闲超时 | ≥ 60 秒（推荐 60 ~ 120 秒；nginx 默认 10 分钟） | 必须大于心跳间隔并留出抖动余量，避免周期性断线 |
| 节点 gRPC keepalive（HTTP/2 PING） | `Time=30s`、`Timeout=10s`、`PermitWithoutStream=true` | **T1-09 已按此接入**，用于更快发现半开连接；服务端同步放行见下 |
| 控制台 gRPC keepalive 放行 | `keepAliveTime=30s`、`keepAliveTimeout=10s`、`permitKeepAliveTime=10s`、`permitKeepAliveWithoutCalls=true` | net.devh 配置 `grpc.server.*`；`permitKeepAliveTime` 必须小于客户端 PING 间隔，避免 `too_many_pings` GOAWAY |
| TCP keepalive | 负载均衡/代理与节点系统开启（如 `proxy_socket_keepalive on`） | 兜底层断开检测；系统默认 2 小时过长 |

### 6. 单元测试与覆盖率

- Go：`node/internal/session` 共 20 个测试函数（含 2 个协议代码生成测试），覆盖握手/心跳/Ack、周期心跳、服务端断开重连、协议不兼容、客户端证书不受信任、`HTTPS_PROXY` 环境变量与配置优先、代理 407/405 拒绝、代理响应缓冲数据、退避重置与指数退避上限、`OnDisconnect` 回调等；`TestSessionProxyMtls1000Reconnects` 在进程内经 CONNECT 代理 + TCP 中继 + mTLS 验证 1000 次断线全部恢复（1001 次握手）。`go test -cover ./internal/session/` 语句覆盖率 88.4%。
- Java：`cma-node-gateway` 38 个测试通过（本任务新增 32 个），其中 `NodeConnectServiceMtlsTest` 使用 Netty + shaded gRPC 真实 TLS 1.2+ / mTLS 验证 Hello/Welcome 协商、心跳与 Ack（含重复序号）、非法首包/缺 node_id/重复 Hello/无共同协议、无客户端证书被拒、重连替换旧流（旧流 `ABORTED`）、客户端取消清理会话 8 个用例；JaCoCo 行覆盖率 domain 层 `ProtocolNegotiator`、`NodeSession` 100%，app 层 `NodeSessionRegistry` 100%，infra 层 `NodeConnectService` 100%（内部流类 82.2%）、`ClientCertificateInterceptor` 88.5%、`NodeGatewayConfiguration` 100%。
- `make lint`、`golangci-lint run`、`go test -race ./...`、`mvn -B clean verify`（含 12 个集成测试）全部通过；`helm template` 渲染通过；Trivy v0.70.0 扫描无新增 HIGH/CRITICAL。

## 影响

- **T1-08（节点网关）**：在本任务的 `NodeConnectService`、`ProtocolNegotiator`、`NodeSession`、`NodeSessionRegistry` 与 `ClientCertificateInterceptor` 基础上接入注册令牌（24 小时单次）、内置 CA 签发/续签节点证书、心跳超时（90 秒）落库与按序号幂等写入；会话已按 `node_id` 单活跃流管理，可直接扩展持久化钩子。生产环境必须开启 `GRPC_TLS_ENABLED=true` 并挂载证书（`GRPC_TLS_*`），负载均衡使用 TCP 443 透传并保证空闲超时 ≥ 60 秒。
- **T1-09（节点会话）**：沿用当前 `session` 的 Hello/Welcome、30 秒心跳、指数退避（1 s → 30 s，成功后重置）与 HTTP CONNECT 代理实现，补充任务下发/证书续签/本地队列；建议按上表接入 gRPC keepalive 参数，并依据部署环境负载均衡空闲超时调整（心跳间隔已由 `Welcome` 下发，可动态调整）。**已完成**，实际落地内容与对本文档的修订见文末「变更记录」。
- **协议**：本任务未改动 proto 字段；`docs/protocol/node-v1.md` 已补充会话流程、错误码语义与 `AgentReport`/`TaskControl` 字段表修正。
- **部署**：`deploy/test/t0-06/` 仅为验证环境，不进入生产 compose；生产配置项已在 `docs/ops/configuration.md`、`deploy/compose/.env.example`、`deploy/helm/cma/values.yaml` 与 console 模板中登记（默认关闭，生产必须开启）。
- **门禁结论**：**通过**，不需要评估 WebSocket over HTTPS 替代方案。

## 变更记录

### T1-09（2026-12-16）：序号语义、keepalive 接入、证书续签

- **心跳不再携带序号**。`Heartbeat`、`Hello`、`CertRenewRequest` 一律 `seq = 0`，控制台不入上报账本、不回 `Ack`；只有业务上报携带序号且必须 `> 0`。
  - 原因一（正确性）：原实现把序号放在 `runOnce()` 的局部变量里，重连后从 0 重新开始；控制台账本保留 14 天，重复序号会跳过业务处理但仍回 `Ack`，表现为**静默丢数据**。改为由调用方提供序号（`Session.Send(seq, body)`），并新增 `SeqSource` 接口，T1-10 接入本地 SQLite 队列后由持久实现分配，保证序号**跨连接、跨重启单调递增**；非法消息在校验阶段拒绝，不消耗序号。
  - 原因二（容量）：心跳每 30 秒一条，14 天约 4 万行/节点，1000 节点约 6 GB 账本。
  - 协议文档 `docs/protocol/node-v1.md` 已同步「序号语义（T1-09）」表格。
- **gRPC keepalive 按第 5 节建议值接入**（本节原为「建议 T1-09 接入」）。节点 `Time=30s`、`Timeout=10s`、`PermitWithoutStream=true`；控制台 `grpc.server.keep-alive-time=30s`、`keep-alive-timeout=10s`、`permit-keep-alive-time=10s`、`permit-keep-alive-without-calls=true`。**net.devh 默认 `permit-keep-alive-time` 为 5 分钟，必须显式放行到小于节点 PING 间隔**，否则节点 PING 被判 `too_many_pings` 而收到 GOAWAY。
- **证书续签**：节点在已建立的流内提交 `CertRenewRequest`（`seq = 0`），握手成功后立即复查一次、此后每小时复查，同一连接只允许一个在途请求；收到响应后依次校验「证书与新私钥配对 → 由响应中的 CA 签发 → CN 等于自身节点标识」，任一步失败都不改动磁盘并在下一周期重试；写盘成功后**立即断开重连**用新证书重新握手（退避重置为 1 秒，不回调 `OnDisconnect`），以便当场验证新证书可用。响应中的 CA 与本地 CA 按 DER 去重合并，支持轮换期双信任。
- **联调结论**：`deploy/test/t1-09/`（openssl 生成 CA 与服务端证书、mTLS、prod profile）实测注册后 2 秒上线、**控制台重启后 8 秒恢复连接**（任务完成标准 ≤ 60 秒）、心跳账本行数 0。联调中发现并修复了两个只影响显式配置 CA 的签发缺陷（EC 私钥算法名判断、issuer DN 编码），见 `docs/CHANGELOG.md`。
- 未改动 proto 字段；重连退避（1 s → 30 s，成功后重置）与第 1 节的 1000 次压测结论不变。
