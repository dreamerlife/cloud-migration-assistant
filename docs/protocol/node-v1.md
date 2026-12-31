# 节点协议（cma.node.v1）

> 以 `proto/cma/node/v1/node.proto` 为准；协议变更时同步更新本文档。字段只追加、不改编号，控制台兼容当前与上一个协议版本。

## 1. 服务

| 服务 | 方法 | 方向 | 传输 |
|---|---|---|---|
| NodeService | Connect（双向流） | 节点 → 控制台 | gRPC over mTLS，TCP 443 |
| AgentService | Enroll（一元）/ Report（客户端流） | Agent → 采集节点 | gRPC over TLS / mTLS，TCP 8443 |

## 2. 会话流程

```
节点 ── Hello(node_id, mode, version, protocols) ──► 控制台
节点 ◄── Welcome(protocol, heartbeat_seconds) ─── 控制台
节点 ── Heartbeat（seq = 0）立即发送一次，此后每 heartbeat_seconds（默认 30 秒） ──► 控制台（90 秒未收到任何上行消息判定离线）
节点 ── TaskEvent / HostBatch / MetricBatch / ... (seq > 0) ──► 控制台
节点 ◄── Ack(seq) ── 控制台（按 seq 幂等写入，节点收到 Ack 后从本地队列删除）
节点 ◄── CollectTask / MigrationTask / TaskControl ── 控制台
节点 ── CertRenewRequest（seq = 0）──► 控制台
节点 ◄── CertRenewResponse(certificate_pem, ca_certificate_pem, expires_at) ── 控制台
```

握手与流控制（T0-06，ADR-09）：

- 首条消息必须是 `Hello`，`node_id` 必填，否则关闭流并返回 `INVALID_ARGUMENT`；同一流上重复发送 `Hello` 同样返回 `INVALID_ARGUMENT`。
- 控制台按服务端优先级在 `Hello.protocols` 中选择共同支持的协议，返回 `Welcome`；无共同版本返回 `FAILED_PRECONDITION`。当前版本 `cma.node.v1`。
- `Welcome.heartbeat_seconds` 为心跳间隔；控制台 90 秒未收到心跳或任何上行消息判定节点离线。
- 同一 `node_id` 建立新流时，控制台以 `ABORTED` 关闭旧流并替换会话（单节点单活跃流）。
- 节点与控制台之间的 gRPC 连接必须使用 mTLS（TLS 1.2+）；无客户端证书的连接被拒绝（`UNAUTHENTICATED` 或 TLS 握手失败）。
- 节点断线后指数退避重连：初始 1 秒、上限 30 秒，完成一次握手后重置。节点配置 `https_proxy` 时经 HTTP CONNECT 隧道建立 TLS 连接（`http://[user:pass@]host:port`，支持 Basic 认证）。

### 序号语义（T1-09）

序号只用于**需要断连续传的业务上报**（`TaskEvent`、`HostBatch`、`MetricBatch`、`ConnectionBatch`、`AuditBatch`、`MigrationProgress`）：

| 消息 | `seq` | 控制台行为 |
|---|---|---|
| `Hello` | 0 | 不入账本、不回复 Ack |
| `Heartbeat` | 0 | 不入账本、不回复 Ack；仅刷新 `last_seen` 与在线状态 |
| `CertRenewRequest` | 0 | 不入账本、不回复 Ack；回复 `CertRenewResponse` |
| `CredentialResponse` | 0 | 不入账本、不回复 Ack；控制台据此完成等待中的凭据请求（T2-01） |
| `AgentEnrollRequest` | 0 | 不入账本、不回复 Ack；控制台校验安装令牌并回复 `AgentEnrollResponse`（T3-03） |
| 业务上报 | > 0 | 首次入账才分发处理器并回复 `Ack(seq)`；重复序号仍回复 Ack 但跳过业务处理 |

- **序号必须跨连接、跨重启单调递增。** 控制台按 `(node_id, seq)` 记账并保留 14 天；节点重连后若序号归零，后续上报会被判为重复序号而**静默丢弃**（控制台仍回复 Ack，节点无法察觉）。序号由节点本地 SQLite 队列在入队时持久化分配（T1-10），水位独立于队列内容，队列清空或节点重启后仍继续递增。
- 心跳与续签请求不带序号，因此不占用上报序号空间，也不写入 `node_upload` 账本（否则每节点 14 天约 4 万行）。
- 链路活性由 gRPC keepalive（HTTP/2 PING，30 秒）保障，不再依赖心跳 Ack。

### 证书续签（T1-08、T1-09）

节点在证书到期前 30 天内，通过已建立的 mTLS 流提交 `CertRenewRequest`（`seq = 0`）；控制台用内置 CA 签发新证书（有效期 1 年）。

- 节点在本地生成**新的**密钥对与 CSR，私钥不离开节点；旧私钥在收到响应并写盘成功后才被替换。
- 节点收到 `CertRenewResponse` 后依次校验：证书与新私钥配对、证书由响应中的 CA 签发、证书 CN 等于自身节点标识；任一步失败都不改动磁盘上的现有证书，保持连接并在下一周期重试。
- 写盘成功后节点**立即断开重连**，用新证书重新握手，以便当场验证新证书可用。
- `ca_certificate_pem` 用于 CA 轮换：节点把它与本地现有 CA 合并去重后写盘，轮换期间同时信任新旧两条链。

### 凭据流转（T2-01）

控制台不保存凭据明文。录入或删除凭据时，控制台在请求内存中通过已建立的 mTLS 流下发：

```
控制台 ── CredentialStoreRequest(request_id, alias, type, username, secret, passphrase, auto_delete, credential_version) ──► 节点
控制台 ◄── CredentialResponse(request_id, alias, action="store", ok, error, stored_version) ── 节点（seq = 0）
控制台 ── CredentialDeleteRequest(request_id, alias, expected_version) ──► 节点
控制台 ◄── CredentialResponse(request_id, alias, action="delete", ok, error) ── 节点（seq = 0）
```

- 节点收到请求后用 vault（AES-256-GCM、主密钥 0600）加密保存或删除，并回传 `CredentialResponse`；`error` 只包含失败原因，不含任何凭据值。
- `CredentialResponse` 不占用业务上报序号（`seq = 0`），不入 `node_upload` 账本，控制台不回复 Ack；控制台按 `request_id` 关联等待中的请求，超时（默认 5 秒）或 `ok = false` 返回 `50303`，节点离线返回 `50301`。
- `secret` 为 UTF-8 字节（密码或私钥 PEM），`passphrase` 为可选私钥口令；两者只在控制台请求内存、mTLS 流与节点 vault 密文中存在。

- A-00 每次录入由控制台生成新版本。新节点在密文中保存该版本，保存成功回显 `stored_version`。非空回显不符按 `50303` 处理。旧节点不回显时仍以控制台版本保护异步清理，删除请求的 vault 预期版本留空，兼容尚无版本的旧密文。新节点在同一把锁内检查版本和删除，版本不同保留现有密文，别名已不存在时幂等确认。
- 任务无版本绑定时不按别名异步删除。只清理已完成单次任务绑定的主凭据版本，使用中或已被覆盖的别名不删除。持续任务及其全部跳板禁止自动删除。

### Agent 上报（T3-01）

Agent 主动向采集节点 TCP 8443 建立出向 gRPC 连接：首次使用安装令牌调用 `AgentService.Enroll` 换取客户端证书（私钥不离开 Agent 主机），随后使用 mTLS 调用 `AgentService.Report`（客户端流）上报；每次上报建立一个流，流结束后关闭，断线按指数退避重连（1 秒 → 30 秒）。

```
Agent ── AgentReport(capabilities) ──► 采集节点（首次成功上报携带能力）
Agent ── AgentReport(metrics, connections) ──► 采集节点（10 秒采样周期）
Agent ── AgentReport(host_payload_json) ──► 采集节点（配置项，默认 5 分钟）
Agent ◄── AgentAck(ok, control_action, control_id, instance_id, expires_at, message) ── 采集节点
Agent ── AgentReport(instance_id, control_result) ──► 采集节点（带回控制指令执行结果）
```

- **有界缓冲**：Agent 侧内存队列默认 512 批（`--max-queue`），按 10 秒采样周期约可保留 85 分钟已采样未确认数据，满时丢弃最旧批次并计数，保证内存 ≤ 100 MB；建连、建流、发送或 Ack 失败时全部未确认批次按原顺序放回队列前端等待重试，能力标记保持未发送状态等待重试。
- **断点补采（T3-14）**：断网恢复后 Agent 按原始时间戳顺序重发未确认的指标报告；采集节点对早于当前时间 30 秒以上的历史指标走聚合器 `Backfill`（回溯窗口 90 分钟），仍处于开放窗口的分钟桶合并进活跃桶；命中保留窗口内的已封口分钟桶时，与已入库的累计值逐条按观测指纹去重后合并再以原始时间戳补报 `MetricBatch`（不覆盖已有均值/峰值造成统计失真）。超过 90 分钟或控制台侧连续无数据超过 1 小时的时段记入 `metric_gap` 供前端标灰。
- **能力字段**：`AgentCapabilities` 随首次成功上报发送，包含系统/架构/内核、`mode`（`ebpf+poll` 或 `poll`）、`fallback` 与 `fallback_reason`、eBPF/sock_diag/proc_net 可用性及资源上限；控制台按 `fallback=true` 在主机标记「依赖不完整」（T3-03 落库）。
- **指标**：`MetricPoint` 的 `metric` 取 `cpu` / `mem` / `disk_iops_r` / `disk_iops_w` / `disk_bps_r` / `disk_bps_w` / `disk_used` / `net_rx` / `net_tx`，Agent 10 秒采样一次、无代理 60 秒采样一次；原始样本上报时 `avg = max = 瞬时值`，由节点侧聚合器（T3-11，`node/internal/aggregator`）按主机与 UTC 分钟桶对齐计算 `avg` / `max` 后，经 `MetricBatch`（每批 ≤ 5000 点）通过本地队列以 `seq > 0` 上报。聚合器对乱序/迟到样本设置 30 秒宽限期、90 分钟最老回溯丢弃（T3-14 断点补采窗口）、活跃桶上限（默认 20000）淘汰与入队失败重试上限（默认 50000 点）；节点关闭时优雅刷新当前所有分钟桶。聚合器分钟桶（未封口/已封口累计值、已吸收观测指纹）与水位持久化到 `upload.db` 的 `metric_open_bucket` 表：未封口桶随样本增量保存，封口入队（`MetricBatch` 分配 `seq`）、桶状态更新与水位推进在同一 SQLite 事务提交；异常退出重启后恢复未封口桶并封口上报，已入队消息按原序号续传，重启重放或 Agent 重发的同一观测按指纹幂等去重。
- **连接**：Linux TCP（`/proc/net/tcp{,6}` + `sock_diag` + eBPF 短连接）与已连接状态的 UDP（`/proc/net/udp{,6}`）；`process` 为进程名、`process_args` 为 `/proc/<pid>/cmdline` 启动参数，`protocol` 为 `tcp` / `tcp6` / `udp` / `udp6`；进程信息由 eBPF 事件的进程 ID（tgid）或 socket inode 反查 `/proc/<pid>/fd` 得到。
- **配置项**：`host_payload_json` 按平台复用 Linux 或 Windows 的采集 payload 合同（PRD 3.2.1 六类配置项），`source = agent`；由 Agent 本机经同一只读白名单执行并解析，缺失命令记入 `gaps`。
- **远程控制**：`AgentAck.control_action` 取 `stop`（停止采集并退出）或 `uninstall`（停止并清理工作目录/证书与已注册服务）；`control_id` 为控制台生成的指令标识（用于去重与结果反馈），`instance_id` 为指令绑定的 Agent 安装实例（`AgentReport.instance_id`；重新安装后生成新值），`issued_at` / `expires_at` 为有效期（默认 120 秒）。Agent 仅执行目标实例匹配、未过期且未执行过的指令，执行后经 `AgentReport.control_result` 回传结果；过期指令回传失败原因且不执行。
- **Windows**：原生 x86_64 Agent 上报 `poll`、`fallback=true`、`windows_no_ebpf`。TCP 取自系统连接表。UDP 由已有的安全审计事件 5156 与本机端点及 PID 核对，未观测到有效远端时报告 `gaps[].item=udp_remote`，不伪造远端。入库按传输协议将 `udp6` 归为 `udp`。配置沿用 Windows 字段，来源为 `agent`。系统、进程、TCP 和 UDP 等字段可独立上报，查询超时保留成功项。进程用户不可用记 `process_owner`，系统、TCP、UDP 查询缺失分别记 `os`、`tcp`、`udp`。TCP 状态兼容数字枚举和文本，`2` 与 `Listen` 均为监听。

### Agent 安装流程（T3-02）

控制台 `POST /projects/{projectId}/agents/install-tokens` 生成 7 天有效的安装令牌（库中只存 SHA-256 摘要）与一键安装命令；`POST /projects/{projectId}/agents/deploy` 创建 `method = agent` 的 `CollectTask`（随 `CollectTask.install_token` 下发令牌）并针对已知的 PRD 3.2.2 不支持主机创建无代理回退任务。

```
控制台 ── CollectTask(method=agent, items=[agent_install, capabilities_probe], install_token) ──► 节点
节点 ── SSH/WinRM 连接目标主机 ──► 探测 OS/架构（只读白名单命令）
节点 ── 支持：Linux 经 SSH 执行 install.sh，Windows 经 WinRM 调用 install.ps1 并等待本次启动的首次 Report 确认
节点 ── 安装后执行 `<agent_path> --capabilities` 解析能力 ──► AgentInstallBatch(installed, mode, fallback, fallback_reason)
节点 ── 不支持（CentOS 6/RHEL 6/Windows Server 2008 R2 及更早、2012 非 R2/32 位/非 x64 Windows）──► AgentInstallBatch(skipped_agentless, reason)
控制台 ── 收到 installed：写 host.agent_mode/agent_fallback，回退时 flags 追加「依赖不完整」
控制台 ── 收到 skipped_agentless：自动创建无代理采集回退任务（method 按凭据类型取 ssh/winrm）并写审计
```

- 节点按 vault 凭据类型选择传输通道：`winrm_password` 走 WinRM（T2-05），其余走 SSH（T2-03，支持 T2-04 多级跳板机）。
- 控制台按平台独立分发安装脚本。Linux 使用 `install.sh` 与 systemd。Windows 使用 `install.ps1` 与 SCM 服务 `CmaAgent`，仅允许受信任的 HTTPS，校验脚本和 CA 响应头 `X-Content-SHA256` 及 EXE 的 `.sha256`。WinRM 令牌经标准输入传递，不进入命令行。
- Windows 仅当服务进程收到首次成功 Report 回执、安装程序确认进程身份、节点验证能力为 Windows x86_64 轮询回退时才返回 `installed`。该结果只代表本次安装，不能替代持续在线判定。缺失或矛盾的能力不能默认为 eBPF。
- 安装与能力探测异常只上报固定动作、结构化原因或退出码，禁止透传可能回显令牌的远端错误。任务失败详情按 UTF-8 字符边界限制为 300 字节。终态入队最多尝试 3 次，持续失败保留已有检查点并告警，取消任务保留检查点。
- 节点执行安装动作与 `--capabilities` 探测时生成 `AuditEntry`（命令中令牌以 `***` 脱敏）随 `AuditBatch` 上报；`result` 取 `ok` / `error`。
- `AgentInstallBatch` 按 `(node_id, seq)` 幂等入账；重复序号不重复创建回退任务。

### Agent 换证与接入流程（T3-03）

```
Agent ── Enroll(AgentEnrollRequest{request_id, token, csr_pem, host_ip, hostname}) ──► 采集节点 :8443（TLS 服务端认证，无需客户端证书）
采集节点 ── NodeMessage.agent_enroll_request（seq=0）──► 控制台（节点 mTLS 长连接）
控制台：校验并消耗安装令牌（SHA-256 摘要、7 天有效期、次数、项目/节点归属）→ 内置 CA 签发 CN=agent:<host_ip> 客户端证书
控制台 ── ConsoleMessage.agent_enroll_response ──► 采集节点 ── AgentEnrollResponse ──► Agent
Agent 写入 agent.crt/agent.key 后 ── mTLS AgentService.Report（CN 必须为 agent:<host_ip> 且与 host_ip 一致）──► 采集节点
```

- 采集节点 `AgentService` 监听 `agent_listen`（默认 `:8443`），TLS 配置为 `VerifyClientCertIfGiven`：`Enroll` 允许不带客户端证书，`Report` 在处理器内强制要求已校验的客户端证书（CN 必须以 `agent:` 开头且与上报 `host_ip` 一致）；无证书、伪造 CA 或过期证书均被拒绝（`UNAUTHENTICATED` 或 TLS 握手失败）。
- 安装令牌只经 Agent 内存 → 节点内存/mTLS 流 → 控制台，不写节点磁盘与日志；节点在等待控制台响应期间按 `request_id` 关联，超时 15 秒返回 `UNAVAILABLE`。
- `Report` 数据转发：`host_payload_json` 与 `capabilities` 合并为 `HostBatch(source=agent)`（回退 `mode=poll`/`fallback=true` 时写入 `agent_capabilities` 与 `flags=["依赖不完整"]`，控制台落库 `host.agent_mode/agent_fallback` 与标记）；`connections` 转 `ConnectionBatch`；`metrics` 交给节点侧聚合器（T3-11，按 UTC 分钟桶计算 avg/max、≤5000 点/批，历史样本走 `Backfill` 补采）后经本地队列转发 `MetricBatch`。所有业务消息经节点本地 SQLite 队列分配 `seq > 0`，断连缓存、重连续传。
- 控制台从 `HostBatch` 中 `source=agent` 的 `HostRecord.ip` 和已认证的采集节点身份记录控制地址与所属节点。公网 IP 匹配到云主机后，主机仍保留私网 IP。下发前核对上报地址仍属于该主机，按上报原文匹配节点上的实例。尚未建立绑定时拒绝下发。
- 运行中的已安装 Agent 也可通过 `MetricBatch` 补齐或更新控制绑定。按租户和项目先匹配主 IP，再匹配唯一的云侧公网 IP。仅使用 `source=agent`、无 `sampling_id` 且时间在服务端当前时间前 120 秒至后 60 秒的开区间内的指标，每批每台主机只采用最新有效时间。指标不产生主机快照，不更新配置上报时间或安装状态。控制绑定无需重装或重签证书。
- `AgentAck.control_action` 支持节点向指定 `host_ip` 下发 `stop` / `uninstall`（`QueueControl`）：控制台 `POST /projects/{projectId}/agents/control` 生成 `control_id` 与有效期（默认 120 秒）后，经 `ConsoleMessage.agent_control_request` 仅下发到绑定的在线采集节点；节点只对当前活跃（90 秒内有上报）的 Agent 实例绑定并保留待执行指令，Agent 下一次上报的 Ack 返回并携带 `control_id` / `instance_id` / `expires_at`。实例变化（重新安装）、指令过期或被同主机新指令覆盖时旧指令失效且不会作用于新实例。`stop` 停止采集并禁用服务，`uninstall` 清理服务单元、配置目录（证书/私钥/令牌）、`install-*` 回滚备份、工作目录与程序目录后退出；Agent 通过 `AgentReport.control_result` 回传执行结果，采集节点转发 `NodeMessage.agent_control_result`（`seq > 0`）由控制台按租户、项目、指令、采集节点及上报地址核对后记录；指令下发成功仅记为 `issued`，不等于执行成功。
- 信任根：Agent 通过控制台 `GET /api/v1/public/agents/ca.crt` 获取 CA 证书（Linux 默认写入 `/etc/cma-agent/ca.crt`，Windows 默认写入 `%ProgramData%\CmaAgent\ca.crt`），用于校验采集节点服务端证书与换证返回的客户端证书链；节点服务端证书沿用节点自身证书（CN=node_id、无 SAN），因此 Agent 按 CA 链校验证书而不做主机名校验。


## 3. 消息

### NodeMessage

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| hello | `Hello` | 1 | — |
| heartbeat | `Heartbeat` | 2 | — |
| task_event | `TaskEvent` | 3 | — |
| host_batch | `HostBatch` | 4 | — |
| metric_batch | `MetricBatch` | 5 | — |
| connection_batch | `ConnectionBatch` | 6 | — |
| audit_batch | `AuditBatch` | 7 | — |
| migration_progress | `MigrationProgress` | 8 | — |
| cert_renew_request | `CertRenewRequest` | 9 | 证书续签（T1-08）：提交 CSR，私钥不离开节点；`seq` 必须为 0 |
| credential_response | `CredentialResponse` | 10 | 凭据保存/删除确认（T2-01）：`seq` 必须为 0，不入上报账本 |
| agent_install_batch | `AgentInstallBatch` | 11 | Agent 安装结果与能力探测上报（T3-02），业务上报 `seq > 0` |
| agent_enroll_request | `AgentEnrollRequest` | 12 | Agent 安装令牌换证请求（T3-03）：由采集节点转发控制台，`seq = 0`，不入账本 |
| sampling_report | `SamplingReport` | 13 | 逐主机采样状态，须协商能力且 `seq > 0` |
| agent_control_result | `AgentControlResult` | 16 | Agent 控制指令执行结果（B-04），业务上报 `seq > 0` |
| seq | `uint64` | 15 | 断连续传序号，仅业务上报携带且必须 > 0；握手、心跳、续签请求、凭据确认与 Agent 换证请求均为 0 |

### ConsoleMessage

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| welcome | `Welcome` | 1 | — |
| collect_task | `CollectTask` | 2 | — |
| migration_task | `MigrationTask` | 3 | — |
| task_control | `TaskControl` | 4 | — |
| ack | `Ack` | 5 | — |
| cert_renew_response | `CertRenewResponse` | 6 | 证书续签结果（T1-08） |
| credential_store_request | `CredentialStoreRequest` | 7 | 凭据保存请求（T2-01），明文只在内存与 mTLS 流中 |
| credential_delete_request | `CredentialDeleteRequest` | 8 | 凭据删除请求（T2-01） |
| agent_enroll_response | `AgentEnrollResponse` | 9 | Agent 换证结果（T3-03）：控制台返回签发证书与 CA 证书 |
| agent_control_request | `AgentControlRequest` | 10 | Agent 远程控制（T3-01、T3-03、B-04）：`host_ip` + `action`（stop / uninstall）+ `control_id` + `issued_at` + `expires_at`。节点绑定到该主机当前活跃 Agent 实例（`instance_id`）后由 Agent 下次上报 Ack 返回；实例变化、过期或被新指令覆盖即失效 |

### CertRenewRequest / CertRenewResponse

节点在证书到期前 30 天，通过已建立的 mTLS 流提交 CSR；控制台用内置 CA 签发新证书（有效期 1 年）。续签请求不带序号（`seq = 0`），不写入上报账本。

| 消息 | 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|---|
| CertRenewRequest | csr_pem | `string` | 1 | PKCS#10 CSR（PEM） |
| CertRenewResponse | certificate_pem | `string` | 1 | 节点证书（PEM） |
| CertRenewResponse | ca_certificate_pem | `string` | 2 | CA 证书链（PEM），便于节点轮换 CA |
| CertRenewResponse | expires_at | `int64` | 3 | 证书到期时间（Unix 秒） |

### CredentialStoreRequest / CredentialDeleteRequest / CredentialResponse

凭据流转消息（T2-01）：控制台只在内存中经 mTLS 流下发凭据，节点 vault 加密保存后确认。

| 消息 | 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|---|
| CredentialStoreRequest | request_id | `string` | 1 | 请求标识，响应原样返回 |
| CredentialStoreRequest | alias | `string` | 2 | 凭据别名（项目内唯一） |
| CredentialStoreRequest | type | `string` | 3 | `ssh_password` / `ssh_key` / `winrm_password` / `cloud_ak_sk`（T3-04，`username`=AccessKey、`secret`=SecretKey） |
| CredentialStoreRequest | username | `string` | 4 | 登录用户名 |
| CredentialStoreRequest | secret | `bytes` | 5 | 明文密码或私钥（UTF-8），不落控制台 |
| CredentialStoreRequest | passphrase | `string` | 6 | 私钥口令（可选） |
| CredentialStoreRequest | auto_delete | `bool` | 7 | 任务完成后自动删除 |
| CredentialStoreRequest | credential_version | `string` | 8 | 控制台生成的不透明版本 |
| CredentialDeleteRequest | request_id | `string` | 1 | 请求标识 |
| CredentialDeleteRequest | alias | `string` | 2 | 凭据别名 |
| CredentialDeleteRequest | expected_version | `string` | 3 | 必须匹配 vault 内版本 |
| CredentialResponse | request_id | `string` | 1 | 对应请求标识 |
| CredentialResponse | alias | `string` | 2 | 凭据别名 |
| CredentialResponse | action | `string` | 3 | `store` / `delete` |
| CredentialResponse | ok | `bool` | 4 | 是否成功 |
| CredentialResponse | error | `string` | 5 | 失败原因（不含敏感值） |
| CredentialResponse | stored_version | `string` | 6 | 保存成功后回显持久化版本 |

### Hello

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| node_id | `string` | 1 | — |
| mode | `NodeMode` | 2 | — |
| version | `string` | 3 | — |
| protocols | `repeated string` | 4 | — |
| supports_sampling | `bool` | 5 | 节点声明支持逐主机授权采样，缺省关闭 |
| agent_advertise_addr | `optional string` | 6 | 节点显式指定或自动探测、与批量安装共用的 Agent 接入地址 `host:port`（内网 VIP / NAT / 公网 IP:8443），控制台校验格式后持久化并供一键安装命令按节点预填；未配置或旧节点不上报（空值不报错，保留控制台已有值） |

### Welcome

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| protocol | `string` | 1 | — |
| heartbeat_seconds | `int32` | 2 | — |
| sampling_negotiated | `bool` | 3 | 仅双方支持时开启，每次连接重新协商 |

### Heartbeat

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| ts | `int64` | 1 | — |
| running_tasks | `int32` | 2 | — |

### Ack

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| seq | `uint64` | 1 | — |

### CollectTask

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| project_id | `string` | 2 | — |
| method | `string` | 3 | ssh / winrm / agent / cloud_api / offline |
| targets | `repeated string` | 4 | IP / CIDR / 主机名，单任务 ≤ 500 |
| credential_alias | `string` | 5 | 凭据只保存在节点 |
| jump_hosts | `repeated JumpHost` | 6 | — |
| items | `repeated string` | 7 | — |
| perf_days | `int32` | 8 | 7 / 14 / 30 |
| concurrency | `int32` | 9 | 默认 50，节点上限 200（超出按上限执行，T2-02） |
| operator | `string` | 10 | 任务发起人（用户标识 UUID），写入命令审计的 `operator`（T2-02） |
| install_token | `string` | 11 | Agent 安装令牌（T3-02）：仅 `method=agent` 任务携带，只在节点内存与 mTLS 流中流转，不写节点磁盘/日志，命令审计中脱敏 |
| sampling_enabled | `bool` | 12 | SSH / WinRM 持续采样意图，缺省关闭，不能单独启动作业 |

### JumpHost

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| address | `string` | 1 | 跳板机地址 `host` 或 `host:port`（默认 22），按数组顺序逐级建立隧道（T2-04） |
| credential_alias | `string` | 2 | 该级跳板机独立凭据别名（从节点 vault 读取） |

### 采集任务与命令审计（T2-02）

- 控制台经 `CollectTask` 下发任务；节点按 `method` 路由到采集器（`ssh` / `winrm` 由 T2-03 / T2-05 实现），并发默认 50、上限 200，单主机执行超时 30 秒；单台主机失败不影响其他主机。
- `TaskControl{ task_id, action: "cancel" }` 取消任务：节点取消未完成主机、关闭已建立连接并上报 `TaskEvent.status = cancelled`。
- 节点上报的消息（均 `seq > 0`，入本地 SQLite 队列，断连后按序续传，收到 `Ack` 后删除）：
  - `TaskEvent`：`status` 取 `running` / `completed` / `failed` / `cancelled`（与 T2-07 定稿的 `collect_task.status` 一致；控制台侧另有 `pending` 与归档产生的 `stopped`，不由节点上报），`percent` 为完成主机百分比，`failures` 为失败主机列表；`running` 事件不带 `failures`。
  - `HostBatch` / `ConnectionBatch`：每台主机完成后上报该主机的采集结果与连接记录。
  - `AuditBatch`：每台主机完成后上报该主机执行的命令审计。
- 每条命令执行前按 OS 精确比对白名单（禁止前缀、任意 shell、写操作与 `;|&$` 等元字符；sudo 仅 PRD 3.2.3 四条，见 `docs/delivery/whitelist.md`）。每条命令（含被拒绝的命令）生成 `AuditEntry{ host, command, operator, ts, result }`，`result` 取 `ok` / `denied` / `error` / `timeout`；控制台写入 `audit_log` 动作 `COLLECT_COMMAND`，操作人取 `CollectTask.operator`（无法解析时退回节点标识），时间为命令执行时间。
- `HostFailure.reason` 定稿六类（PRD D-08，T2-06）：`credential_invalid` / `network_unreachable` / `connect_timeout` / `permission_denied` / `winrm_disabled` / `os_unsupported`；仅无法识别的内部错误回落 `unknown`（不驱动业务分支）；任务取消不写入 `failures`（由 `TaskEvent.status = cancelled` 表达）。采集器在传输边界把库错误映射为结构化原因码，executor 与重试/续跑逻辑只读取原因码与错误类型，不解析错误字符串。
- 失败处理与续跑（T2-06）：节点把任务检查点持久化到 `data_dir/upload.db` 的 `task_checkpoint` 表（`task_id`、已成功完成并已入队上报的主机列表、更新时间）；同一 `task_id` 中断后重新下发时跳过已完成主机、继续未完成主机（不重复成功主机）；任务取消保留检查点，任务完成/失败后删除检查点；只重试失败主机由控制台按失败主机列表创建新任务（节点提供 `FailedTargets`/`RetryTask` 确定性范围），成功主机不重复采集；单主机 30 秒超时、并发 50/上限 200 与取消语义保持不变。

### 控制台侧采集任务流程（T2-07）

- 控制台创建任务时解析并去重目标（IP / CIDR / 主机名，展开去重后 ≤ 500），写入 `collect_task`（初始 `pending`），随后经项目在线采集节点的 mTLS 长连接下发 `CollectTask`；`operator` 为创建任务的用户标识（UUID），用于 `AuditBatch` 命令审计。节点离线返回 `50301` 且不保留任务记录。
- 控制台用 `(node_id, seq)` 幂等接收 `TaskEvent`。仅非终态任务可更新配置进度，迟到回报不能覆盖已提交终态。单次任务的 `completed` 提交后按上方凭据规则异步清理，失败、取消与归档停止均不清理。
- 重试失败主机：控制台按原任务 `failures` 中不重复的 `target` 创建新任务（新 `task_id`、`retryOf` 指向原任务），复用原选项下发；成功主机不重复采集。取消：控制台下发 `TaskControl{ task_id, action: "cancel" }` 并把任务置为 `cancelled`。
- `HostBatch` / `ConnectionBatch` 按 `(node_id, seq)` 幂等落库并做多来源合并（T2-08，D-04）：同一项目内按 IP 合并，IP 为空（或非 IP 字面量）按主机名匹配；字段按来源优先级 `agent` > `ssh` / `winrm`（无代理）> `cloud_api` > `import` 取值，逐字段来源记录在 `host.field_sources`，贡献过的来源记录在 `host.sources`（按优先级排序）；每个来源的原始结果追加到 `host_snapshot`。`HostRecord.source` 必须是上述五种枚举之一，未知来源、非法 payload 或既无 IP 又无主机名的记录被忽略并记录日志；`ConnectionBatch` 按项目与源 IP 解析源主机后按 `(project_id, src_host, dst_ip, dst_port)` 去重合并。已归档项目的上报一律拒绝（`40302`），不写入且回滚序号账本。
- 节点侧任务结果经本地队列入队（`seq > 0`）；在线期间入队即唤醒续传协程发送，断连期间缓存并在下次握手成功后按序号续传（收到 `Ack` 删除），控制台按 `(node_id, seq)` 幂等处理。

### TaskEvent

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| status | `string` | 2 | — |
| percent | `int32` | 3 | — |
| failures | `repeated HostFailure` | 4 | — |

### HostFailure

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| target | `string` | 1 | — |
| reason | `string` | 2 | — |
| detail | `string` | 3 | — |

### HostBatch

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| hosts | `repeated HostRecord` | 2 | — |

### HostRecord

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| ip | `string` | 1 | — |
| hostname | `string` | 2 | — |
| source | `string` | 3 | `ssh` / `winrm` / `agent` / `cloud_api` / `import` |
| payload_json | `bytes` | 4 | 结构化采集结果（见下） |
| collected_at | `int64` | 5 | — |

**主机来源枚举与合并规则（T2-08，D-04 / 架构 6.4）**：

- 来源统一枚举与字段取值优先级（数值越小优先级越高）：`agent`（1）> `ssh` / `winrm`（2，无代理）> `cloud_api`（3）> `import`（4）。
- 匹配合并：云 API 主机优先按 payload `cloud.provider + cloud.region + cloud.instance_id` 匹配已有主机（云端修改 VPC/IP/主机名后仍更新同一记录，并刷新 IP、主机名、OS、规格等已有字段），未命中再回退按 IP 精确匹配，仍未命中时按云侧公网地址（`host.public_ips`）辅助匹配（命中时私网 IP 保持主机身份，公网目标地址仅记入快照）；其余来源及无实例身份的云记录在同一项目内按 IP 精确 → 公网地址 → 主机名顺序合并，IP 为空（或非 IP 字面量）按主机名匹配（主机名大小写不敏感，统一小写并去掉末尾点）。先以无 IP 主机名入库的记录（如导入清单）在后续带 IP 的同名记录到达时补齐 IP，合并为同一条主机记录；目标 IP 已被项目内其他主机占用时保留现有主机原 IP 并记录告警（不因唯一约束冲突回滚整批上报）；同一公网地址挂在多台主机时取最近更新的一台并记录告警；不同项目或不同租户互不影响。
- 云侧公网地址：实例记录 `cloud.public_ips`（字符串数组，可选）携带该实例的 EIP 与固定公网 IP（四云实例采集均已包含），为空时省略该键。控制台仅以 `cloud_api` 快照整体刷新 `host.public_ips`（键缺失保持原值以兼容旧节点，空数组表示已解绑并清空），其余来源不修改；该列只读，用于跨网采集匹配与清单展示，`host.ip` 仍以私网 IP 为主身份。
- 字段映射：`hostname` ← `system.hostname`（缺失时取 `HostRecord.hostname`）、`os_name` ← `system.os_name`、`os_version` ← `system.os_version`、`vcpu` ← `resources.vcpu`、`mem_gb` ← `resources.mem_bytes` 按 GiB 四舍五入（至少 1）；`ip` 取记录 IP。未采集字段不覆盖已有值。
- 冲突与重复：高优先级来源覆盖低优先级来源并更新 `host.field_sources[field]`；低优先级来源不覆盖已有高优先级字段，但仍记入 `host.sources` 并保存原始快照；同来源再次采集刷新字段值；字段为空时由任意来源补齐；同一优先级的不同来源保持已有取值。`host_snapshot` 保留每个来源每次上报的原始 `payload`（`source` / `collected_at` / `payload`）。
- 云 API 二次同步清理：携带 `cloud_resources` 对象的批次视为该 `provider + region` 的完整快照；`cloud_errors` / `cloud.errors` 标记失败的资源类型（含 `instance`）不清理对应数据。完整快照中云上已不存在的 `cloud_resource` 资源按类型删除（`payload.source=customer_import` 的客户导入补齐资源保留；某类型本次返回空数组或采集失败时跳过该类型的陈旧清理）；已不存在的实例只要主机带本次厂商/地域 `cloud_api` 快照，无论是否同时有 `agent`/`ssh` 等来源或评估、人工调整、风险、采样数据，均连同全部关联数据一并删除（仍关联其他厂商/地域云实例的主机保留），写入 7 天删除墓碑屏蔽残留 Agent 上报重建主机（命中残留上报时滑动续期，仅云 API 重新创建主机时清除墓碑），主机最新 `cloud_api` 快照属于其他厂商/地域时保留，并清理旧版本因 IP 变化产生的重复主机；**实例采集失败或快照中没有任何实例时跳过陈旧主机清理**；自动清理写审计 `CLOUD_SYNC_RECONCILE`，被跳过的空结果清理记录告警日志。节点对成功采集但为空的资源集合输出空数组 `[]`，采集失败或未知保持 `null`。节点侧实例采集失败，或整份快照为空（无实例且各资源集合均为空）但存在采集错误时，本次同步按失败上报（失败详情包含按资源类型脱敏后的错误摘要），并逐项输出 `cloud sync resource error: ... kind=<kind> error=<redacted>` 与 `cloud sync warning: ... collected empty snapshot` 日志；部分资源类型失败但已采集到实例或其他资源时仍返回成功并在日志中记录失败项。对象存储桶的 `object_count` / `size_bytes` 未采集时为 `null`（JSON 省略），与真实 0 值区分；`created_at` 缺失/为零值时省略；`notes` 只写产品级缺失原因（如「对象数与容量未采集，需客户导入补齐」），不输出内部接口、FAQ 编号或“待实测”等过程文案。

**中间件与数据库识别（T2-09，D-10，PRD 3.2.5）**：控制台在主机上报落库后基于 `host_snapshot` 的 `software.processes` / `software.packages` / `software.services`、`network.listening_ports`、`storage.mounts` 识别 10 类中间件/数据库（`nginx`、`apache`、`tomcat`、`iis`、`mysql`、`postgresql`、`redis`、`oracle`、`sql_server`、`mongodb`）并推断主机角色（`database` / `cache` / `file` / `web` / `app`），结果写入 `host_middleware` 与 `host.roles`。识别数据源按来源优先级（`agent` > `ssh` / `winrm` > `cloud_api` > `import`）取首个含运行时清单的快照，同来源取最新，不跨快照累积陈旧结果；低优先级精简快照（如仅含主机名的导入清单）不会覆盖已有识别结果。版本从快照软件包/进程参数解析（Tomcat 支持 `-Dcatalina.version` 与 `catalina.base` 路径，Oracle 支持 `/product/<version>/` 安装路径），不额外执行版本命令；版本缺失时仍输出识别结果并标记 `versionSource = missing`。数据库/缓存类型需同时满足进程名与监听端口（MySQL 3306、PostgreSQL 5432、Redis 6379、Oracle 1521、SQL Server 1433、MongoDB 27017），端口不符不识别。

**Linux SSH 采集 payload_json 字段合同（T2-03）**：顶层固定包含 `schema_version`、`collected_at`（RFC3339）、`source`（`ssh`）、`system`（hostname、os_name、os_version、os_id、os_version_id、kernel、arch、cpu_model、timezone、ntp_servers、ntp_synced）、`resources`（vcpu、mem_bytes、disks、partitions）、`network`（interfaces、routes、dns_servers、listening_ports、connections）、`software`（packages、processes、services、autostart、scheduled_tasks）、`storage`（mounts，仅 NFS/SMB/CIFS）、`web`（nginx/apache 配置可用性、server_names、listen、certificates）、`certificates`（source、path、domains、subject、not_after）、`gaps`（item、reason：命令不可用/权限不足等缺失标记）；字段供 T2-08 合并与 T2-09 中间件/数据库识别复用。快照测试覆盖 CentOS 7、RHEL 8、Ubuntu 22.04、openEuler 22.03（`node/internal/collectors/linux/testdata/`）。

**Windows WinRM 采集 payload_json 字段合同（T2-05）**：顶层键与 Linux 完全一致（`schema_version`、`collected_at`、`source = winrm`、`system`、`resources`、`network`、`software`、`storage`、`web`、`certificates`、`gaps`），便于 T2-08 合并与 T2-09 识别复用。Windows 差异：`system.os_id = windows`、`os_version = Version`、`os_version_id = BuildNumber`、`arch = amd64 | 386`；`resources.disks` 来自 `Win32_DiskDrive`，`partitions` 来自 `Win32_LogicalDisk`（盘符，如 `C:`）；`software.packages` 来自卸载注册表（`source = registry`，`arch = amd64 | x86`）、`services` 来自 `Win32_Service`、`autostart` 为 `StartMode = Auto` 的服务、`scheduled_tasks` 来自 `Get-ScheduledTask`（`source = TaskScheduler`）；`storage.mounts` 来自 `Get-SmbMapping`（`fstype = smb`）；`web` 为 `type = iis` 的条目（`server_names` 为 IIS 站点名，`listen` 为 SSL 绑定地址，`certificates` 为绑定指纹匹配的本机证书）；`certificates` 来自 `Cert:\LocalMachine\My`，域名取 SAN（`DnsNameList`）或主题 CN，到期时间统一 RFC3339；IIS 未安装时 `web[0].available = false` 不记 gap，此时 `certificates` 回退为本机证书列表。快照测试覆盖 Windows Server 2012 R2 / 2016 / 2019 / 2022（`node/internal/collectors/windows/testdata/`）。

### MetricBatch

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| points | `repeated MetricPoint` | 1 | 指标点；节点预聚合的 1 分钟指标每批 ≤ 5000 点，经本地队列 `seq > 0` 上报 |

### MetricPoint

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| host_ip | `string` | 1 | 主机 IP |
| metric | `string` | 2 | 标准化指标名（9 类：`cpu` / `mem` / `disk_iops_r` / `disk_iops_w` / `disk_bps_r` / `disk_bps_w` / `disk_used` / `net_rx` / `net_tx`） |
| ts | `int64` | 3 | 指标时间戳（Unix 秒）；节点预聚合指标为 UTC 分钟桶起点 |
| avg | `double` | 4 | 平均值（节点预聚合窗口均值；未聚合样本为瞬时值） |
| max | `double` | 5 | 最大值（节点预聚合窗口最大值；未聚合样本为瞬时值） |
| sampling_id | `string` | 6 | 无代理采样作业标识 |
| source | `string` | 7 | 采样来源，旧消息为空 |

### ConnectionBatch

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| items | `repeated Connection` | 1 | — |

### Connection

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| src_ip | `string` | 1 | — |
| dst_ip | `string` | 2 | — |
| dst_port | `int32` | 3 | — |
| process | `string` | 4 | — |
| first_seen | `int64` | 5 | — |
| last_seen | `int64` | 6 | — |
| count | `int64` | 7 | — |
| process_args | `repeated string` | 8 | 进程启动参数（T3-01 追加，`/proc/<pid>/cmdline`） |
| protocol | `string` | 9 | `tcp` / `tcp6` / `udp` / `udp6`（T3-01 追加） |

### AuditBatch

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| items | `repeated AuditEntry` | 1 | — |

### AuditEntry

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| host | `string` | 1 | — |
| command | `string` | 2 | — |
| operator | `string` | 3 | — |
| ts | `int64` | 4 | — |
| result | `string` | 5 | — |
| task_id | `string` | 6 | 关联采集任务 |
| sampling_id | `string` | 7 | 关联采样作业 |

### MigrationTask

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| type | `string` | 2 | — |
| spec_json | `bytes` | 3 | — |

### MigrationProgress

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| stage | `string` | 2 | — |
| done_bytes | `int64` | 3 | — |
| total_bytes | `int64` | 4 | — |
| rate_bps | `double` | 5 | — |
| failures | `int64` | 6 | — |
| lag_seconds | `int32` | 7 | — |

### TaskControl

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | — |
| action | `string` | 2 | pause / resume / cancel / sync / verify / start_sampling / stop_sampling |
| sampling | `SamplingControl` | 3 | 启动、续期或停止单个采样作业 |

### SamplingControl / SamplingReport（A-00）

A-00 定义消息格式与生命周期规则；A-03 实现节点调度、持久化与状态上报，并在 `Hello.supports_sampling` 声明能力；控制台状态处理由 A-04 接线，缺少上报处理器时不协商成功。未协商时照常接收单次配置任务，持续采样下发返回 `40901`。未经协商或缺少正序号的采样报告和带采样 ID 的指标在入账前拒绝。

| 消息 | 字段及编号 | 含义 |
|---|---|---|
| SamplingControl | sampling_id 1、revision 2、project_id 3、host_id 4 | 作业、正版本、项目及已合并主机，与 mTLS 节点归属一致 |
| SamplingControl | target 5、method 6、credential_alias 7、jump_hosts 8、credential_versions 9、operator 10 | 连接目标、方式、主别名、各级跳板、别名到版本映射和发起人。不传密码或私钥 |
| SamplingControl | started_at 11、expires_at 12、issued_at 13、authorized_until 14、stop_reason 15 | 固定周期、签发及授权截止，停止原因可为 manual / project_archived / agent_takeover |
| SamplingReport | sampling_id 1、revision 2、status 3、last_sampled_at 4、failure_count 5、failure_reason 6 | 实际状态、最近成功时间、连续失败次数和脱敏原因码 |

时间均为 UTC Unix 秒，截止时刻本身禁止采样。作业首次签发版本为 1，`authorized_until = min(issued_at + 5400, expires_at)`。在线满 30 分钟后可复核项目、主机、节点和凭据并续发新版。重发同版本、握手、重启或补传均不能续期。离线最长运行至最后有效签发后 90 分钟，届时进入 degraded 并暂停连接，固定周期到期进入 completed。7 天队列保留期独立计算。

例如，02:00 首次签发，03:30 授权失效。若 02:30 在线复核并成功签发版本 2，则该版本最晚 04:00 失效。若原周期 03:45 结束，最晚只能授权至 03:45。

首次 `start_sampling` 对应 pending，实际运行后上报 running，可恢复故障为 degraded，不可恢复为 failed。停止时递增版本并进入 stopping，控制台停止续期，节点收到指令立即停采。未收到指令的离线节点最晚在已有授权截止时暂停。仅匹配当前版本的 stopped 确认可结束占用。旧版本忽略，超前版本拒绝。确认超时保持 stopping，重连重发同版本停止，不能把发送成功、离线或归档拒绝当作停止确认。归档需要先持久化撤销意图，重连先同步控制状态，业务写入仍遵守归档只读与原序号规则。

采样授权耗尽时禁止重发旧授权。周期仍有效的作业可在线复核并续发更高版本。首次启动按首个完整 UTC 分钟确定错峰基准，避免首帧被聚合到早于授权起点的分钟桶。配置任务的主机结果或相关批次未成功入队时，该目标不推进成功检查点。命令审计保留非空的 `taskId` 与 `samplingId`，旧消息缺少字段时不补造关联。

**Linux SSH 采样执行（A-01）**：复用 `cat /proc/stat`、`cat /proc/meminfo`、`cat /proc/diskstats`、`cat /proc/net/dev`、`df -PT` 五条既有白名单命令，每轮逐条经受控命令执行器运行并生成审计条目（关联任务与 `sampling_id`）。首轮仅上报可获取的瞬时值 `mem`、`disk_used`；连续两次有效采样起按实际时间间隔计算 `cpu`、`disk_iops_r` / `disk_iops_w`、`disk_bps_r` / `disk_bps_w`、`net_rx` / `net_tx`。命令缺失或输出非法时跳过对应指标并记录原因，不补零、不插值；计数器回退或非正时间间隔时重建受影响组件基线并跳过本轮差分值。支持直连与多级 SSH 跳板，单轮正常执行目标 ≤ 10 秒。

**Windows WinRM 采样执行（A-02）**：每轮仅执行一条已加入白名单的受控 PowerShell 命令，返回包含 CPU、内存、磁盘、网络与固定卷原始计数的单行 JSON；仅使用英文 CIM 类名/属性名的数值字段，兼容中文 Windows Server 2012 R2 / 2016 / 2019 / 2022。首轮仅上报瞬时值 `mem`、`disk_used`（内存取 `Win32_OperatingSystem`，磁盘使用率默认系统盘 `C:`）；连续两次有效采样起按实际时间间隔计算 `cpu`（`Win32_PerfRawData_PerfOS_Processor` 空闲时间与时间戳差分）、`disk_iops_r` / `disk_iops_w`、`disk_bps_r` / `disk_bps_w`（`Win32_PerfRawData_PerfDisk_PhysicalDisk`）与 `net_rx` / `net_tx`（`Win32_PerfRawData_Tcpip_NetworkInterface` 汇总非回环网卡）。优先使用 `_Total` 实例，缺失时按可用实例聚合；计数器缺失、输出非法、回退或非正时间间隔时跳过对应指标并记录原因，不补零、不插值。单轮正常执行目标 ≤ 15 秒。

**节点调度、持久化与恢复（A-03）**：节点在 `upload.db` 的 `perf_sampler_job` 表按 `sampling_id` 持久化作业（目标、方法、主凭据与跳板别名及版本、固定起止时间、签发与授权截止、版本、期望/实际状态、下次执行时间、最近成功时间、连续失败次数、失败原因与待补发回执标记，不含凭据明文），重启后恢复未到期作业；终态记录保留 7 天后清理。节点校验 `start_sampling` 字段、凭据版本与固定窗口：首次签发后 `expires_at` / `started_at` 不可被续期延长，`authorized_until` 强制不超过 `issued_at + 5400s` 且不超过 `expires_at`；满 30 分钟后才接受更高版本续期，重发同版本仅补发既有状态，低版本或停止后的启动指令忽略。`stop_sampling` 需递增版本，节点立即取消在途执行、关闭连接、停止调度并回执 `stopped`，同版本重放补发回执。节点按 `sampling_id` 在 60 秒周期内错峰调度，初始并发 20、单轮硬超时 30 秒、同主机不重叠，可恢复失败按 60 秒/5 分钟/15 分钟退避并在成功后重置；`credential_invalid` / `os_unsupported` 等不可恢复失败进入 `failed`；活动作业超过上限（默认 500）返回 `failed/capacity_exceeded` 不落库。授权耗尽但周期未到时进入 `degraded/authorization_expired` 并暂停连接，周期到期进入 `completed`。采样样本经共享聚合器按 `(sampling_id, source)` 与 Agent/云 API 样本隔离分钟桶后写入 `MetricBatch`（携带 `sampling_id` 与 `source`），审计条目携带 `task_id` 与 `sampling_id`；`SamplingReport`、`AuditBatch` 与 `MetricBatch` 均经本地队列入队（`seq > 0`），回执入队失败保留待补发标记并在下一调度周期重试。节点仅 `mode=collect` 启动采样调度与共享聚合器，关闭 Agent 8443 服务时无代理采样仍可聚合与上报；停机先停止新调度并取消/收束在途工作，再执行聚合器 `FlushAll` 后关闭队列。

### AgentReport

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| host_ip | `string` | 1 | — |
| metrics | `repeated MetricPoint` | 2 | — |
| connections | `repeated Connection` | 3 | — |
| capabilities | `AgentCapabilities` | 4 | 能力上报（T3-01 追加），首次成功上报携带 |
| host_payload_json | `bytes` | 5 | PRD 3.2.1 配置项 payload（T3-01 追加，`source = agent`） |
| collected_at | `int64` | 6 | 采集时间（Unix 秒，T3-01 追加） |
| instance_id | `string` | 7 | Agent 安装实例标识（B-04 追加）：工作目录 `instance` 文件持久化，随每次上报携带；卸载清理后重装生成新值，用于控制指令实例隔离 |
| control_result | `AgentControlResult` | 8 | 先前控制指令的执行结果（B-04 追加），节点转发 `NodeMessage.agent_control_result` 给控制台 |

### AgentCapabilities

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| os | `string` | 1 | 操作系统（`linux`） |
| arch | `string` | 2 | CPU 架构（`x86_64` / `aarch64`） |
| kernel_release | `string` | 3 | 内核完整版本串 |
| kernel_version | `string` | 4 | 解析后的主次版本 |
| mode | `string` | 5 | `ebpf+poll` / `poll` |
| fallback | `bool` | 6 | 是否因内核能力不足回退轮询 |
| fallback_reason | `string` | 7 | 回退原因 |
| ebpf_active | `bool` | 8 | eBPF 是否实际启用 |
| sock_diag_available | `bool` | 9 | netlink sock_diag 是否可用 |
| proc_net_available | `bool` | 10 | `/proc/net/tcp` 是否可用 |
| cpu_limit_percent | `double` | 11 | CPU 自限百分比 |
| memory_limit_mb | `int32` | 12 | 内存上限 MB |

### AgentAck

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| ok | `bool` | 1 | — |
| control_action | `string` | 2 | 远程控制动作（T3-01 追加）：`stop` / `uninstall` |
| message | `string` | 3 | 可读说明（T3-01 追加） |
| control_id | `string` | 4 | 控制指令标识（B-04 追加），同一指令重复下发时 Agent 只执行一次 |
| instance_id | `string` | 5 | 指令目标 Agent 实例（B-04 追加）；与本地实例不一致时忽略 |
| issued_at | `int64` | 6 | 指令签发时间（Unix 秒，B-04 追加） |
| expires_at | `int64` | 7 | 指令有效期截止时间（Unix 秒，B-04 追加）；过期后不执行并回传失败原因 |

### AgentControlResult

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| control_id | `string` | 1 | 控制指令标识 |
| instance_id | `string` | 2 | 执行指令的 Agent 实例 |
| action | `string` | 3 | `stop` / `uninstall` |
| ok | `bool` | 4 | 是否执行成功 |
| error | `string` | 5 | 失败原因（产品级描述，不含敏感值、内部路径） |
| executed_at | `int64` | 6 | 执行时间（Unix 秒） |
| host_ip | `string` | 7 | 主机标识 IP |

### AgentInstallBatch

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| items | `repeated AgentInstallReport` | 1 | Agent 安装结果（T3-02） |

### AgentEnrollRequest

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| request_id | `string` | 1 | 请求标识，响应原样返回（节点分配） |
| token | `string` | 2 | 安装令牌（仅内存与 mTLS 流，不写日志） |
| csr_pem | `string` | 3 | Agent 本地生成的 PKCS#10 CSR（PEM），私钥不离开 Agent |
| host_ip | `string` | 4 | Agent 主机标识（写入证书 CN：`agent:<host_ip>`） |
| hostname | `string` | 5 | 主机名（可选） |

### AgentEnrollResponse

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| request_id | `string` | 1 | 对应请求标识 |
| ok | `bool` | 2 | 是否签发成功 |
| error | `string` | 3 | 失败原因（不含敏感值） |
| certificate_pem | `string` | 4 | 签发的 Agent 客户端证书（PEM） |
| ca_certificate_pem | `string` | 5 | CA 证书（PEM） |
| expires_at | `int64` | 6 | 证书到期时间（Unix 秒） |

### AgentInstallReport

| 字段 | 类型 | 编号 | 说明 |
|---|---|---|---|
| task_id | `string` | 1 | 对应 CollectTask 标识 |
| target | `string` | 2 | 目标 IP / 主机名 |
| action | `string` | 3 | `installed` / `skipped_agentless` / `failed` |
| reason | `string` | 4 | 跳过或失败原因 |
| os_name | `string` | 5 | 探测到的操作系统名称 |
| os_version | `string` | 6 | 操作系统版本 |
| arch | `string` | 7 | 架构（`x86_64` / `aarch64` / `i686` 等） |
| mode | `string` | 8 | 能力探测模式：`ebpf+poll` / `poll` |
| fallback | `bool` | 9 | 是否回退轮询（true 时控制台标记「依赖不完整」） |
| fallback_reason | `string` | 10 | 回退原因 |
| agent_version | `string` | 11 | Agent 版本（可空） |
