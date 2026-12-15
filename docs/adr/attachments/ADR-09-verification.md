# ADR-09 验证记录（T0-06）

日期：2026-12-15　环境：macOS 14 arm64、Docker Desktop、Go 1.26、JDK 21

## 1. 验证环境

复现脚本与配置在 `deploy/test/t0-06/`（`README.md` 有完整步骤）。拓扑：

```
node（Go sessionverify / 采集节点）
  └─ toxiproxy 2.12.0 :18888（TCP 链路层，网络抖动注入）
       └─ tinyproxy 1.11.0 :8888（HTTP/1.1 CONNECT，仅透传 TCP）
            └─ nginx 1.31.3 stream :443（TLS 直通）
                 └─ console :9090（Spring Boot cma-app，gRPC + mTLS，TLS 1.2+）
```

- 控制台镜像由 `server/Dockerfile` 构建为 `cma-t006-console:local`，开启 `GRPC_TLS_ENABLED=true`，挂载自签测试 CA 与证书；
- 依赖：PostgreSQL 15、Redis 7、自建 MinIO 镜像 `ghcr.io/dreamerlife/minio`；
- 证书由 `gen-certs.sh` 现场生成：CA、服务端证书（SAN 含 `localhost`、`console.cma.test`、`console-term.cma.test`、`console-idle.cma.test`、`console`、`127.0.0.1`）、节点客户端证书（CN=test-node）、LB 客户端证书（CN=lb-client）；
- 节点配置走 `https_proxy=http://127.0.0.1:18888`，握手后心跳 30 秒、退避初始 1 秒上限 30 秒（生产默认）。

## 2. 1000 次断线重连压测

命令：`bash deploy/test/t0-06/run-loadtest.sh`（结果：`node/test/results/t0-06-loadtest.json`）。

每轮 10 个并发节点（9 collect / 1 migrate）各断线 1 次 = 10 个事件；100 轮共 1000 个事件。故障计划：每组 10 轮为 LB×3、代理×3、网络抖动×3、控制台×1，10 组：

| 故障类型 | 注入方式 | 轮数 | 事件数 | 比例 | 成功 | P50 (ms) | P95 (ms) | 最大 (ms) |
|---|---|---|---|---|---|---|---|---|
| 断负载均衡 | `docker compose restart lb` | 30 | 300 | 30% | 300 | 1070.9 | 1097.6 | 1125.1 |
| 断代理 | `docker compose restart proxy` | 30 | 300 | 30% | 300 | 1084.3 | 1119.0 | 1217.4 |
| 网络抖动 | `docker compose restart toxiproxy` 并重建路由 | 30 | 300 | 30% | 300 | 1070.9 | 1096.4 | 1138.2 |
| 重启控制台 | `docker compose restart console` | 10 | 100 | 10% | 100 | 8330.1 | 8609.0 | 8609.5 |
| **合计** | | **100** | **1000** | **100%** | **1000** | **1076.9** | **8330.1** | **8609.5** |

- 成功率 **100%（1000/1000）**；总耗时 235.8 秒；平均恢复 1802.2 ms。
- 恢复耗时定义：节点检测到既有流断开（OnDisconnect）到重新完成 Hello/Welcome 握手（OnReady）。
- 单轮恢复中位数 1231.2 ms；重启控制台轮次约 9.5 秒（Spring Boot 启动约 8 秒 + 节点 1 秒初始退避）。
- 原始 JSON 包含每轮、每个节点的恢复耗时与故障命令耗时，可直接复核。

## 3. 补充实验

### 3.1 TLS 直通 vs TLS 终止后重连后端

| 方式 | 结果 |
|---|---|
| nginx stream TLS 直通（采用） | 1000 次断线重连压测全程通过；节点证书端到端到控制台 |
| nginx stream 终止 TLS + `proxy_ssl` 连后端 | 需 `ssl_alpn h2` 才能通过节点 ALPN 校验；stream 上游仍无法协商 h2 ALPN，后端报 `error reading server preface: EOF`，连接失败 |
| nginx HTTP 层终止 TLS + `grpc_pass grpcs://console:9090`（lb-client 证书回连） | 连接建立成功（`ready protocol=cma.node.v1`），但控制台看到的客户端证书 CN=lb-client，节点身份在网关丢失；不采用 |

结果文件：`node/test/results/t0-06-termination.json`。

### 3.2 负载均衡空闲超时与心跳间隔

配置：`lb-idle` 的 nginx stream `proxy_timeout 10s`（实验值），观察 35 秒（命令见 `run-experiments.sh`，结果 `node/test/results/t0-06-idle.json`）：

- 心跳 30 秒（默认）：断线发生在 10.0 s、21.0 s、32.1 s，重连完成于 11.1 s、22.1 s、33.1 s（共 3 次断线，4 次成功握手，恢复约 1.1 秒）。
- 心跳 5 秒（`console-fast`）：35 秒内 0 次断线，1 次成功握手，连接保持稳定。
- 结论：空闲超时必须大于心跳间隔；30 秒心跳下建议负载均衡空闲超时 ≥ 60 秒（推荐 60 ~ 120 秒），并开启 TCP keepalive。

### 3.3 代理不支持 HTTP/2 时的表现

- tinyproxy 1.11.0 日志记录 `CONNECT console.cma.test:443 HTTP/1.1`；它只解析 HTTP/1.1 CONNECT 并透传 TCP 字节，不解析 TLS 内的 HTTP/2。1000 次断线重连全部经该代理完成，说明代理无需支持 HTTP/2。
- 代理拒绝 CONNECT（405/407 等非 200）时节点拨号失败并记录 `proxy CONNECT ... rejected: status ...`，按指数退避重试，不降级到 HTTP/1.1；由 `TestDialViaProxyConnectRejected`、`TestDialViaProxyAuthRejected` 覆盖。

## 4. 复现命令

```bash
bash deploy/test/t0-06/up.sh
bash deploy/test/t0-06/run-loadtest.sh
bash deploy/test/t0-06/run-experiments.sh
bash deploy/test/t0-06/down.sh
```

## 5. 其他自动化验证

- `cd node && go test -race -count=1 ./...`：通过；`go test -cover ./internal/session/`：语句覆盖率 88.4%。
- `cd server && mvn -B clean verify`：通过（cma-node-gateway 38 个测试；domain 行覆盖率 100%、app 100%、infra 82.2% ~ 100%）。
- `make lint`、`golangci-lint run`：通过；`helm template`：通过；Trivy v0.70.0 fs（HIGH/CRITICAL，ignore-unfixed）：无新增。
