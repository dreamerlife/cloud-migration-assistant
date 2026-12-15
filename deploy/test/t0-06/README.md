# T0-06 节点长连接验证环境

仅用于 T0-06 / ADR-09 的技术验证，不属于生产部署（生产 compose 见 `deploy/compose/`）。

## 拓扑

```
node（Go sessionverify / 采集节点）
  └─ toxiproxy :18888（TCP 链路层代理，用于注入网络抖动）
       └─ tinyproxy :8888（HTTP/1.1 CONNECT 代理，仅透传 TCP，不理解 HTTP/2）
            └─ nginx stream :443（负载均衡，TLS 直通）
                 └─ console :9090（gRPC 服务端，mTLS，TLS 1.2+）
```

另有两个实验用变体（compose profile `experiments`）：

- `lb-terminate`（别名 `console-term.cma.test`）：在 nginx HTTP 层终止客户端 mTLS，再以 `lb-client` 证书经 `grpc_pass grpcs://` 重新连到控制台；
- `lb-idle`（别名 `console-idle.cma.test`，:443 指向心跳 30 秒控制台，:8443 指向心跳 5 秒的 `console-fast`）：`proxy_timeout 10s`，用于观察负载均衡空闲超时与心跳间隔的关系。

## 复现

前置：Docker、Go（≥ 1.26）、OpenSSL、JDK/Maven（用于打包控制台 jar 与镜像）。

```bash
# 启动并在控制台就绪后返回（首次会构建 cma-t006-console 镜像）
bash deploy/test/t0-06/up.sh

# 1000 次断线重连压测（10 并发节点 × 100 轮；结果写入 node/test/results/t0-06-loadtest.json/.log）
bash deploy/test/t0-06/run-loadtest.sh

# 补充实验（TLS 终止、负载均衡空闲超时；结果写入 node/test/results/t0-06-*.json/.log）
bash deploy/test/t0-06/run-experiments.sh

# 清理（含数据卷）
bash deploy/test/t0-06/down.sh
```

`certs/` 由 `gen-certs.sh` 生成（自签 CA、服务端证书、节点客户端证书、LB 客户端证书），已列入 `.gitignore`，不入库。

## 故障注入比例（压测）

每 10 轮为一组（每轮 10 个并发节点各断线一次 = 10 个恢复事件），10 组共 100 轮 / 1000 个事件：

| 故障类型 | 注入方式 | 轮数 | 断线事件数 | 比例 |
|---|---|---|---|---|
| 断负载均衡 | `docker compose restart lb`（nginx） | 30 | 300 | 30% |
| 断代理 | `docker compose restart proxy`（tinyproxy） | 30 | 300 | 30% |
| 网络抖动 | `docker compose restart toxiproxy`（并重建 TCP 路由） | 30 | 300 | 30% |
| 重启控制台 | `docker compose restart console` | 10 | 100 | 10% |

每次断线记录节点检测到连接断开到重新完成 Hello/Welcome 握手的恢复耗时，以及单轮从注入故障到 10 个节点全部恢复的耗时；统计成功率、P50、P95、最大值与按故障类型分组统计。

## 文件

| 文件 | 说明 |
|---|---|
| `docker-compose.yml` | 验证环境：PostgreSQL、Redis、MinIO、console、console-fast、nginx（直通/终止/空闲超时）、tinyproxy、toxiproxy |
| `configs/` | nginx 与 tinyproxy 配置 |
| `gen-certs.sh` | 生成验证用自签证书 |
| `up.sh` / `down.sh` | 启动（等待控制台可用）/ 清理 |
| `run-loadtest.sh` | 1000 次断线重连压测 |
| `run-experiments.sh` | TLS 终止与空闲超时实验 |
| `node/test/sessionverify/main.go` | 压测与实验工具（load / probe / idle / termination 模式） |
| `node/test/results/` | 结果 JSON 与日志 |
| `docs/adr/attachments/ADR-09-verification.md` | 结果汇总与结论 |
