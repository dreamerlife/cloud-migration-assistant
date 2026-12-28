# 测试环境（T2-12）

仅用于开发与验收的本地测试主机池，不进入生产 compose，也不进入默认 CI（`make verify` 不启动）。脚本位于 `deploy/testlab/`。

## 1. 目标与资源约定

- 支撑迭代 2 退出标准与 PRD 第 8 章资源发现、依赖分析的验收数据：Linux 70 台（60 台直连 + 10 台经二级跳板机）、二级跳板机 2 台、50 条跨主机连接与 1 条未归属主机连接数据库端口的夹具、含 10 条差异的导入清单。
- Linux 池用本机 Docker 容器实现，不占用云主机：每容器限制 `--memory 64m --cpus 0.2`，实测常驻内存约 2–6 MiB，72 个容器合计约 0.3–0.5 GiB；16 GB 内存、Docker Desktop 分配 7.75 GB 的 macOS 可运行，实测一键重建约 53 秒。
- **Windows 池由用户提供 4 台真实主机**（Windows Server 2012 R2 / 2016 / 2019 / 2022 各 1 台）。30 台 Windows 主机当前无法提供，迭代 2 按 4 台真实主机验收并如实记录偏差，不使用模拟容器冒充；迭代 9 最终验收前可用同一清单与验证脚本扩展。Windows 配置见第 5 节。
- 容器共享 Docker 虚拟机内核，不代表各 Linux 发行版命令差异；CentOS 7 / RHEL 8 / Ubuntu 22.04 / openEuler 22.03 的采集兼容性由 T2-03 的快照/容器矩阵测试覆盖。中间件 10 类识别样例由 T2-09 的快照夹具覆盖，不在主机池内伪造 IIS、Oracle、SQL Server 等商业中间件。

## 2. 拓扑

```
macOS 宿主机 / 采集节点容器（加入 cma-testlab-edge）
  ├─ 直连 60 台：cma-lab-linux-01 ~ 60（edge 172.30.0.11 ~ 172.30.0.70:22）
  │    宿主调试端口 127.0.0.1:22001 ~ 22060
  └─ 一级跳板：cma-lab-jump1（edge 172.30.0.2，inner 172.31.0.2；宿主发布 127.0.0.1:22101）
        └─ 二级跳板：cma-lab-jump2（inner 172.31.0.3:22）
              └─ 经二级跳板 10 台：cma-lab-linux-61 ~ 70（inner 172.31.0.11 ~ 172.31.0.20:22）
```

- 网络：`cma-testlab-edge`（`172.30.0.0/24`）与 `cma-testlab-inner`（`172.31.0.0/24`，`--internal` 仅容器内可达）。`jump2` 与 61 ~ 70 号主机只挂在 inner 网络，只能经 `jump1` 访问。
- 每级独立凭据：目标主机使用 `state/keys/host.key`，`jump1` 使用 `jump1.key`，`jump2` 使用 `jump2.key`；首次 `up.sh` 生成 ed25519 密钥（私钥权限 600），仅公钥只读挂载到容器，密钥在 `state/`（已 gitignore）。
- 容器镜像 `cma-testlab-linux:local`（`debian:12-slim` + OpenSSH）：用户 `cma`，仅公钥认证、禁止 root 登录、允许 TCP 转发（ProxyJump 需要），每容器健康检查确认 22 端口监听。
- **采集节点接入方式**：Docker Desktop（macOS）宿主机不能直连容器网段，采集节点或测试工具需以容器方式加入 `cma-testlab-edge` 网络，按 `state/inventory.json` 的 IP 与 22 端口访问（无需端口映射）；宿主手动调试可用 `state/ssh_config.host`（直连走 `127.0.0.1:22001..`，跳板链路走 `127.0.0.1:22101` 再 ProxyJump）。

## 3. 一键操作

```bash
bash deploy/testlab/rebuild.sh            # 清理 → 启动 → 验证（默认 60 直连 + 10 经二级跳板）
bash deploy/testlab/rebuild.sh --purge    # 同时删除 state（重新生成密钥与清单）
bash deploy/testlab/up.sh                 # 启动（已存在容器/网络时拒绝并提示先 down）
bash deploy/testlab/down.sh [--purge]     # 清理容器与网络；--purge 一并删除 state
bash deploy/testlab/verify.sh             # 验证容器、SSH、二级跳板、连接夹具与 Windows 主机
```

Makefile 等价目标：`make testlab-up`、`make testlab-down`、`make testlab-rebuild`、`make testlab-verify`。

可覆盖环境变量（快速验证时可缩小池子）：

| 变量 | 默认 | 说明 |
|---|---|---|
| `TESTLAB_DIRECT_HOSTS` | `60` | 直连 Linux 主机数（1 ~ 200） |
| `TESTLAB_JUMP_HOSTS` | `10` | 经二级跳板机的 Linux 主机数（0 ~ 200） |
| `TESTLAB_STATE_DIR` | `deploy/testlab/state` | 密钥、清单与验证结果目录 |
| `TESTLAB_IMAGE` | `cma-testlab-linux:local` | 主机镜像 |
| `TESTLAB_EDGE_NETWORK` / `TESTLAB_INNER_NETWORK` | `cma-testlab-edge` / `cma-testlab-inner` | 网络名 |
| `TESTLAB_EDGE_SUBNET` / `TESTLAB_INNER_SUBNET` | `172.30.0.0/24` / `172.31.0.0/24` | 子网 |
| `TESTLAB_WINDOWS_HOSTS` | `state/windows-hosts.tsv` | Windows 主机清单 |

生成文件（`state/`，不入库）：

| 文件 | 内容 |
|---|---|
| `inventory.json` | 拓扑、跳板机、Linux 主机（名称/访问方式/IP/密钥/宿主端口/跳板链）、`direct_targets`、`jump_targets`、汇总 |
| `inventory.tsv` | 同上的制表符清单，供脚本与后续任务消费 |
| `containers.tsv` | 容器启动清单（名称、角色、密钥、edge/inner IP、宿主端口） |
| `fixtures.json` | 连接夹具计划（监听主机与端口、客户端与目标、预期条数） |
| `ssh_config` | 供加入 edge 网络的辅助容器使用（密钥路径 `/testlab/keys`） |
| `ssh_config.host` | 供宿主机手动调试（直连走 `127.0.0.1:220xx`，跳板经 `jump1`） |

## 4. 预置验收数据

| 数据 | 内容 | 验证方式 |
|---|---|---|
| Linux 主机池 | 70 台：60 台直连 + 10 台经二级跳板（`cma-lab-linux-01` ~ `70`） | 容器 72/72 运行且健康；SSH 72/72（含 2 台跳板机） |
| 二级跳板链路 | `jump1 → jump2 → linux-61..70`，每级独立密钥 | `verify.sh` 逐台校验主机名（10/10） |
| 跨主机连接 | 50 条：直连主机 11 ~ 60 各连到监听主机 01 ~ 10 的 8080 端口（每个客户端 1 条） | 监听主机 `ss` 已建立连接计数 50/50 |
| 未归属主机连接数据库 | 1 条：直连主机 60 → 主机 01 的 3306 端口 | 监听主机 3306 已建立连接计数 1/1 |
| 导入差异清单 | `deploy/testlab/fixtures/asset-import-10-diff.csv`：4 条已匹配（11 ~ 14）、4 条字段冲突（15 ~ 18）、2 条清单有未采集（172.30.0.201 / .202） | 供 T3-09 导入验收；默认 70 台 Linux 全采集时「已采集清单无」为 62 台（不含 Windows 4 台；Windows 接入后为 66 台） |

连接夹具由主机镜像内的 `/opt/testlab/tcp_hold.py` 保持：监听主机在 8080/3306 接受并持有连接，客户端主机重试连接后常驻。连接记录在 `ss -tnp` / `/proc/net/tcp` 中可见，进程为 `python3`；依赖分析需按端口（8080/3306）与进程区分夹具连接与 SSH 自身连接。

## 5. Windows 主机池（用户提供）

1. 复制 `deploy/testlab/windows/hosts.example.tsv` 为 `deploy/testlab/state/windows-hosts.tsv`（已 gitignore，不入库），填写 4 台真实主机：名称、IP、版本、WinRM 端口（5985/5986）、SSH 端口/用户/私钥、WinRM 用户/密码（无则填 `-`）。**凭据只保存在 `state/windows-hosts.tsv`，不写入仓库、日志或验证结果**。
2. 执行 `bash deploy/testlab/windows/verify-windows.sh` 或 `bash deploy/testlab/verify.sh`：检查 WinRM 端口 TCP 可达；配置了 SSH 私钥时额外校验 SSH 登录。`verify.sh` 在未配置清单时标记 Windows 为 skipped，不判失败；配置后纳入总体结果。
3. 开工 T2-05（Windows 采集器）前需要用户提供：4 台主机的版本对应关系、IP/主机名、登录方式（WinRM 是否已开启、端口与凭据，凭据单独提供且不写仓库/日志），或提供 SSH 用于执行开启 WinRM 的脚本。

## 6. 验证记录（2026-12-17）

- `bash deploy/testlab/rebuild.sh`（默认 60 + 10）：清理 → 构建镜像 → 72 容器就绪 → 夹具启动 → 验证全部通过，耗时约 53 秒。
- `deploy/testlab/verify-result.json`：容器 72/72 运行且健康（`direct` 60、`jump-target` 10、`jump1`/`jump2` 各 1）；SSH 72/72（直连 60/60、经二级跳板 10/10、跳板机 2/2）；夹具跨主机连接 50/50、数据库连接 1/1；Windows skipped（未配置用户主机）。
- 宿主手动调试：`ssh -F deploy/testlab/state/ssh_config.host cma-lab-linux-01 hostname` 与 `cma-lab-linux-03`（二级跳板）均返回主机名。
- `make test-scripts`：新增 `deploy/testlab/tests/test_plan.py` 7 个单元测试（拓扑、IP/端口唯一、连接夹具、小规模与无跳板场景、非法输入、生成文件、CLI），无需 Docker。

## 7. 边界与遗留

- 迭代 2 退出标准原为「Linux 70 台、Windows 30 台、经跳板机 10 台」，按用户决定 Windows 使用 4 台真实主机，30 台偏差记录在迭代 2 报告；不修改 `docs/REQUIREMENTS.md` 第 8 章。
- 长耗时容器池不进入默认 CI；CI 只运行不依赖 Docker 的拓扑单元测试。
- 宿主无法直连容器网段是 Docker Desktop（macOS）的限制；Linux 宿主或采集节点容器加入 `cma-testlab-edge` 后可直接访问容器 IP:22。
- 中间件 10 类识别、性能 14 天数据、对象存储/数据库迁移的大数据量验收数据不在本迭代预置范围，分别由 T2-09 快照夹具与迭代 3 / 7 / 8 环境任务覆盖。

## 8. 无代理性能采样验证（A-05）

### 可重复的节点检查

从仓库根目录进入 `node/` 后执行。两项测试均不读取主机清单或连接客户环境。

```sh
go test -race -count=1 -v -run '^TestSamplingOfflineFiftyMinutes$' ./internal/perfsampler
CMA_SAMPLING_CAPACITY=1 go test -race -timeout 4m -count=1 -v -run '^TestMixedSamplingCapacity$' ./internal/perfsampler
```

- 断连用例通过受控时钟推进 50 个分钟窗口，使用实际分钟聚合与 SQLite 上报队列。关闭并重开队列后向测试接收端按序发送，确认原时间、来源、作业标识及 Ack 后无重发。真实控制台断连、重新握手、服务端幂等入库需另验。
- 容量用例关闭错峰，同时放入 100 个唯一目标，使用默认 1 秒调度检查、20 并发、60 秒周期。模拟 SSH 70 台每轮 250 ms、WinRM 30 台每轮 650 ms，分别走 5 条和 1 条白名单命令，使用内存作业存储和测试指标接收端。真实时钟连续跑 3 轮，约需 2 分钟。每轮记录从计划轮次起点到全部完成的耗时、峰值并发、在途数、累计样本和命令审计数。每轮须在 60 秒内完成、无积压、每台 9 点、合计 380 条命令审计。结果仅代表指定负载下的调度能力。

### 联调顺序

1. 使用独立租户、项目、非超级用户数据库账号和测试 CA。节点设置 `agent_listen: off`，通过已登记主机密钥校验 SSH 目标和各级跳板。确认节点在线且协商了采样能力。不要直接复用线上采集节点。
2. 先核对主机根卷和计数器。配置清单排除 overlay，性能采样单独读取 `df -PT` 中挂载点为 `/` 的行。按 used / size × 100 核对，根盘缺失或无效时保留缺口。Windows 使用清单中的 WinRM 账号，通过节点直连。用 `CMA_WINDOWS_SAMPLING_LIVE=1 go test -count=1 -v -run '^TestLiveWindowsMetricSampling$' ./internal/collectors/windows` 在 `node/` 复验四个版本。预热后连续三轮各取九项指标，单轮应在 15 秒内。若返回 401，先核对目标、代理路径和授权，禁止猜测账号或将凭据写入日志。
3. 分别对直连、一级和二级跳板、四版本 Windows 创建保留凭据的持续任务。至少采样 10 分钟，按配置任务、作业、主机三者的关联核对 `GET /collect-tasks/{taskId}/sampling` 与 `GET /hosts/{hostId}/metrics`（均在项目路径下）。核对真实点数而非仅数序列，首轮仅有瞬时值。比较 UTC 分钟桶起点与授权起点，记录首分钟、缺口、均值、线性插值 P95 和峰值。对照命令审计中的发起人、目标、时刻、结果、任务和采样关联。
4. 分开验证短断线、授权过期重连、手动停止及归档。记录 `revision`、`issued_at`、`authorized_until`、`last_sampled_at` 及停止确认。仅看节点在线无法证明作业已经恢复。停止后复查历史仍可读、凭据解除占用。只清理本次创建的测试资源。
5. 交付前另做真实 14 天长跑和 1440px 浏览器检查。记录主页面和每个表格滚动容器的 `scrollWidth - clientWidth`。证据仅留脱敏数据，禁止提交主机清单、真实凭据、私钥、令牌及未脱敏日志。

## 9. Windows 原生 Agent 验证（B-07）

2026-12-27 使用 Windows Server 2016、2022 各一台真实中文 x64 主机完成一小时矩阵及 B-01～B-06 同步复核，报告见会话根目录 `iterations/iteration-3-b07.md`，脱敏证据见 `iterations/iteration-3-b07-evidence/`。结论为**未通过，B-07 保持开放**。

- 两台九项指标、配置上报、`agent > winrm` 合并、安装、系统重启自启、远程停止及 10 分钟断连补采通过；中断窗口每台 90 点，重复点 0、缺口 0。
- 资源预算从提交内存改为每进程工作集上限后，默认参数下配置采集不再出现 OOM，两台 `TestNativeWindowsAgent` 与 `TestWindowsJobBudget` 均通过。
- B-04 远程卸载仍留下无标记配置／工作目录、程序目录和可能的 `install-*` 回滚备份，导致重装被拒；敏感备份需在修复后验证可直接重装。
- 一小时平均 CPU 为 0.179%／0.173%，峰值为 4.368%／2.806%，存在瞬时超阈；内存峰值均低于 100 MiB。
- 两台在精确时间窗口内均无匹配的 5156 UDP 事件，UDP 远端证据缺失，不修改客户审计策略。
- 2012 R2／2019 的 WinRM 与 SSH 通道未恢复，未进入矩阵；候选 console 未部署，B-05 Java 分发接口仅有本地 HTTP／单元测试与等价静态 HTTPS 链路证据，部署级验证未完成。

复测时应使用独立项目和测试 CA，不把线上节点直接用于该矩阵。分别记录 Agent 单进程与含子进程的 CPU／工作集，不能用平均值掩盖瞬时超阈。仅清理本次创建的目录、证书、节点、凭据和任务，报告与证据必须脱敏。

### B-07 验收缺陷补齐（2026-12-27）

针对 `iteration-3-b07.md` 的阻断项与复核发现完成就地修复，验证记录见会话根目录 `iterations/iteration-3-b07-followup.md`。

- 卸载与重装：`uninstall` 清理配置/工作/程序目录、EXE 与 `install-*` 回滚备份；含客户文件的目录保留 `.cma-agent` 归属标记；本机自动回归 `TestUninstallCleansAllAgentDirectoriesAndIsIdempotent`、`TestUninstallCleansInstallBackupsOnly`、`TestUninstallProgramDirDefersInUseExecutable` 等。重装与卸载后的页面/实机复核由项目负责人后续执行。
- 控制指令：`POST /agents/control` 返回 `controlId`、`status=issued`、`expiresAt`；`GET /agents/control/{controlId}` 查询 Agent 回执（`completed`/`failed`/`expired`）；节点按当前活跃 Agent 实例隔离、有效期 120 秒、新指令覆盖旧指令；自动回归 `TestAgentControlLifecycle`、`TestReporterControlInstanceIsolationAndExpiry`、`TestReporterControlDeduplicateAndReportFailure` 与 `AgentInstallIT`。
- 资源监控使用 `deploy/testlab/windows/monitor-agent-resources.ps1`，每次指定新的输出文件。快速检查使用 `-DurationSeconds 30 -IntervalSeconds 1`。按实际采样时长汇总连续五个区间的 CPU 增量，检查 Agent 与全部后代的工作集合计。按创建时间排除比父进程更早的旧 PID 关联，计入区间内新生进程的首段 CPU。记录 `stale_parent_edges`、`unknown_creation_times`。若之前的监控表没有创建时间校验，进程树归属无法事后从合计数确定，保留旧记录并单独复测。区间内已退出进程可能无法观察到，累计 CPU 全零时不能认定零占用。采样异常与测试程序启动阶段需单独保存。
- 异常停机与补采：节点 `upload.db` 新增 `metric_open_bucket` 表与聚合水位（`queue_meta.aggregator_watermark`），封口入队与桶状态同事务提交；重启恢复、已封口桶补采合并与观测指纹去重见 `TestAggregatorPersistedRestartRecoveryAndIdempotentBackfill`。
- UDP：保留只读订阅已有 5156 事件与 `Protocol=17` XML 判定，未修改客户审计策略；订阅查询不再依赖 EventData XPath 过滤，`EvtNext` 无事件（含未设置 last error）按无事件处理，并在汇总中新增 `poll_error_first` 保留首个轮询错误文本。`poll_errors=1` 的实机复现与 UDP 远端证据仍需在可运行 Windows Agent 的实机上确认。
- 2012 R2：OS 支持判定与 `install.ps1` 预检（下载 SHA-256、CA 校验、`--capabilities` 运行预检先于停止旧服务）保留；手工一键命令统一改用临时文件 + `Get-FileHash -LiteralPath`（实测 Windows Server 2012 R2 / PowerShell 4.0 的 `Get-FileHash` 支持 `-InputStream`，改用文件校验是为避免流位置与响应头数组取值差异）。win-2012 实测 PowerShell 4.0 / Server 2012 R2 6.3.9600、win-2019 实测 PowerShell 5.1 / Server 2019 10.0.17763，WinRM HTTP 5985（0.02s 返回 405）与认证执行均已恢复（2026-12-27 复测）；Go 1.26 运行时对 2012 R2 的兼容性仍以实机 `--capabilities` 预检结果为准，本轮未执行 Agent 二进制实机预检。
- 其他核对：负载标签 P95 固定取 14 天窗口；中间件识别（IIS 按 PRD 3.2.5 进程名 `w3wp.exe`，B-07 中 W3SVC 运行但无 w3wp 属规则内未识别）与主机合并优先级（Agent > 无代理 > 云 API > 导入清单）核对未发现其他明确缺陷。

### 四版本快速复核

- 使用同一候选源码编译 Windows x64 原生测试程序和正式 Agent，校验 SHA-256。仅在测试专属目录中运行。分别记录原生用例和正式程序的资源数据，不将测试框架未施加限额时的进程树当作服务峰值。
- 保持本机 TCP、UDP 回环端点在采集期间存活。核对已有 5156 事件 XML 的协议值 17、时间、PID 和端口，同时检查 Agent 记录中有匹配的 UDP 远端及 `poll_errors=0`。没有真实匹配时不得以解析器单测通过代替。
- 单独检查系统字段批量读取与实际 PowerShell 多命令分帧，验证安装备份清理不破坏额外文件。2012 R2 还需检查测试夹具清理及 Job 归属。
- 快速验证不包含真实服务重装、控制台入库、全轮配置及长稳验证。核对退出进程及临时目录清理结果。
