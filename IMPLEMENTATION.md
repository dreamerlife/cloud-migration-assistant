# 云迁移助手 一期实施计划

## 文档信息

| 项 | 内容 |
|---|---|
| 文档版本 | V1.4 |
| 发布日期 | 2026-12-16 |
| 负责人 | 郑鑫 |
| 修订 | V1.1：新增第 6 章文档交付，通用完成定义与委派模板加入文档要求；V1.2（2026-12-15）：第 9 章补充按迭代批次提 PR 与触发 CI 的协作流程；V1.3（2026-12-16）：按迭代 0 评审决定调整 T3/T7 相关任务与人天（约 +7.5 人天），写入 T0-07/T0-09/T0-10 门禁补齐要求；V1.4（2026-12-16）：按迭代 1 评审与文档规则调整——实施计划/任务进展/迭代报告/CHANGELOG 移至仓库根目录（本文件、`iterations/`、`CHANGELOG.md`），`docs/` 只保留工程技术文档；**每个迭代只提 1 个 PR**（任务与迭代报告同一 PR）；T2-07 完成标准补入迭代 1 退出标准「节点收到测试任务」端到端验收；依据更新为 PRD V1.5、架构 V1.5 |
| 依据 | PRD V1.5（`docs/REQUIREMENTS.md`）、架构 V1.5（`docs/ARCHITECTURE.md`）、项目骨架（已通过构建） |

---

## 1. 范围

一期交付 PRD 中全部 **P0 需求（62 条）**，以 **SaaS 形态**上线（PRD 第 6 章）。P1、P2 需求和私有化安装包不在一期范围内。

入口条件：项目骨架在 JDK 21 下通过 `mvn verify`、`go test`、`npm run build`，已于 2026-12-11 满足。

### 1.1 实施中补充的设计决定

PRD 与架构文档未写明、实施时需要统一的 5 处做法，本计划按下表执行：

| 问题 | 本计划的做法 | 对应任务 |
|---|---|---|
| 凭据如何录入（控制台不保存凭据） | 用户在控制台录入，控制台只在内存中经节点长连接转发给节点，节点加密保存；控制台只保存凭据别名 | T2-01 |
| 数据库评估（E-09）的数据从哪来 | 客户提供数据库只读账号，由采集节点连接数据库采集；凭据流转方式同主机凭据 | T5-04 |
| Web 配置与证书如何读取（E-07、3.2.1） | 白名单增加 `nginx -T`、`httpd -S`，由 Linux 采集器解析 | T2-03 |
| 节点在控制台的入口 | 采集任务页增加"采集节点"页签：注册命令、节点列表与在线状态 | T1-12 |
| 应用如何维护 | 资源清单与评估页支持创建应用、设置重要性与"使用 SaaS 替代"、批量归属主机 | T4-01 |

---

## 2. 迭代计划

每个迭代 2 周。迭代 7（对象存储与文件迁移）只依赖迭代 0 ~ 1 的节点与平台能力，可由节点组与迭代 4 ~ 6 并行推进。

| 迭代 | 主题 | 目标 | 退出标准 | 任务数 | 估算（人天） |
|---|---|---|---|---|---|
| 0 | 工程基础与技术验证 | 打通开发、构建、代码生成与 CI；对 5 项高风险技术做验证，结论决定后续迭代是否按原选型推进 | 5 项技术验证全部有结论并写入 ADR；CI 在合并请求上自动运行并通过 | 10 | 27 |
| 1 | 平台底座 | 租户、账号、权限、项目、审计、文件存储、节点注册与长连接全部可用 | 四个角色登录后可执行与不可执行的操作与 PRD 2.1 完全一致；节点在控制台显示在线并能收到测试任务 | 12 | 34 |
| 2 | 资源发现：无代理采集 | 通过 SSH / WinRM（含跳板机）批量采集，主机入库并合并，资源清单可用 | 测试主机池中 Linux 70 台、Windows 30 台、经跳板机 10 台一次任务完成采集，成功率 ≥ 95% | 12 | 39 |
| 3 | 资源发现：Agent、云 API、清单导入；性能画像 | 全部采集方式可用；14 天性能数据入库并产出统计值与标签 | 四家云各完成一次同步；Agent 20 台持续上报 24 小时无断档；导入含 10 条差异的清单结果正确 | 16 | 49 |
| 4 | 依赖分析与迁移评估（一） | 依赖关系、拓扑、6R、规格、多云映射、兼容性、许可证、风险清单可用 | PRD 第 8 章依赖分析验收通过（50 条预置连接识别率 100%）；每台已采集主机都有策略、原因与 4 家云规格 | 13 | 30 |
| 5 | 迁移评估（二）、方案输出、客户沟通 | 存储、网络、数据库评估；人工调整与定版；波次；问卷与待确认事项可用 | 定版后修改数据，已定版结果不变并显示差异数；客户通过免登录链接完成问卷 | 11 | 28 |
| 6 | 调研报告、AI 助手、工作台 | Word + Excel 报告；AI 助手两种模式；工作台与使用说明 | 报告与所选版本一致；模型模式抓包无原始 IP 与主机名；模型不可用 5 秒内切换规则问答 | 11 | 27 |
| 7 | 对象存储与文件迁移 | 迁移执行节点可用；对象存储与文件迁移全流程（扫描、全量、增量、校验） | PRD 第 8 章"对象存储与文件迁移"验收全部通过 | 15 | 38.5 |
| 8 | 数据库迁移 | MySQL、PostgreSQL、Redis 同构迁移全流程 | MySQL 8.0 100 GB、PostgreSQL 14 100 GB、Redis 6.2 10 GB 完成结构、全量、增量，校验差异 0 | 8 | 22 |
| 9 | 集成、验收与 SaaS 上线 | PRD 第 8 章全部验收通过；SaaS 生产环境上线 | 验收报告签署；生产环境监控告警就绪 | 7 | 36 |
| 合计 | | | | 115 | 330.5 |

估算按一名熟悉对应技术栈的工程师计，不含评审与会议时间；排期时按实际人员折算。

### 2.1 关键路径

```
T0-03 proto ─► T1-08 节点网关 ─► T1-09 节点会话 ─► T2-01 凭据 ─► T2-03 Linux 采集 ─► T2-08 主机合并
      ─► T3-13 统计值 ─► T4-06 6R 与规格 ─► T5-05 人工调整 ─► T5-06 定版 ─► T6-01 报告 ─► T9-01 验收

T0-09 rclone 验证 ─► T7-01 迁移节点镜像 ─► T7-02 编排器 ─► T7-08 全量 ─► … ─► T8-04 db-sync ─► T9-01
```

---

## 3. 任务清单

字段说明：**依赖**为必须先完成的任务；**完成标准**为该任务验收时必须满足的条件，另须满足第 4 章的通用完成定义。

### 3.1 迭代 0：工程基础与技术验证

目标：打通开发、构建、代码生成与 CI；对 5 项高风险技术做验证，结论决定后续迭代是否按原选型推进

退出标准：5 项技术验证全部有结论并写入 ADR；CI 在合并请求上自动运行并通过

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T0-01 | 运维 | 开发环境脚本：`make dev-check` 检查 JDK 21、Maven、Go、Node、Docker、protoc 版本；README 写明 JAVA_HOME 与 PATH 配置 | Makefile、README.md | — | — | 新同事按 README 在 30 分钟内跑通全部构建 | 1 |
| T0-02 | 运维 | CI 流水线落地：lint、单元测试、漏洞扫描、SBOM、多架构镜像构建 | `.github/workflows/ci.yml`（ADR-14，原 `.ci/pipeline.yml`） | — | T0-01 | 合并请求触发流水线，全部阶段通过；任一测试失败即阻断合并 | 2 |
| T0-03 | 后端/节点 | protoc 代码生成接入构建：Go 用 `make proto`，Java 用 protobuf-maven-plugin；生成代码不入库 | `proto/`、`node/internal/pb/`、`server/cma-node-gateway` | — | T0-01 | `mvn verify` 与 `go build` 自动生成并编译 `cma.node.v1` | 1 |
| T0-04 | 后端 | 后端基础：全局异常处理与错误码表、分页参数与返回结构、UUIDv7 生成、Flyway 执行 V1、Testcontainers（PostgreSQL、Redis、MinIO）集成测试基座 | `cma-common`、`cma-platform`、`cma-app` | — | T0-01 | 集成测试可在 Testcontainers 中启动应用并通过健康检查；错误码表写入 `docs/api/errors.md` | 3 |
| T0-05 | 前端 | 前端基础：请求封装与错误提示、OpenAPI 生成类型（openapi-typescript）、路由守卫、`v-perm`、Element Plus 与 ECharts 拆包（manualChunks） | `web/src/api`、`web/vite.config.ts` | — | T0-01 | 构建无体积警告；后端 OpenAPI 变更后一条命令重新生成类型 | 2 |
| T0-06 | 节点 | 技术验证 1：节点 ↔ 控制台 gRPC 双向流，mTLS、经负载均衡 443、经 HTTP CONNECT 代理、断线重连 | `node/internal/session`、`cma-node-gateway` | 架构 3.3 | T0-03 | 代理环境下 1000 次断线重连全部恢复；结论写入 ADR-09 | 3 |
| T0-07 | 节点 | 技术验证 2：Agent 短连接采集（/proc/net + sock_diag 1 秒轮询，内核 ≥ 4.18 启用 eBPF 补充），测资源占用 | `node/internal/collectors/agent` | D-03 | — | 3.2.2 列出的 Linux 系统各测 1 台：CPU ≤ 2%、内存 ≤ 100 MB，5 秒内的短连接捕获率 ≥ 95%；结论写入 ADR-10 | 4 |
| T0-08 | 后端 | 技术验证 3：db-sync 基于 Debezium 嵌入式引擎，MySQL→MySQL、PostgreSQL→PostgreSQL 增量同步，按主键幂等写入 | `db-sync/` | DB-03 | — | 1000 万行源表持续写入 1 小时，校验差异 0，延迟 P95 ≤ 5 秒；结论写入 ADR-11 | 5 |
| T0-09 | 节点 | 技术验证 4：rclone 对 3.10.1 全部源 / 目标组合的属性保留能力（修改时间、空目录、权限位、属主、对象元数据） | `node/internal/migration/rclone` | ST-06 | — | 输出组合 × 属性的支持矩阵；不满足 ST-06 的组合给出补齐方案；结论写入 ADR-12 | 3 |
| T0-10 | 后端 | 技术验证 5：阿里云、华为云、腾讯云、天翼云只读 API 能否拿到 D-02 全部资源与监控指标，记录各接口限流值 | `node/internal/collectors/cloud` | D-02 | — | 四家云各输出接口清单、权限策略样例（JSON）、限流值；缺失项写入 ADR-13 | 3 |

### 3.2 迭代 1：平台底座

目标：租户、账号、权限、项目、审计、文件存储、节点注册与长连接全部可用

退出标准：四个角色登录后可执行与不可执行的操作与 PRD 2.1 完全一致；节点在控制台显示在线并能收到测试任务

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T1-01 | 后端 | 账号与登录：用户名密码（BCrypt）、JWT 访问令牌 15 分钟 + 刷新令牌 7 天、登录失败 5 次锁定 15 分钟 | `cma-auth` | PJ-03 | T0-04 | 单元与集成测试覆盖登录、刷新、锁定、解锁 | 3 |
| T1-02 | 后端 | 多租户：请求过滤器写入 TenantContext；MyBatis-Plus 租户插件；连接取出时设置 `app.tenant_id`；文件路径前缀校验 | `cma-common`、`cma-platform`、`cma-app` | PJ-05 | T1-01 | 两个租户各造数据，遍历全部 GET 接口均读不到对方数据（自动化测试） | 3 |
| T1-03 | 后端 | 权限：接口声明 `@RequirePerm`，按项目角色校验；客户角色查询自动追加"仅已定版"条件 | `cma-auth`、`cma-common` | PJ-04 | T1-01 | 按 2.1 权限表生成 4 角色 × 全部接口的权限测试，全部符合 | 3 |
| T1-04 | 后端 | 项目：创建（创建人成为项目经理）、列表、详情、编辑、归档（数据只读、停止采集任务）、取消归档 | `cma-project` | PJ-01、PJ-02 | T1-03 | 归档后所有写接口返回"项目已归档"错误码 | 3 |
| T1-05 | 后端 | 成员：按账号邀请、按邮箱邀请客户（首次登录设置密码）、修改角色、移除；邮件发送接口（SMTP） | `cma-project`、`cma-platform` | PJ-03 | T1-04 | 客户收到邀请邮件，设置密码后只能看到被邀请的项目 | 3 |
| T1-06 | 后端 | 审计：`audit_log` 按月分区自动创建；登录、凭据使用、采集命令、调整、定版、导出、模型调用统一写入；按项目导出 CSV | `cma-platform` | D-11 | T1-02 | PRD 第 4 章列出的操作全部能在审计日志中查到 | 2 |
| T1-07 | 后端 | 文件存储：ObjectStore 的 MinIO 实现，路径前缀 `{tenant}/{project}/`；上传、下载、删除 | `cma-platform` | — | T1-02 | 跨租户路径访问被拒绝（测试） | 1 |
| T1-08 | 后端 | 节点网关：注册令牌（24 小时、单次）、内置 CA 签发节点证书（1 年，到期前 30 天续签）、`NodeService.Connect` 服务端、心跳与在线判定（90 秒）、按序号幂等写入 | `cma-node-gateway` | 架构 7.3 | T0-03、T0-06 | 节点重复上报同一序号只入库一次；节点离线 90 秒后状态变更 | 5 |
| T1-09 | 节点 | 节点会话：Hello / Welcome 协议协商、30 秒心跳、指数退避重连、HTTP 代理、证书续签 | `node/internal/session` | 架构 3.3 | T1-08 | 与 T1-08 联调通过；控制台重启后节点 60 秒内自动恢复连接 | 3 |
| T1-10 | 节点 | 本地上报队列：SQLite 缓存，断连期间保留 7 天，恢复后按序号续传，超过 7 天丢弃并记录 | `node/internal/buffer` | PRD 第 4 章可用性 | T1-09 | 断网 24 小时恢复后数据完整（测试） | 2 |
| T1-11 | 前端 | 登录页；布局外壳接入真实菜单；项目列表与切换；项目设置页（项目信息、归档、成员、邀请、权限矩阵）；当前角色展示 | `web/src/views/project`、`web/src/layouts` | PJ-01 ~ PJ-04 | T1-04、T1-05 | 四个角色登录后菜单与按钮状态符合 2.1；遵循 QDS-FE 第 5 章 | 4 |
| T1-12 | 前端 | 采集节点管理：生成注册命令、节点列表（模式、版本、在线状态、最后心跳） | `web/src/views/discovery` | 架构 7.3 | T1-08 | 注册命令复制即可在客户服务器执行；节点上线后列表 5 秒内刷新（SSE） | 2 |

### 3.3 迭代 2：资源发现：无代理采集

目标：通过 SSH / WinRM（含跳板机）批量采集，主机入库并合并，资源清单可用

退出标准：测试主机池中 Linux 70 台、Windows 30 台、经跳板机 10 台一次任务完成采集，成功率 ≥ 95%

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T2-01 | 后端/节点 | 凭据流转：控制台接收凭据后只在内存中经节点流转给节点，节点用 vault 加密保存，控制台只保存别名；支持任务完成后删除 | `cma-discovery`、`node/internal/vault` | PRD 第 4 章安全 | T1-09 | 控制台数据库与日志中搜索不到凭据明文（测试） | 3 |
| T2-02 | 节点 | 执行器：并发 50、单主机 30 秒超时、命令执行前比对白名单、每条命令生成审计记录随结果上报 | `node/internal/executor`、`whitelist` | D-01、D-11 | T2-01 | 白名单外的命令被拒绝并记录；200 台模拟主机 ≤ 2 分钟完成执行 | 3 |
| T2-03 | 节点 | Linux 采集器：3.2.1 全部采集项，解析为结构化 JSON（系统、资源、网络、软件、存储挂载、证书）；Web 配置通过 `nginx -T`、`httpd -S` 读取 | `node/internal/collectors/linux` | D-01 | T2-02 | CentOS 7、RHEL 8、Ubuntu 22.04、openEuler 22.03 输出字段完整（快照测试） | 5 |
| T2-04 | 节点 | 跳板机：一级或多级 ProxyJump，每级独立凭据 | `node/internal/collectors/linux` | D-05 | T2-03 | 二级跳板机后的主机采集成功 | 2 |
| T2-05 | 节点 | Windows 采集器：WinRM（5985 / 5986）采集 3.2.1 对应项；连接失败归类"WinRM 未开启"；提供 PowerShell 开启脚本与组策略文档 | `node/internal/collectors/windows`、`deploy/scripts` | D-06 | T2-02 | Windows Server 2012 R2 / 2016 / 2019 / 2022 采集成功 | 4 |
| T2-06 | 节点 | 失败处理：按凭据错误、网络不可达、连接超时、权限不足、WinRM 未开启、系统不支持归类；只重试失败主机；中断后从中断处继续 | `node/internal/executor` | D-08 | T2-03 | 六类失败各造 1 例，分类全部正确 | 2 |
| T2-07 | 后端 | 采集任务：创建（解析 IP / CIDR / 主机名，单任务 ≤ 500）、下发、状态与进度、失败明细、重试失败主机 | `cma-discovery` | D-01、D-08 | T1-08 | 任务状态与节点上报一致；超过 500 个地址时返回校验错误；补验迭代 1 退出标准：节点在线并能收到测试任务（创建任务 → 下发 → 节点收到并回报） | 3 |
| T2-08 | 后端 | 主机合并：按 IP，IP 为空按主机名；字段按 Agent > 无代理 > 云 API > 导入清单取值并记录来源；保存每个来源的原始快照 | `cma-discovery` | D-04 | T2-07 | 同一主机三个来源合并为一条记录，字段来源正确（单元测试） | 3 |
| T2-09 | 后端 | 中间件与数据库识别：3.2.5 的 10 种类型与版本；主机角色推断（数据库、缓存、文件、Web、应用） | `cma-discovery` | D-10 | T2-08 | 10 种类型各 1 个样例全部识别正确 | 2 |
| T2-10 | 前端 | 采集任务页：列表、新建任务（无代理 SSH / WinRM、目标、凭据录入、跳板机、采集项、性能采集周期）、任务详情（失败明细与原因、重试） | `web/src/views/discovery/tasks` | D-01、D-05、D-06、D-08 | T2-07 | 与原型交互一致；遵循 QDS-FE 第 5 章 | 4 |
| T2-11 | 前端 | 资源清单页：筛选（关键字、来源、应用、标签）、分页、列设置（次要列默认隐藏）；主机详情抽屉（基础信息、进程与端口） | `web/src/views/discovery/inventory` | D-04 | T2-08 | 2000 台主机列表加载 ≤ 2 秒；1440px 下无横向滚动 | 4 |
| T2-12 | 测试 | 测试环境：Linux 70 台、Windows 30 台（虚拟机或容器）、二级跳板机；预置 PRD 第 8 章验收数据 | `deploy/testlab` | PRD 第 8 章 | — | 测试环境可一键重建 | 4 |

### 3.4 迭代 3：资源发现：Agent、云 API、清单导入；性能画像

目标：全部采集方式可用；14 天性能数据入库并产出统计值与标签

退出标准：四家云各完成一次同步；Agent 20 台持续上报 24 小时无断档；导入含 10 条差异的清单结果正确

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T3-01 | 节点 | Agent 程序：采集性能（10 秒）、连接、进程参数；CPU ≤ 2%、内存 ≤ 100 MB 自我限制；远程停止与卸载；按内核能力分档（eBPF 可用系统采集短连接，无 eBPF 内核仅采集长连接并上报能力、标记"依赖不完整"） | `node/cmd/cma-agent`、`collectors/agent` | D-03 | T0-07 | 资源占用达标（3.2.2 每个系统各测 1 台）；无 eBPF 内核回退与能力上报测试通过 | 6 |
| T3-02 | 节点/后端 | Agent 安装：经 SSH / WinRM 批量下发；生成一键安装命令（含 7 天安装令牌）；3.2.2 不支持的系统自动改用无代理采集并单独计数；安装前用 `cma-agent --capabilities` 探测并按能力标记/统计回退系统 | `node`、`cma-discovery` | D-03 | T3-01 | CentOS 6、Windows Server 2008 R2 主机被自动跳过且计数正确；回退系统标记/计数正确 | 3.5 |
| T3-03 | 节点 | 采集节点 Agent 接入：`AgentService` 监听 8443，mTLS，Agent 证书由安装令牌换取；接收 Agent 能力上报（协议字段只追加）并保存 | `node/internal/collectors/agent` | D-03 | T3-01 | 非法证书的连接被拒绝；能力字段入库并在主机展示依赖不完整标记 | 2.5 |
| T3-04 | 节点/后端 | 云 API 同步：阿里云（实例、云盘、VPC、子网、安全组、负载均衡、EIP、对象存储桶及对象数与容量、14 天监控）；按 ADR-13 通过 `Capabilities`/`Supplements` 上报缺失项与补齐来源 | `collectors/cloud/aliyun`、`cma-cloud-aliyun` | D-02 | T0-10 | 同步结果入库为主机与资源记录；按 T0-10 的限流值控制频率；缺失项与补齐方式入库 | 3.5 |
| T3-05 | 节点/后端 | 云 API 同步：华为云（同 T3-04 范围及缺失项补齐上报） | `collectors/cloud/huawei`、`cma-cloud-huawei` | D-02 | T3-04 | 同 T3-04 | 3.5 |
| T3-06 | 节点/后端 | 云 API 同步：腾讯云（同 T3-04 范围及缺失项补齐上报） | `collectors/cloud/tencent`、`cma-cloud-tencent` | D-02 | T3-04 | 同 T3-04 | 3.5 |
| T3-07 | 节点/后端 | 云 API 同步：天翼云（同 T3-04 范围及缺失项补齐上报） | `collectors/cloud/ctyun`、`cma-cloud-ctyun` | D-02 | T3-04 | 同 T3-04 | 3.5 |
| T3-08 | 节点/后端 | 权限不足补全：识别只读账号读不到进程与连接对应关系的主机，标记"依赖不完整"；提供 3.2.3 的 sudoers 配置片段下载；授权后重新采集补全 | `collectors/linux`、`cma-discovery` | D-07 | T2-03 | 标记与补全流程测试通过 | 2 |
| T3-09 | 后端 | 资产清单导入：3.2.4 模板下载；xlsx / csv 解析（≤ 2000 行）；四类结果；冲突逐条选择并写入调整记录；扩展支持对象存储桶清单/对象数/容量/存储类型等云 API 缺失项导入 | `cma-discovery` | D-09、D-02 | T2-08 | 含 10 条预置差异的清单，四类数量与预置一致；缺失项导入可用 | 4 |
| T3-10 | 前端 | 清单导入弹窗：上传、四类结果、冲突选择；采集任务页补充 Agent 与云 API 两种方式；展示 Agent 能力回退与云 API 缺失项及补齐来源 | `web/src/views/discovery` | D-02、D-03、D-09 | T3-09 | 与原型交互一致；缺失项与补齐来源可见 | 4 |
| T3-11 | 节点 | 指标预聚合：原始样本聚合为 1 分钟平均值与最大值，按批（≤ 5000 点）上报 | `node/internal/aggregator` | P-01 | T1-10 | 聚合结果与原始数据计算值一致（单元测试） | 2 |
| T3-12 | 后端 | 指标入库：`metric_1m` 按天分区自动创建、采集周期结束 30 天后删除；COPY 批量写入 | `cma-perf` | P-01 | T3-11 | 200 台 × 6 指标写入无积压 | 3 |
| T3-13 | 后端 | 统计值：每台主机每指标的平均值、P95、峰值；采集周期 7 / 14 / 30 天 | `cma-perf` | P-01、P-02 | T3-12 | P95 与离线计算结果一致 | 2 |
| T3-14 | 后端/节点 | 断点补采：中断 ≤ 1 小时自动补采；超过 1 小时的时段标记缺失 | `cma-perf`、`node` | P-03 | T3-12 | 断网 50 分钟数据完整；断网 2 小时有缺失标记 | 2 |
| T3-15 | 后端 | 负载标签：3.3.1 全部 9 种标签；操作系统生命周期表（随版本发布） | `cma-perf`、`cma-assessment` | P-04 | T3-13 | 每种标签各 1 个样例判定正确 | 2 |
| T3-16 | 前端 | 主机详情：性能曲线（14 天，缺失时段标灰）、统计值、标签 | `web/src/views/discovery/inventory` | P-02 ~ P-04 | T3-13 | 与原型一致 | 2 |

### 3.5 迭代 4：依赖分析与迁移评估（一）

目标：依赖关系、拓扑、6R、规格、多云映射、兼容性、许可证、风险清单可用

退出标准：PRD 第 8 章依赖分析验收通过（50 条预置连接识别率 100%）；每台已采集主机都有策略、原因与 4 家云规格

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T4-01 | 后端 | 应用管理：创建、重命名、设置重要性与"使用 SaaS 替代"；主机归属应用（单个与批量） | `cma-dependency` | E-01、A-02 | T2-08 | 应用变更触发相关主机评估重算 | 2 |
| T4-02 | 后端 | 依赖发现：连接按源主机、目标 IP、目标端口去重；内部 / 外部依赖；主机级与应用级依赖 | `cma-dependency` | A-01 | T2-08 | 50 条预置连接识别率 100% | 3 |
| T4-03 | 后端 | 异常连接：未归属主机连接 3306 / 5432 / 6379 / 1521 / 1433 / 27017 时生成高风险项 | `cma-dependency` | A-03 | T4-02 | 预置样例生成高风险项 | 1 |
| T4-04 | 前端 | 依赖拓扑组件：应用为节点、跨应用连接为连线并标注端口；异常连接红色虚线；点击节点进入应用主机列表 | `web/src/components/topology` | A-02 | T4-02 | 100 个应用以内渲染 ≤ 1 秒 | 4 |
| T4-05 | 后端 | 规则引擎：规则集 + 版本号注册，参数表 `rule_param`，评估结果记录规则版本 | `cma-platform` | PRD 3.5 | T0-04 | 规则版本号写入每条评估结果 | 2 |
| T4-06 | 后端 | 6R 与规格：接入真实数据（domain 已有 SixRRule、SizingCalculator），输出原因与引用指标 | `cma-assessment` | E-01、E-02 | T3-13、T4-05 | PRD 第 8 章评估验收中策略与规格部分通过 | 2 |
| T4-07 | 后端 | 多云规格映射：4 家云插件读取版本化映射数据文件；单云与四云对比接口 | `cma-cloud-*`、`cma-assessment` | E-03 | T4-06 | 4 家云都输出规格名 | 2 |
| T4-08 | 后端 | 映射数据核对：3.5.2 全部产品与规格逐项对照各云官方产品目录，形成数据文件与核对记录 | `cma-cloud-*/src/main/resources` | E-03、E-06、E-07 | — | 核对记录（来源链接、核对日期）随数据文件提交 | 3 |
| T4-09 | 后端 | 兼容性检查：操作系统停止维护、32 位、目标云无对应公共镜像 | `cma-assessment` | E-04 | T4-07 | 每项各 1 个样例判定正确 | 2 |
| T4-10 | 后端 | 许可证识别：Oracle、SQL Server、Windows Server、FlexLM（lmgrd）生成中风险项 | `cma-assessment` | E-05 | T2-09 | 4 种样例全部生成风险项 | 1 |
| T4-11 | 后端 | 风险清单：3.5.3 分级规则；状态未处理 / 已处理 / 已接受；关联主机或应用 | `cma-assessment` | E-10 | T4-03、T4-09、T4-10 | 3.5.3 全部风险项各 1 个样例分级正确 | 2 |
| T4-12 | 后端 | 评估更新：数据变化时按主机增量重算；性能数据每 24 小时更新；配置采集完成即出初版 | `cma-assessment` | P-05 | T4-06 | 200 台全量重算 ≤ 30 秒 | 2 |
| T4-13 | 前端 | 评估规划页（一）：6R 分布、规格优化（切换目标云、四云对比）、依赖拓扑、风险清单（状态操作） | `web/src/views/assessment` | E-01 ~ E-05、E-10 | T4-11 | 与原型一致；遵循 QDS-FE 第 5 章 | 4 |

### 3.6 迭代 5：迁移评估（二）、方案输出、客户沟通

目标：存储、网络、数据库评估；人工调整与定版；波次；问卷与待确认事项可用

退出标准：定版后修改数据，已定版结果不变并显示差异数；客户通过免登录链接完成问卷

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T5-01 | 后端 | 存储评估：按磁盘 IOPS P95 分档映射云盘；NFS / SMB 与文件服务主机映射文件存储；对象存储桶映射对象存储 | `cma-assessment` | E-06 | T3-13、T4-07 | 三档各 1 个样例映射正确 | 2 |
| T5-02 | 后端 | 网络与接入：负载均衡（云 API、Nginx upstream）、公网 IP、域名（server_name、主机头）、证书；映射到各云产品；需改解析的域名清单；证书 ≤ 60 天生成中风险 | `cma-assessment` | E-07 | T2-03、T3-04 | 预置 Nginx 配置与证书全部识别 | 3 |
| T5-03 | 后端 | 数据迁移估算：待迁移数据量（主机已用磁盘 + 对象存储任务数据量）÷（带宽 × 70%），带宽四档 | `cma-assessment` | E-08 | T4-06 | 与公式计算一致 | 1 |
| T5-04 | 节点/后端 | 数据库评估采集：使用客户提供的数据库只读账号（与主机凭据相同的流转方式），采集版本、库表数、数据量、近 7 天日均增量、字符集、存储过程与触发器数、无主键表数、3.9.1 前置条件 | `node/internal/collectors/db`、`cma-assessment` | E-09 | T2-01 | MySQL、PostgreSQL、Redis、Oracle、SQL Server 各 1 个实例结果正确；Oracle / SQL Server 标记不可创建迁移任务 | 4 |
| T5-05 | 后端 | 人工调整：策略、规格、所属应用；必填原因；只追加记录；当前结果 = 自动结果 + 调整 | `cma-assessment` | E-11 | T4-06 | 调整记录不可修改与删除（测试） | 2 |
| T5-06 | 后端 | 评估定版：快照写入 `assessment_version`（触发器禁止修改）；版本号递增；当前数据与各版本的差异主机数 | `cma-assessment` | E-12 | T5-05 | 定版后改数据，快照不变，差异数正确 | 3 |
| T5-07 | 后端 | 波次推荐：S-01 四条规则；闲置与未归属主机不排入 | `cma-planning` | S-01 | T4-02 | 预置 7 个应用的依赖关系，波次结果与规则一致 | 2 |
| T5-08 | 后端 | 问卷：C-01 字段；每次修改保留历史；免登录链接（32 字节令牌、30 天、只能读写对应问卷）；服务方代填；必填项齐全为"已回复" | `cma-survey` | C-01、C-02 | T4-01 | 过期链接与其他问卷访问被拒绝 | 3 |
| T5-09 | 后端 | 待确认事项：闲置主机是否下线、未归属主机用途；记录结论、确认人、时间 | `cma-survey` | C-03 | T3-15 | 两类事项自动生成 | 1 |
| T5-10 | 前端 | 客户问卷页、免登录问卷页 `/s/:token`、待确认事项 | `web/src/views/survey` | C-01 ~ C-03 | T5-08 | 手机与桌面浏览器均可填写 | 3 |
| T5-11 | 前端 | 评估规划页（二）：存储、网络与接入、数据库卡片；主机详情调整弹窗与调整记录；版本选择与定版；波次卡片 | `web/src/views/assessment` | E-06 ~ E-09、E-11、E-12、S-01 | T5-06 | 与原型一致 | 4 |

### 3.7 迭代 6：调研报告、AI 助手、工作台

目标：Word + Excel 报告；AI 助手两种模式；工作台与使用说明

退出标准：报告与所选版本一致；模型模式抓包无原始 IP 与主机名；模型不可用 5 秒内切换规则问答

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T6-01 | 后端 | Word 报告：poi-tl 模板，结构按 3.6.1；封面与页眉显示项目、版本号、定版时间；未定版不能生成 | `cma-report` | S-03 | T5-06 | 生成内容与快照一致（测试比对） | 4 |
| T6-02 | 后端 | Excel 报告：SXSSF 流式写 9 个 Sheet，首行冻结并开启筛选 | `cma-report` | S-03 | T5-06 | 2000 台主机导出 ≤ 30 秒 | 2 |
| T6-03 | 后端 | 模型接入：OpenAI 兼容客户端，按项目配置地址、密钥、模型名；SaaS 预置 DeepSeek 与通义千问；5 秒无响应切换规则问答 | `cma-ai` | I-01 | T0-04 | 模型地址不可用时 5 秒内返回规则问答结果 | 2 |
| T6-04 | 后端 | 查询工具 8 个（list_hosts、get_host、get_dependencies、get_sizing_summary、get_waves、estimate_transfer、get_risks、get_report_summary），按当前用户权限执行 | `cma-ai` | I-03 | T5-07 | 客户角色调用工具只能取到已定版数据 | 3 |
| T6-05 | 后端 | 脱敏与调用日志：Masker 接入模型网关；项目级关闭模型开关；调用日志记录模型、用户、时间、脱敏摘要、工具列表 | `cma-ai` | I-04 | T6-03 | 抓包检查发送内容不含原始 IP 与主机名 | 2 |
| T6-06 | 后端 | 规则问答：8 类意图 + 主机名 / IP 查询 + 报告摘要；与模型模式共用查询工具 | `cma-ai` | I-02 | T6-04 | 8 类问题各 5 个问法全部返回正确结果 | 3 |
| T6-07 | 后端 | 建议解释与文档生成：引用判定规则与指标解释策略和规格；生成调研摘要与问卷提醒消息 | `cma-ai` | I-05、I-06 | T6-04 | 解释内容与主机评估原因一致 | 2 |
| T6-08 | 前端 | 助手面板：SSE 流式输出、常用问题、主机名与数值可点击跳转、标题处显示当前模式 | `web/src/views/assistant` | I-01 ~ I-06 | T6-06 | 与原型一致 | 3 |
| T6-09 | 前端 | 报告导出：选择评估版本，导出 Word 与 Excel | `web/src/views/assessment` | S-03 | T6-01、T6-02 | 未定版时按钮置灰并提示 | 1 |
| T6-10 | 前后端 | 工作台：项目阶段、纳管主机、采集成功率、节省工时、待客户确认；待处理事项列表 | `web/src/views/dashboard`、`cma-project` | PRD 1.2 | T4-11 | 指标与各模块数据一致 | 3 |
| T6-11 | 前端 | 使用说明页：规则、口径、限制条件集中说明；各区块标题旁说明图标跳转对应章节 | `web/src/views/help` | QDS-FE 第 5 章 | T5-11 | 页面上无说明性文字残留（UI 走查） | 2 |

### 3.8 迭代 7：对象存储与文件迁移

目标：迁移执行节点可用；对象存储与文件迁移全流程（扫描、全量、增量、校验）

退出标准：PRD 第 8 章"对象存储与文件迁移"验收全部通过

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T7-01 | 节点 | 迁移执行节点镜像：内置 rclone、DataX、mysqldump、pg_dump、RedisShake、redis-full-check、JRE 21、Python 3、NFS / SMB 客户端 | `node/Dockerfile.migrate` | PRD 5.3 | T0-09 | 镜像在 x86_64 构建通过并能启动全部工具 | 2 |
| T7-02 | 节点 | 编排器：任务状态机（架构 4.4）、暂停 / 继续、执行时间段（超出自动暂停、进入自动继续）、引擎异常重试 3 次 | `node/internal/migration/orchestrator` | ST-08 | T7-01 | 状态机单元测试覆盖全部转换 | 3 |
| T7-03 | 后端 | 迁移任务服务：创建、状态、控制（暂停、继续、增量、校验、取消）、目标写权限预检查、下发到迁移执行节点 | `cma-migration` | ST-01 | T1-08 | 无写权限的目标不允许启动 | 3 |
| T7-04 | 节点 | 对象存储源与目标：4 家云对象存储 + S3 兼容（Endpoint、AK、SK），整桶或前缀 | `node/internal/migration/rclone` | ST-01 | T7-02 | MinIO → 4 家云各迁移 1 次成功 | 3 |
| T7-05 | 节点 | 文件源：SFTP（复用采集凭据）、NFS v3 / v4 只读挂载、SMB 2.1+；目录树逐级浏览（单目录 ≤ 1000 项，超出按名称搜索） | `node/internal/migration/rclone` | ST-01 | T7-02 | 三种源各浏览与迁移 1 次成功 | 4 |
| T7-06 | 节点 | 扫描：数量、总大小、最大文件、平均大小；三类扫描异常；平均 < 64 KB 标记小文件 | `node/internal/migration` | ST-02 | T7-04 | 异常样例全部识别，任务不中断 | 2 |
| T7-07 | 节点 | 过滤：glob 包含 / 排除、修改时间范围、大小范围 | `node/internal/migration/rclone` | ST-03 | T7-04 | 过滤结果与规则一致 | 1 |
| T7-08 | 节点 | 全量：并发 1–64（默认 16，小文件默认 64）、≥ 100 MB 分片、断点续传、单文件重试 3 次、失败清单 | `node/internal/migration/rclone` | ST-04 | T7-06 | 中断 1 次后已完成文件不重复传输 | 3 |
| T7-09 | 节点 | 增量：手动或持续（60 分钟）；文件按大小 / 修改时间、对象按大小 / ETag 判定；同步删除默认关闭 | `node/internal/migration/rclone` | ST-05 | T7-08 | 修改 100 个文件后增量只传 100 个 | 2 |
| T7-10 | 节点 | 属性保留与不迁移项：按 T0-09 矩阵实现 ST-06；ST-07 所列项扫描后输出清单；实现 ADR-12 rclone 后属性同步步骤（`SourceManifest`、`AttributeSyncer.FixFile`、`FixObjectMetadata`） | `node/internal/migration` | ST-06、ST-07 | T0-09、T7-08 | 目标为文件存储时修改时间、权限位、属主与源一致；SMB/SFTP 源属性补齐测试通过 | 4 |
| T7-11 | 节点 | 限速：10 Mbps – 10 Gbps 或不限 | `node/internal/migration/rclone` | ST-08 | T7-08 | 实测速率不超过上限 5% | 1 |
| T7-12 | 节点 | 校验：数量与总大小 + 逐个大小 / 修改时间（对象 ETag），可选 MD5；差异清单（目标缺失、大小不一致、MD5 不一致）；属性校验以 `SourceManifest` 为期望值，忽略目录标记对象 | `node/internal/migration/verifier` | ST-09 | T7-08 | 人为制造 3 类差异全部检出；目录标记对象不计入数量差异 | 2.5 |
| T7-13 | 节点/后端 | 进度与日志：每 5 秒上报阶段、已传输、速率、剩余时间、失败数；日志分段上传，保留 180 天 | `node/internal/migration`、`cma-migration` | ST-10 | T7-03 | 页面进度与节点一致 | 2 |
| T7-14 | 后端 | 估算：预计耗时（不限速按 1 Gbps）；源为公有云对象存储时显示公网出流量 | `cma-migration` | ST-11 | T7-03 | 与公式计算一致 | 1 |
| T7-15 | 前端 | 数据迁移页（文件、对象存储）：任务列表与筛选、新建任务（目录树多选、前缀、目标、带宽、时间段、排除、选项、估算）、任务详情（阶段、统计、配置、校验差异导出、未迁移项、操作） | `web/src/views/migration` | ST-01 ~ ST-11 | T7-03 | 与原型一致 | 5 |

### 3.9 迭代 8：数据库迁移

目标：MySQL、PostgreSQL、Redis 同构迁移全流程

退出标准：MySQL 8.0 100 GB、PostgreSQL 14 100 GB、Redis 6.2 10 GB 完成结构、全量、增量，校验差异 0

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T8-01 | 节点 | 前置检查：3.9.1 全部条目与目标账号权限，逐项返回结果；不满足阻止启动 | `node/internal/migration/precheck` | DB-01 | T7-02 | 每个条目各造 1 个不满足样例，全部检出 | 2 |
| T8-02 | 节点 | 结构迁移：`mysqldump --no-data`、`pg_dump --schema-only` 导出并在目标执行；库、表、索引、视图、存储过程、触发器 | `node/internal/migration/schema` | DB-02 | T8-01 | 结构比对一致 | 2 |
| T8-03 | 节点 | 全量：按选择的库表生成 DataX 作业，并发分片 | `node/internal/migration/datax` | DB-03 | T8-02 | 100 GB 全量完成，行数一致 | 3 |
| T8-04 | 后端/节点 | 增量：db-sync 生产化（T0-08 基础上）：按主键幂等写入、事务顺序、延迟上报；无主键表只全量 | `db-sync/`、`node/internal/migration/dbsync` | DB-03 | T0-08、T8-03 | 持续写入 1 小时，延迟 P95 ≤ 5 秒 | 5 |
| T8-05 | 节点 | Redis：RedisShake 全量 + 增量 | `node/internal/migration/redisshake` | DB-03 | T7-01 | 10 GB 同步完成，键数一致 | 2 |
| T8-06 | 节点 | 校验：MySQL、PostgreSQL 按表行数 + 主键分段校验和；Redis 用 redis-full-check；差异明细 | `node/internal/migration/verifier` | DB-04 | T8-03、T8-05 | 人为制造差异全部检出 | 3 |
| T8-07 | 后端 | 数据库迁移任务：源实例从已识别数据库选择、库表选择、目标地址与账号（凭据流转同 T2-01） | `cma-migration` | DB-01 | T7-03、T5-04 | Oracle / SQL Server 不能创建任务 | 2 |
| T8-08 | 前端 | 数据库迁移：新建任务（源实例、库表树、目标、账号）、前置检查结果、详情（阶段、增量延迟、逐表校验）；评估页数据库卡片"迁移"入口 | `web/src/views/migration` | DB-01 ~ DB-04 | T8-07 | 与原型一致 | 3 |

### 3.10 迭代 9：集成、验收与 SaaS 上线

目标：PRD 第 8 章全部验收通过；SaaS 生产环境上线

退出标准：验收报告签署；生产环境监控告警就绪

| 编号 | 方向 | 任务 | 代码位置 | 需求 | 依赖 | 完成标准 | 人天 |
|---|---|---|---|---|---|---|---|
| T9-01 | 测试 | 端到端自动化：PRD 第 8 章 9 个模块的验收用例 | `e2e/`（Playwright） | PRD 第 8 章 | T8-08 | 全部用例在 test 环境通过 | 8 |
| T9-02 | 测试 | 性能测试：200 台采集 ≤ 10 分钟、列表 ≤ 2 秒、评估重算 ≤ 30 秒、迁移吞吐（PRD 第 4 章） | `perf/` | PRD 第 4 章 | T9-01 | 全部达标；不达标项形成整改任务 | 4 |
| T9-03 | 测试 | 安全测试：越权（4 角色）、跨租户、凭据明文扫描、模型调用抓包、审计完整性、依赖漏洞 | — | PRD 第 4 章、第 8 章 | T9-01 | 无高危问题 | 4 |
| T9-04 | 测试 | UI 走查：全部页面按 QDS-FE v1.1.0 第 5 章自查清单，1366 与 1440 两种宽度 | — | PRD 第 4 章界面 | T9-01 | 无异常折行、无横向滚动、无说明性文字残留 | 2 |
| T9-05 | 运维 | SaaS 部署：Helm 发布到 staging 与 prod；云数据库、Redis、对象存储；OpenTelemetry + Prometheus + Grafana + Loki 监控与告警 | `deploy/helm` | PRD 5.1 | T9-02 | staging 验收通过后发布 prod | 5 |
| T9-06 | 运维 | 交付文档：节点安装手册、命令白名单与 sudo 白名单清单、审计日志样例、5.2 / 5.3 部署要求，打包为客户安全审批材料 | `docs/delivery/` | PRD 第 4 章合规 | T9-01 | 材料可直接提交客户安全部门 | 3 |
| T9-07 | 全员 | 缺陷修复缓冲 | — | — | T9-01 | 验收前无 P0 / P1 级缺陷 | 10 |

---

## 4. 通用完成定义

每个任务合并前必须同时满足：

- 代码通过 lint；单元测试通过，领域层覆盖率 ≥ 80%、其余 ≥ 60%
- 新增与修改的 REST 接口已更新 OpenAPI 描述与 `docs/api/endpoints.md`（状态改为"已实现"），前端类型已重新生成
- 数据库变更通过新的 Flyway 脚本完成，不修改已发布的脚本；同步更新 `docs/database/schema.md` 与 `changelog.md`
- 协议、配置、组件端口变更同步更新 `docs/protocol/`、`docs/ops/`；技术决策写入 `docs/adr/`
- 新增的写操作已接入审计日志，新增接口已声明所需权限
- 新增页面遵循 QDS-FE v1.1.0，并通过第 5 章自查清单
- 合并请求标题写明任务编号与需求编号，如 `feat(T4-06, E-01): 6R 接入真实数据`；分支名 `feat/T4-06-sixr`
- 完成标准中的每一条都有对应的自动化测试或可复现的验证记录

---

## 5. 技术约定

| 项 | 约定 |
|---|---|
| REST 接口 | 前缀 `/api/v1`；资源名用复数；分页参数 `page`、`size`（≤ 100）；返回 `{code, message, data}`；错误码表见 `docs/api/errors.md`（T0-04） |
| 实时推送 | 任务进度、节点状态、助手回答使用 SSE，路径 `/api/v1/stream/...` |
| 节点协议 | `proto/cma/node/v1`；新增字段只追加、不改编号；控制台兼容当前与上一个协议版本 |
| 时间 | 数据库统一 `timestamptz`；接口返回 ISO 8601（带时区）；界面按用户时区显示 |
| 标识 | 业务主键 UUIDv7 |
| 配置 | 全部外部地址、密钥通过环境变量注入（`application.yml` 已列出）；不在代码与镜像中保存密钥 |
| 日志 | 结构化 JSON；不记录凭据、密码、AccessKey；IP 与主机名可记录 |

---

## 6. 文档交付

文档分为两类，开发过程中随代码一起更新，不在迭代末集中补写：

- **项目与过程文档（仓库根目录）**：`README.md`（项目说明）、`CHANGELOG.md`（版本变更）、`IMPLEMENTATION.md`（本实施计划与附录 B 任务进展）、`iterations/`（迭代交付报告与模板）。
- **工程技术文档（`docs/`，索引见 `docs/README.md`）**：`docs/REQUIREMENTS.md`、`docs/ARCHITECTURE.md`、`docs/UI-RULES.md`、`docs/adr/`、`docs/api/`、`docs/database/`、`docs/protocol/`、`docs/ops/`、`docs/delivery/`。

### 6.1 文档清单

| 文档 | 位置 | 更新触发 |
|---|---|---|
| `database/schema.md`、`database/changelog.md` | `docs/database/` | 每个 Flyway 脚本 |
| `api/README.md`、`api/errors.md` | `docs/api/` | 新增错误码 |
| `api/endpoints.md` | `docs/api/` | 接口实现或变更 |
| `api/openapi.json`、`web/src/api/generated/schema.d.ts` | `docs/api/`、`web/` | 每个迭代结束执行 `make openapi` 导出 |
| `protocol/node-v1.md` | `docs/protocol/` | 每次 proto 变更 |
| `adr/` | `docs/adr/` | 每个技术决策 |
| `ops/configuration.md` | `docs/ops/` | 新增环境变量 |
| `ops/deployment.md` | `docs/ops/` | 新增组件、端口或部署要求；T9-05、T9-06 完成全文 |
| `UI-RULES.md` | `docs/` | 随 QDS-FE 设计规范更新 |
| `IMPLEMENTATION.md`（含附录 B 任务进展） | 仓库根目录 | 每个任务完成后更新附录 B；规则调整时修订版本 |
| `iterations/iteration-N.md`（模板 `iterations/template.md`） | 仓库根目录 `iterations/` | 每个迭代结束，随迭代分支同一 PR 提交 |
| `CHANGELOG.md` | 仓库根目录 | 每个合并请求 |

### 6.2 各迭代文档产出

| 迭代 | 必须产出的文档 |
|---|---|
| 0 | ADR-09 ~ 13；`docs/api/errors.md` 定稿；`docs/ops/configuration.md` 补齐；`iterations/iteration-0.md` |
| 1 | `docs/database/`（账号、成员、节点、审计分区相关脚本与 FORCE RLS）；`docs/api/endpoints.md` 认证、项目与成员、节点、审计；`docs/protocol/node-v1.md` 会话流程定稿；`iterations/iteration-1.md` |
| 2 | `docs/database/`（采集任务、主机、快照）；`docs/api/` 采集任务、凭据、主机；命令白名单清单 `docs/delivery/whitelist.md`；`iterations/iteration-2.md` |
| 3 | `docs/database/`（指标分区、统计值）；`docs/api/` 清单导入、Agent、性能；`docs/protocol/node-v1.md` Agent 上报；sudoers 片段；`iterations/iteration-3.md` |
| 4 | `docs/database/`（应用、依赖、评估、风险、规则参数）；`docs/api/` 应用与依赖、评估、风险；云产品映射核对记录；`iterations/iteration-4.md` |
| 5 | `docs/database/`（调整、定版、问卷）；`docs/api/` 调整、定版、波次、问卷；`iterations/iteration-5.md` |
| 6 | `docs/api/` 报告、AI 助手、工作台；报告模板说明 `docs/delivery/report-template.md`；`iterations/iteration-6.md` |
| 7 | `docs/database/`（迁移任务、差异）；`docs/api/` 数据迁移；`docs/protocol/node-v1.md` 迁移任务与进度；`docs/ops/deployment.md` 迁移执行节点；`iterations/iteration-7.md` |
| 8 | `docs/api/` 数据库迁移前置检查；数据库源端准备手册 `docs/delivery/db-prerequisites.md`；`iterations/iteration-8.md` |
| 9 | `docs/ops/deployment.md` 全文；`docs/delivery/` 安全审批材料；`docs/api/openapi.json` 1.0.0；`CHANGELOG.md` 1.0.0；验收报告 `iterations/iteration-9.md` |

迭代退出标准增加一条：上表所列文档已更新并通过评审。

---

## 7. 测试与环境

| 层级 | 工具 | 运行时机 |
|---|---|---|
| 单元测试 | JUnit 5、Go test、Vitest | 每次提交 |
| 架构测试 | ArchUnit | 每次提交 |
| 集成测试 | Testcontainers（PostgreSQL、Redis、MinIO） | 每次合并请求 |
| 端到端测试 | Playwright + 测试主机池（T2-12） | 每日、迭代末 |
| 性能测试 | k6、自研采集压测工具 | 迭代 9，及每次涉及采集链路的大改动后 |

环境：dev（开发联调）、test（测试主机池与验收数据）、staging（SaaS 预发）、prod（SaaS 生产），与架构 10.5 一致；private-lab 二期启用。

---

## 8. 风险与门禁

| 风险 | 门禁 | 未通过时 |
|---|---|---|
| gRPC 长连接经客户代理不稳定 | T0-06 | 评估 WebSocket over HTTPS 作为替代传输层 |
| Agent 资源占用或短连接捕获率不达标 | T0-07 | 降低采样频率或改为仅采集长连接，PRD 中相应指标调整后再继续 |
| db-sync 增量一致性或延迟不达标 | T0-08 | 改用 Debezium + Kafka Connect 方案，迭代 8 增加 5 人天 |
| rclone 属性保留不满足 ST-06 | T0-09 | 对不满足的组合在 rclone 之后补一个属性同步步骤 |
| 云 API 拿不到 D-02 所需数据 | T0-10 | 缺失项改由主机内采集或客户导入补齐，PRD 中标注 |
| 映射数据与官方不一致 | T4-08 | 以官方目录为准修改数据文件，同步更新 PRD 3.5.2 |

技术验证结论在迭代 0 末评审；任一门禁未通过时，按"未通过时"一列调整后续任务，并更新本文档与架构文档。

迭代 0 评审决定（2026-12-16）：T0-07 采用"按内核能力分档"方案——eBPF 可用系统承诺 5 秒内捕获 < 1 秒短连接 ≥ 95%，无 eBPF 内核回退 1 秒轮询仅承诺长连接采集并标记"依赖不完整"（PRD V1.5 D-03/3.2.2、架构 V1.4 4.3/12 已同步）；T0-09 采用"rclone + 属性同步步骤"补齐 ST-06（ADR-12）；T0-10 缺失项由主机内采集或客户导入补齐（ADR-13）；相应调整 T3-01 ~ T3-07、T3-09、T3-10、T7-10、T7-12 的任务范围与人天（见第 3 章与第 2 章合计，约 +7.5 人天）。

---

## 9. 使用编码智能体推进

任务按"一个任务一次委派"交给编码智能体（ClaudeCode）。委派内容使用以下模板：

```
项目：/Users/zhengxin/Documents/AWS_Workspace/cloud-migration-agent/cloud-migration-assistant/
任务：<编号> <任务名称>
需求：<需求编号>（docs/REQUIREMENTS.md 对应章节）
代码位置：<代码位置>
依赖：<已完成的依赖任务>
完成标准：<完成标准>，并满足 IMPLEMENTATION.md 第 4 章
文档：按第 6 章更新对应文档（工程技术文档在 docs/，过程文档在仓库根目录 CHANGELOG.md、IMPLEMENTATION.md、iterations/）
约束：不改动 docs/REQUIREMENTS.md、docs/ARCHITECTURE.md（需要修订时写入汇报）；技术选型按成熟通用技术；新页面遵循 docs/UI-RULES.md
汇报：改动的文件、新增的测试与结果、更新的文档、未解决的问题
```

每个任务完成后在本文档附录 B 记录状态；每个迭代结束按 `iterations/template.md` 在迭代分支上输出 `iterations/iteration-N.md`，与任务提交在同一个 PR 中合并。

**按迭代批次提交与合并（每个迭代 1 个 PR / 1 次 PR CI）**：

1. 迭代开始从 `main` 建迭代分支 `feat/iter-N`，该迭代的全部任务共用此分支。
2. 迭代内每个任务：在迭代分支上本地提交，按第 4 章完成本地检查与验证（lint、相关模块测试、Trivy 等），**不推送、不开 PR、不触发远程 CI**；更新对应代码、文档、`CHANGELOG.md` 与附录 B 任务行。
3. 迭代全部任务完成后：在**同一迭代分支**上输出 `iterations/iteration-N.md` 迭代报告、更新附录 B 与 `CHANGELOG.md`，执行 `make openapi` 导出并完成本地全量检查；随后 `git push -u origin feat/iter-N` → 创建 **1 个迭代 PR**（包含本迭代全部任务与迭代报告；标题写明迭代、任务与需求编号，如 `feat(iter-2, D-01): 迭代 2 资源发现（T2-01 ~ T2-12）`）→ `gh pr checks --watch` → 通过后 `gh pr merge --squash --delete-branch` → 等合并后 main 的 CI 到 `ci-ok` → `git switch main && git pull`。
4. 附录 B 与迭代报告中的 PR 号在 PR 创建后补写并推送到同一迭代分支，不另开 PR。
5. 若某个任务需要提前合入以解除关键路径阻塞，先征得用户同意后再单独提 PR。
6. CI 触发条件与分支保护不变：每个 PR 触发 1 次 PR CI；PR 合并到 main 后仍触发 1 次 main 推送 CI（用于 edge 镜像与 main 健康检查）。

---

## 附录 A：P0 需求覆盖

| 需求 | 名称 | 实现任务 |
|---|---|---|
| PJ-01 | 创建项目 | T1-04、T1-11 |
| PJ-02 | 归档项目 | T1-04、T1-11 |
| PJ-03 | 成员管理 | T1-01、T1-05、T1-11 |
| PJ-04 | 权限控制 | T1-03、T1-11 |
| PJ-05 | 多租户隔离 | T1-02 |
| D-01 | 无代理批量采集 | T2-02、T2-03、T2-07、T2-10 |
| D-02 | 云平台 API 同步 | T0-10、T3-04、T3-05、T3-06、T3-07、T3-10 |
| D-03 | 轻量 Agent 采集 | T0-07、T3-01、T3-02、T3-03、T3-10 |
| D-04 | 混合采集合并 | T2-08、T2-11 |
| D-05 | 跳板机采集 | T2-04、T2-10 |
| D-06 | WinRM 准备 | T2-05、T2-10 |
| D-07 | 权限不足识别与补全 | T3-08 |
| D-08 | 失败处理与重试 | T2-06、T2-07、T2-10 |
| D-09 | 导入资产清单 | T3-09、T3-10 |
| D-10 | 中间件与数据库识别 | T2-09 |
| D-11 | 命令白名单与审计 | T1-06、T2-02 |
| P-01 | 持续采集 | T3-11、T3-12、T3-13 |
| P-02 | 统计值 | T3-13、T3-16 |
| P-03 | 断点补采 | T3-14、T3-16 |
| P-04 | 负载标签 | T3-15、T3-16 |
| P-05 | 先出初版评估 | T4-12 |
| A-01 | 依赖发现 | T4-02 |
| A-02 | 依赖拓扑 | T4-01、T4-04 |
| A-03 | 异常连接 | T4-03 |
| E-01 | 6R 策略 | T4-01、T4-06、T4-13 |
| E-02 | 目标规格 | T4-06、T4-13 |
| E-03 | 多云规格映射 | T4-07、T4-08、T4-13 |
| E-04 | 兼容性检查 | T4-09、T4-13 |
| E-05 | 许可证识别 | T4-10、T4-13 |
| E-06 | 存储评估 | T4-08、T5-01、T5-11 |
| E-07 | 网络与接入映射 | T4-08、T5-02、T5-11 |
| E-08 | 数据迁移估算 | T5-03、T5-11 |
| E-09 | 数据库迁移评估 | T5-04、T5-11 |
| E-10 | 风险清单 | T4-11、T4-13 |
| E-11 | 人工调整 | T5-05、T5-11 |
| E-12 | 评估定版 | T5-06、T5-11 |
| S-01 | 波次推荐 | T5-07、T5-11 |
| S-03 | 调研报告 | T6-01、T6-02、T6-09 |
| C-01 | 应用问卷 | T5-08、T5-10 |
| C-02 | 问卷填写 | T5-08、T5-10 |
| C-03 | 待确认事项 | T5-09、T5-10 |
| I-01 | 模型接入 | T6-03、T6-08 |
| I-02 | 规则问答 | T6-06、T6-08 |
| I-03 | 工具调用取数 | T6-04、T6-08 |
| I-04 | 数据脱敏 | T6-05、T6-08 |
| I-05 | 建议解释 | T6-07、T6-08 |
| I-06 | 文档生成 | T6-07、T6-08 |
| DB-01 | 迁移任务 | T8-01、T8-07、T8-08 |
| DB-02 | 结构迁移 | T8-02、T8-08 |
| DB-03 | 全量 + 增量 | T0-08、T8-03、T8-04、T8-05、T8-08 |
| DB-04 | 数据校验 | T8-06、T8-08 |
| ST-01 | 选择迁移源 | T7-03、T7-04、T7-05、T7-15 |
| ST-02 | 迁移前扫描 | T7-06、T7-15 |
| ST-03 | 过滤规则 | T7-07、T7-15 |
| ST-04 | 全量迁移 | T7-08、T7-15 |
| ST-05 | 增量同步 | T7-09、T7-15 |
| ST-06 | 属性保留 | T0-09、T7-10、T7-15 |
| ST-07 | 不迁移项清单 | T7-10、T7-15 |
| ST-08 | 限速与执行时间段 | T7-02、T7-11、T7-15 |
| ST-09 | 校验 | T7-12、T7-15 |
| ST-10 | 进度与日志 | T7-13、T7-15 |
| ST-11 | 耗时与流量估算 | T7-14、T7-15 |

全部 62 条 P0 需求均已分配到任务。

## 附录 B：任务状态

| 编号 | 状态 | 完成日期 | 备注 |
|---|---|---|---|
| T0-01 | 已完成 | 2026-12-14 | 三种 zsh 模式下 `make dev-check` 全部通过；`make verify` 37 秒通过（依赖已缓存）；脚本测试 21 个用例；`make proto` 可生成 |
| T0-02 | 已完成 | 2026-12-14 | GitHub Actions（ADR-14）；`ci-ok` 分支保护生效，PR #2 验证测试失败时合并被阻断；PR #3 依赖漏洞修复，main 推送 4 个镜像到 ghcr；`.trivyignore` 登记 6 个须大版本升级的漏洞，2027-03-14 复查 |
| T0-03 | 已完成 | 2026-12-14 | Java 由 protobuf-maven-plugin 生成、Go 由 `make proto` 生成，均不入库；Go 升至 1.26 以修复 gRPC 依赖漏洞；PR #4 |
| T0-04 | 已完成 | 2026-12-14 | 错误码定稿（21 个）、全局异常处理、分页、UUIDv7、安全基线、Testcontainers 基座（单元 34、集成 11）；MinIO 改为官方源码自建镜像（ADR-15）；PR #5 |
| T0-05 | 已完成 | 2026-12-15 | 请求封装、路由守卫、v-perm、令牌存储；springdoc + `make openapi` 生成 OpenAPI 与前端类型（ADR-16）；Element Plus 按需导入 + manualChunks 消除体积警告；Vitest 29 用例，覆盖率 96.4%；PR #8 |
| T0-06 | 已完成 | 2026-12-15 | 节点 gRPC 双向流 over mTLS、HTTP CONNECT 代理（配置或 HTTPS_PROXY 环境变量）、指数退避重连；控制台 mTLS 服务端与会话注册表；docker compose 验证环境（nginx 443 TLS 直通、tinyproxy、toxiproxy）实测 1000/1000 次断线重连全部恢复（P50 1076.9 ms、P95 8330.1 ms、最大 8609.5 ms）；TLS 直通/终止、负载均衡空闲超时、keepalive 建议与代理 HTTP/2 表现见 ADR-09 及附件；PR #10 |
| T0-07 | 已完成 | 2026-12-15 | `/proc/net/tcp{,6}` + `sock_diag` 1 秒轮询 + 内核 ≥4.18 CO-RE eBPF 补充（3/4 参数 tracepoint 自适应、失败自动回退并上报能力）、CPU≤2%/GOMEMLIMIT 自限；单元测试 41 个、覆盖率 95.2%（Linux 90.3%）；Docker 代表性矩阵 19 个发行版/架构组合 eBPF 模式 CPU 平均 1.34~1.90%、RSS 峰值 18.29~56.23 MB、短连接捕获率 100%，Ubuntu 24.04 ARM64 1 小时长跑 CPU 平均 1.59%、RSS 峰值 23.26 MB；轮询回退捕获率 41.4~45.5%（<95%，需产品决策 PRD 指标分档）；RHEL/银河麒麟/统信 UOS 待真实主机复核（ADR-10 及附件）；PR #15 |
| T0-08 | 已完成 | 2026-12-15 | db-sync Debezium 3.7.1.Final 嵌入式增量同步（MySQL 8.0→8.0、PostgreSQL 14→14，按主键幂等）；1000 万行源表各 100 TPS 持续写入 1 小时并中途重启，校验差异 0，延迟 P50/P95/P99 = 187/985/1150 ms（MySQL）、230/383/471 ms（PostgreSQL），P95 ≤ 5 s 门禁通过（ADR-11，附件含原始结果）；64 桶主键分段哈希校验器；54 个测试通过（core 覆盖率 93.2%、总体 80.3%）；升级 Debezium 至 3.7.1 并精简覆盖、删除 .trivyignore Jetty 两条豁免（Trivy 扫描通过）；新增 docs/ops/db-sync.md；PR #14 |
| T0-09 | 已完成 | 2026-12-15 | rclone v1.76.1 固定并校验 SHA256；实跑 11 个代表性组合（本地/NFSv4/SMB/SFTP 文件、MinIO S3 源→目标）：本地/NFS 文件属性与 MinIO 对象元数据全部保留，SMB/SFTP 权限位/属主/符号链接与对象存储类需在 rclone 后补属性同步步骤（ADR-12 门禁：通过，补齐方案已封装）；64 条 PRD 3.10.1 组合清单与支持矩阵见 ADR-12 附件，真实四家云与 NFSv3/Windows 待复核；Go 32 用例覆盖率 95.3%；PR #13 |
| T0-10 | 已完成 | 2026-12-15 | 四云 D-02 接口清单/权限策略 JSON/限流值（ADR-13 及附件，查询日期 2026-12-15）；`cloud` 统一 Provider/模型/能力声明/限流/重试 3 次/分页/脱敏与四云适配（mock 单测覆盖率 `cloud` 95.2%、各云 84.5%–88.3%）；2026-12-15 只读 AK 实测阿里云 cn-hangzhou、华为云 cn-north-1、腾讯云 ap-guangzhou、天翼云长沙42 资源池 200000002401 接口可达与签名通过（空资源项与腾讯监控数据待有资源复核）；缺失项（腾讯 COS 桶统计、天翼 ZOS 桶统计、内存/磁盘指标需 Agent 等）按门禁由主机内采集或客户导入补齐并列入 ADR-13 待 PRD 标注清单；Trivy HIGH/CRITICAL 0 漏洞；PR #12 |
| T1-01 | 已完成 | 2026-12-16 | `cma-auth` 登录（BCrypt）、访问令牌（HS256 JWT，15 分钟）、刷新令牌（不透明随机串，Redis 7 天，刷新时轮换）、退出、当前用户；连续 5 次失败锁定 15 分钟（V2 脚本 `app_user.failed_attempts` + V1 `locked_until`，到期自动解锁）；跨租户同邮箱登录须指定 `tenantId`；单元测试 60 个（cma-auth 覆盖率 domain 100%、app 100%、api 100%、infra 67.7%），集成测试 `AuthIT` 12 个，`mvn -B clean verify` 通过，Checkstyle 通过，Trivy HIGH/CRITICAL 0；`cma-platform` 新增全局 `UuidTypeHandler`（MyBatis 未内置 UUID 处理器）；父 pom 接入 JaCoCo 报告；已执行 `make openapi` 导出 4 个认证接口与前端类型；新增环境变量 `CMA_JWT_SECRET`（必填）；PR #19 |
| T1-02 | 已完成 | 2026-12-16 | `TenantContextFilter` 认证后写入租户上下文并在请求结束清理；MyBatis-Plus 租户插件自动追加 `tenant_id`（默认拦截，只放行 `tenant` / `app_user` / `flyway_*`，无上下文用哨兵租户）；`TenantAwareDataSource` 连接取出时 `set_config('app.tenant_id', …)`；`ObjectPathGuard` 校验对象路径前缀 `{tenant}/{project}/`（越界 `40301`）；单元测试 cma-platform 新增 21 个（tenant 100%、persistence 70.5%），集成测试 `TenantIsolationIT` 4 个：会话参数、插件过滤、行级安全对非属主角色生效、遍历全部 GET 接口读不到对方租户数据；`mvn -B clean verify` 通过、Checkstyle 通过。**决策与落地（2026-12-16，任务 #14）**：用户决定启用 FORCE ROW LEVEL SECURITY；V6 迁移新增不启用 RLS 的 `node_directory` 并对 18 张业务表重建 `tenant_isolation` 策略与启用 FORCE，节点注册/握手/gRPC 回调/定时任务与集成测试逐项建立租户上下文；详见 `docs/database/schema.md` 3.1 与 `CHANGELOG.md`；PR #19 |
| T1-03 | 已完成 | 2026-12-16 | `cma-common` 新增权限码注解 `@RequirePerm`、项目角色端口 `ProjectRoleResolver`、请求内角色上下文 `ProjectRoleContext`、客户数据范围 `CustomerScope`（客户读取未定版数据返回 `40303`）；`cma-auth` 新增 `PermissionInterceptor`（方法级/类级注解、路径变量→查询参数→`X-Project-Id` 依次解析项目、缺失或非成员 `40301`、格式非法 `40001`、未认证 `40101`）与注册配置；`cma-project` 新增 `MyBatisProjectRoleResolver`（按 `member` 表查项目角色）；单元测试 cma-common 8 个、cma-auth 12 个、cma-project 3 个（覆盖率 cma-common 81.2%、cma-auth 81.4%、cma-project 100%），集成测试 `PermissionIT` 5 个：PRD 2.1 权限表与 `Permission` 枚举一致性、4 角色 × 8 权限码逐接口放行/拒绝、非成员全拒、项目上下文三种来源与非法标识、未认证 `40101`；`mvn -B -pl cma-app -am verify` 通过、Checkstyle 通过。**说明**：`CustomerScope.requireFrozen()` 由后续评估/报告查询在读取未定版数据前调用，本任务只提供机制与测试；PR #19 |
| T1-04 | 已完成 | 2026-12-16 | `cma-project` 项目创建（创建人自动成为项目经理）、列表（只返回本人参与的项目并带出角色）、详情、编辑、归档、取消归档；领域层 `Project`（字段与日期校验、归档状态迁移）与 `Cloud`（aliyun / huawei / tencent / ctyun）；`cma-common` 新增 `ProjectStatus`、`ProjectStatusResolver`、`@AllowArchivedWrite`；`cma-auth` 新增 `ArchivedProjectInterceptor`（带项目上下文的写请求在已归档项目上统一返回 `40302`），项目标识解析抽取为 `ProjectIdResolver`；归档通过 `ActiveTaskStopper` 端口把未结束的采集任务置为 `stopped`；`cma-platform` 新增 `StringArrayTypeHandler` 与 `PlatformConfig`（UTC 时钟）；单元测试 cma-project 46 个（domain 91.8%、app 97.5%、infra 98.8%、api 由 `ProjectControllerTest` 覆盖）、cma-auth 新增 9 个、cma-platform 新增 5 个，集成测试 `ProjectIT` 9 个：创建人成为项目经理、列表只含本人项目、参数校验 `40001`、详情需成员、仅项目经理可编辑、归档后写接口 `40302` 且取消归档后恢复、归档停止进行中的采集任务、跨租户不可见；`mvn -B clean verify` 通过、Checkstyle 通过；已执行 `make openapi` 导出 6 个项目接口与前端类型。**用户决定（2026-12-16）**：采集任务状态词表保持正向白名单（只把 `pending` / `running` 置为 `stopped`），T2-07 定稿后改一行 SQL 补齐。理由：正向白名单失败模式是「漏停」——归档后任务仍在跑，但归档项目 API 层已只读（`40302`），影响可控且可人工补停；反向黑名单（非终态即停）失败模式是「误停已完成任务」、破坏数据语义，更危险。**遗留**：节点上报侧尚未拒绝已归档项目的写入，归档后仍在运行的采集任务可继续入账，待 T2 接入采集任务时一并处理。**说明**：数据保留期调整（PJ-06，P1）未纳入本任务；PR #19 |
| T1-05 | 已完成 | 2026-12-16 | `cma-project` 成员列表、按账号邀请（租户内已有账号直接加入）、按邮箱邀请客户（新建账号 + 7 天有效的一次性令牌 + 邀请邮件）、修改角色、移除成员，项目至少保留一名项目经理（`40901`）；Flyway `V3__member_invitation.sql` 新增 `invitation` 表（只存令牌摘要，不启用行级安全）；`cma-common` 新增 `Invitation`、`InvitationRepository`、`TokenDigests`；`cma-auth` 新增 `InvitationAcceptService` 与 `POST /api/v1/auth/invitations/{token}/accept`（设置密码并直接返回令牌）；`cma-platform` 新增 `MailSender` / `MailConfig`（未配置 SMTP 时只记录日志并返回邀请链接）；单元测试 cma-common 6、cma-auth 8、cma-platform 4、cma-project 27，集成测试 `MemberIT` 8 个：账号邀请、客户邮箱邀请并接受邀请后只能看到被邀请项目、令牌一次性有效、重复邀请 `40901`、按邮箱邀请服务方角色 `40001`、非项目经理 `40301`、保留至少一名项目经理、移除后权限失效、归档项目写接口 `40302`；`mvn -B clean verify` 通过、Checkstyle 通过；已执行 `make openapi`。**说明**：邀请令牌有效期 7 天、密码至少 8 位为本期取值（PRD 未规定）；邮件未配置时由项目经理手工转发邀请链接；PR #19 |
| T1-06 | 已完成 | 2026-12-16 | Flyway `V4__audit_log.sql`：`audit_log` 增加 `project_id` 与索引 `(tenant_id, project_id, created_at desc)`，预建当月与下月分区；`cma-platform` 新增 `AuditService` / `JdbcAuditService`（从请求上下文取租户与操作人，登录等无上下文场景显式传入；写入失败只记录日志，不影响业务事务）、`AuditActions`、`AuditQueryService`（按项目分页查询、按动作与起止时间过滤、导出 UTF-8 带 BOM 的 CSV，`detail` 以 JSON 对象返回）、`AuditPartitionMaintainer`（每日 02:10 预建当月与下月分区，删除上界早于「今天 − 180 天」的分区）与 `AuditController`（`GET /projects/{projectId}/audit-logs` 与 `/export`，权限码 `WORKBENCH`，导出动作本身写入 `EXPORT`）；登录成功/失败/锁定、接受邀请、项目创建/编辑/归档/取消归档、成员邀请/改角色/移除全部接入审计；单元测试 cma-platform 新增 19 个（audit 包覆盖率 70.3%，模块整体 66.3%），集成测试 `AuditIT` 11 个：登录成功与失败、连续失败锁定、邀请接受、项目与成员操作、分页与过滤、非法参数 `40001`、导出 CSV 并记录导出、跨租户与跨项目不可见、客户角色 `40301`、分区覆盖当月与下月；`mvn -B clean verify` 通过、Checkstyle 通过；已执行 `make openapi` 导出 2 个审计接口。**说明**：PRD 第 4 章要求的采集命令、凭据使用、人工调整、定版、报告导出、模型调用审计已在 `AuditActions` 登记动作，由 T2-01 / T2-02 / T4 / T5 / T6 落地时调用统一入口；退出登录接口免认证且 PRD 未要求，未纳入审计；PR #19 |
| T1-07 | 已完成 | 2026-12-16 | `cma-platform` 新增 `MinioObjectStore` 实现 `ObjectStore`；`ObjectStore` 端口收紧为显式传入 `projectId`：`put(projectId, key, …)` 只接受项目内相对路径并返回完整对象路径（供落库），`get` / `delete` 接受完整路径但必须落在当前租户与指定项目之下；每次读写前经 `ObjectPathGuard` 校验 `{tenantId}/{projectId}/` 前缀，跨租户与跨项目 `40301`、路径为空或含上级目录 `40001`、对象不存在 `40401`（删除不存在对象静默忽略）、存储不可用 `50001`、缺租户上下文 `40101`；对象大小未知时按 5 MiB 分片上传；单元测试 `MinioObjectStoreTest` 15 个，集成测试 `ObjectStoreIT` 5 个：项目内上传/下载/删除往返、同名覆盖、跨租户读写隔离、同租户跨项目拒绝、非法路径与缺租户上下文；`storage` 包覆盖率 41.0% → 70.2%，模块整体 70.2%；`mvn -B clean verify` 通过、Checkstyle 通过。**说明**：本任务只提供端口与实现，不含 HTTP 上传/下载接口（由 T3 资产清单导入、T5 报告、T7 迁移日志接入）；上传大小限制由 HTTP 层 `spring.servlet.multipart` 控制；PR #19 |
| T1-08 | 已完成 | 2026-12-16 | Flyway `V5__node_registration.sql`：`node` 增加 `project_id` / `registered_at` / `cert_serial` / `last_seq` / `revoked_at` 与索引 `(tenant_id, project_id, last_seen desc)`，新增 `node_registration_token`（只存令牌摘要，不启用行级安全）与 `node_upload`（`(node_id, seq)` 账本，启用行级安全）；`cma-node-gateway` 新增内置 CA（`BouncyCastleNodeCertificateAuthority`，EC P-256 自签、10 年；未显式配置时自动生成到 `CMA_NODE_CA_DIR` 并 `warn` 提示备份）、节点注册（`POST /api/v1/nodes/register` 免认证：令牌有效性与单次使用、并发 `markUsed`、CSR 签名校验、签发 CN = 节点标识的 1 年期客户端证书，私钥不离开节点）、项目级节点管理（生成注册令牌与注销节点权限码 `TASK`，列表 `WORKBENCH`）、握手鉴权（证书 CN 必须等于 `Hello.node_id`，否则 `40301`；未注册 `40401`；已注销 `40301`）、心跳与在线判定（由 `last_seen` 派生，90 秒未收到即离线，不落库）、按 `(node_id, seq)` 幂等入账、gRPC 流内续签（`CertRenewRequest` / `CertRenewResponse`，到期前 30 天）、离线会话清理（默认 30 秒扫描，账本每日清理 14 天前记录）；`node.proto` 追加续签消息（向后兼容）；`cma-auth` 放行注册接口、租户插件放行 `node_registration_token`；单元测试 cma-node-gateway 共 100 个（新增 42 个补齐 `infra` 与 `api` 包：`BouncyCastleNodeCertificateAuthorityTest` 9、`NodeCertificateAuthorityPropertiesTest` 3、`JdbcNodeRepositoryTest` 9、`JdbcNodeRegistrationTokenRepositoryTest` 6、`JdbcNodeUploadLedgerTest` 4、`NodeSessionSweeperTest` 6、`NodeControllerTest` 4、`NodeRegistrationControllerTest` 1），集成测试 `NodeIT` 6 个：注册往返与证书字段、令牌单次有效、令牌无效 `40001`、节点列表与在线状态、注销后握手被拒、跨项目注销 `40401`；模块覆盖率（jacoco 排除 protobuf 生成代码 `com.cma.node.v1`）10.7% → 90.5%：`api` 100%、`domain` 100%、`infra` 93.6%、`grpc` 84.7%、`app` 79.2%；`mvn -B clean verify` 通过、Checkstyle 通过；已执行 `make openapi` 导出 4 个节点接口。**修复**：补测试时发现显式配置的 EC CA 无法签发证书——`signatureAlgorithm` 按 `getAlgorithm() == "EC"` 判断，而 PEM 读回的 EC 私钥 algorithm 为 `"ECDSA"`，误选 RSA 签名算法抛 `InvalidKeyException`；自动生成的 CA 不受影响，显式配置 CA 的部署必然失败（正是多副本生产环境要求的方式）。已改为按 `ECPrivateKey` / `RSAKey` 接口判断，并在构造阶段校验 CA 私钥类型。**用户决定**：① 节点注册令牌与注销节点权限码由原设计的 `VIEW` 改为 `TASK`（仅交付工程师可注册/注销节点，`endpoints.md` 已同步修正）；② 节点虽为租户级资源但按项目注册，`node` 表增加 `project_id`，`/nodes` 接口走现有 `@RequirePerm` 项目角色校验；③ 注册走 REST（令牌换证书）、续签走 gRPC 流内通道。**用户决定（2026-12-16 追加）**：④ **生产环境禁用 CA 自动生成**——`application-prod.yml` 增加 `cma.node-gateway.ca.auto-generate: false`，缺失 CA 即启动失败，把备份变成部署前置条件；`deploy/offline/install.sh` 首次安装时用 openssl 生成 CA 到 `./data/console/ca`（私钥 600）并提示备份，compose 默认把 `CMA_NODE_CA_CERT` / `CMA_NODE_CA_KEY` 指向该卷，既有自动生成部署可零中断升级。⑤ **修复部署默认跑 `dev` profile**——`CMA_PROFILE` 未设置时默认 `dev`，而 `SecurityConfig` 只在 `dev` / `test` / `it` 下对 `/v3/api-docs` 放行，导致 compose 与 Helm 部署都免认证公开全部接口清单，且 `application-prod.yml` 的 OpenAPI 关闭与 CA 禁用均不生效；compose 与 Helm 已改为默认 `CMA_PROFILE=prod`（Helm 新增 `profile` 值）。**仍待评审**：多副本部署必须共用同一份 CA（各副本各自生成会导致节点握手随机失败），Helm 要求挂载 `cma-node-ca` 密钥；CA 私钥丢失后已注册节点无法续签、只能全部注销重新注册，需纳入生产备份范围。**说明**：证书有效期 1 年、续签窗口 30 天、注册令牌 24 小时单次使用、账本保留 14 天（节点本地队列保留 7 天）为本任务取值；节点侧 `session` 实现（握手、心跳、重连、续签发起）属 T1-09；PR #19 |
| T1-09 | 已完成 | 2026-12-16 | 节点侧 `node/internal/certkit`（EC P-256 密钥生成、CSR、证书解析、CA 链按 DER 去重合并、证书与私钥配对校验后原子写盘）与 `node/internal/register`（`cma-node register` 子命令：注册令牌换证书，写 `node.crt` / `node.key`（600）/ `ca.crt` 并渲染 `node.yaml`；参数 `--token` `--console` `--grpc-addr` `--name` `--config` `--data-dir` `--proxy` `--bootstrap-ca` `--insecure` `--timeout`；明文 HTTP 提交令牌时告警；令牌无效不留残留文件）。`node/internal/session` 改造：心跳 / Hello / `CertRenewRequest` 一律 `seq = 0`（控制台不入账本、不回 Ack），业务上报序号改由调用方提供（`Send(seq, body)`，非法消息不消耗序号），新增 `SeqSource` 接口与进程内实现（T1-10 换 SQLite 持久实现）；接入 gRPC keepalive（`Time=30s`、`Timeout=10s`、`PermitWithoutStream=true`），控制台 `grpc.server` 同步放行 `permit-keep-alive-time=10s`；证书续签（到期前 30 天，握手后立即复查 + 每小时复查，同一连接只允许一个在途请求；校验配对 → 由响应 CA 签发 → CN 等于自身节点标识，任一步失败不动磁盘；写盘成功后立即重连验证新证书，不退避、不回调 `OnDisconnect`）；`cma-node` 记录每次握手成功日志。Go 覆盖率 `session` 86.2%、`certkit` 80.6%、`register` 84.0%；`make lint`、`go test ./...`、`mvn -B clean verify`（含 72 个集成测试）全部通过。**完成标准验证**：`deploy/test/t1-09/` 端到端联调（openssl CA + mTLS + prod profile）实测注册后 2 秒上线、**控制台重启后 8 秒恢复连接**（标准 ≤ 60 秒）、心跳账本行数 0。**修复**：① 签发证书的 issuer DN 经字符串往返被重新编码（`UTF8STRING` → `PRINTABLESTRING`），与 CA 的 `RawSubject` 字节不一致，Go 客户端因此不发送客户端证书、服务端返回 `tls: certificate required`；**显式配置 CA（生产强制路径）必然命中**，自动生成的 CA 不受影响。改为使用 CA 主题的原始 DER 并补回归测试。② 开发脚本在 macOS bash 3.2 下把全角标点吞进变量名导致 `unbound variable`（`scripts/dev-check.sh`、`scripts/test/dev-check_test.sh`、`db-sync/scripts/t0-08-longrun.sh`），已统一加花括号。**用户决定**：① 序号语义——心跳不带序号、上报序号持久化（理由：原实现序号为 `runOnce()` 局部变量，重连后归零，控制台账本保留 14 天会静默丢弃重复序号的数据；心跳入账本还会让 1000 节点 14 天约 6 GB）；② 续签成功后立即重连验证新证书。ADR-09 已补「变更记录」，`docs/protocol/node-v1.md` 补「序号语义」与「证书续签」小节，`docs/ops/configuration.md` 补注册命令参数表、续签与网关 keepalive 说明；PR #19 |
| T1-10 | 已完成 | 2026-12-16 | `node/internal/buffer` 用 SQLite（`data_dir/upload.db`，WAL、单连接）缓存断连期间的业务上报。**序号在入队时分配并持久化**——水位存 `queue_meta.last_seq`，队列清空或节点重启后仍继续递增（`TestSeqSurvivesReopenAndQueueDrain` 覆盖），这是 T1-09 决定「上报序号持久化」的落地；保留 7 天（按入队时间判断，超期丢弃并写日志、累加 `dropped_total`，与是否已发送无关）；握手成功后按序号升序续传、收到控制台 `Ack` 后按前缀删除（同一条流内 Ack 单调不减，故可按前缀删除，删除后重连不重发已确认消息）；续传窗口 32 条、确认等待 30 秒，超时重发（控制台按 `(node_id, seq)` 幂等入账，重发不产生重复数据）；发送失败立即返回，留待下次握手成功后续传；握手、心跳与证书续签不入队列，被拒绝的消息不消耗序号；`Enqueue` 忽略调用方预设的 `seq`。`session` 新增 `Options.OnAck`；`cma-node` 启动时打开队列、清理过期消息并打印概况，握手成功后串行续传（互斥，重连后旧协程在下一次发送失败时退出）、收到 Ack 即删除。节点新增纯 Go 的 SQLite 驱动 `modernc.org/sqlite` v1.64.0（节点以 `CGO_ENABLED=0` 构建，不能用 cgo 版本；`modernc.org/libc` 等为其传递依赖）。**完成标准验证**：`TestOffline24HoursThenResumeDeliversEverything` 模拟断网 24 小时（48 条、每 30 分钟一条）并重启节点，恢复后 48 条按序号完整、不重复送达且一条未丢弃。包覆盖率 84.0%；`go vet ./...`、`gofmt`、`go test ./...` 全部通过。**说明**：队列参数固定无需配置；当前**没有条数或字节上限**，长时间断网需关注 `data_dir` 分区容量（已在 `docs/ops/configuration.md` 标注）；业务上报的生产者由 T2 采集任务接入，届时再做端到端联调；PR #19 |
| T1-11 | 已完成 | 2026-12-16 | 前端登录页与项目设置（`web/src/views/login`、`web/src/views/invite`、`web/src/views/projects`、`web/src/views/project`、`web/src/layouts/AppLayout.vue`）。登录页：邮箱 + 密码，邮箱存在于多个租户时按后端 `40001` 的字段错误追加租户标识输入，错误提示与字段错误内联展示；受邀成员设置密码页 `/invitations/:token`（密码至少 8 位、两次输入一致，成功后直接登录，对应 T1-05 的邀请链接）；项目列表页（列表、进入、创建项目，创建人自动成为项目经理）；项目设置页（项目信息编辑、归档与取消归档、成员列表 / 邀请 / 改角色 / 移除、PRD 2.1 权限矩阵、当前角色与归档标签）。布局外壳接入真实菜单：`AppLayout` 用 `visibleMenus` 按当前项目角色过滤（无权限菜单不显示、未选项目时隐藏需要项目上下文的菜单），顶栏项目切换、角色标签与退出登录，菜单图标改用 `@element-plus/icons-vue` 组件渲染（原模板用图标字体类名，项目未引入图标字体）。会话存储扩展为账号、刷新令牌、项目列表与当前项目（角色、归档状态），项目选择持久化到 `localStorage`；路由守卫首次进入时先恢复会话（`bootstrapSession`，单飞）再判断权限，需要项目上下文的页面在未选项目时跳项目列表。请求层新增访问令牌过期时用刷新令牌单飞刷新并重试原请求（认证接口自身不触发、重试只一次、并发请求共用同一次刷新，刷新失败才清理会话并跳登录）。**修复**：① 归档项目此前只保留 `VIEW`，把只读的 `WORKBENCH` 一并隐藏，与后端归档守卫（只拦写方法）不一致，改为按只读权限码（`VIEW`、`WORKBENCH`）保留；② 客户角色此前可进入资源清单与评估规划，与 PRD 2.1「仅已定版结果」不符，未定版时隐藏并由守卫拦截（后端对应 `40303`；定版接口在 T5 落地，`hasFrozenVersion` 暂恒为 false）；③ `v-loading` 未注册（组件按子路径自动导入时指令不随之注册），`main.ts` 显式注册 `ElLoadingDirective`。**验证**：Vitest 77 个用例（新增登录页与项目设置页组件测试、菜单按四角色与归档/定版过滤、会话加载与退出、认证与项目接口、令牌刷新与重试），覆盖率 96.5%（阈值 60%）；`npm run typecheck`、`npm run lint`、`npm run build` 全部通过。**说明**：前端未做浏览器端到端联调，接口契约以 `docs/api/openapi.json` 与后端实现为准；PR #19 |
| T1-12 | 已完成 | 2026-12-16 | 前端采集节点管理（`web/src/views/discovery/nodes/NodesPanel.vue`，作为「采集任务」页的页签）。控制台新增 `GET /api/v1/stream/nodes?projectId=…`（SSE，WORKBENCH）：订阅即下发快照，之后每 2 秒比对、有变化才推送（节点上线后 5 秒内刷新），空闲每 15 秒发注释帧保活，单条连接最长 5 分钟、单项目并发订阅上限 20（超出 `40901`）；新增 `GET /api/v1/projects/{projectId}/nodes/registration-info` 返回节点可达的 gRPC 地址（`cma.node-gateway.public-grpc-address`，环境变量 `CMA_NODE_PUBLIC_GRPC_ADDR`）。前端生成可直接执行的注册命令（模式、节点名、接入地址 → 令牌 → `cma-node register` 命令与启动命令），节点列表展示模式、版本、在线状态、最后心跳、证书到期、最后序号并支持注销；用 `fetch` + `ReadableStream` 解析 SSE 帧（`EventSource` 无法自定义请求头），断线指数退避重连、401 先刷新令牌。**注意**：推送映射不声明 `produces`，客户端 `Accept` 须同时包含 `application/json`，否则业务错误响应会因内容协商失败变成 406。compose 暴露节点 gRPC 端口、Helm 与配置文档同步。**验证**：Vitest 新增 21 个用例、覆盖率 96.4%；服务端新增单元测试 12 个、`NodeIT` 新增 2 个；`npm run typecheck`、`npm run lint`、`npm run build`、`make lint`、`mvn -B clean verify` 全部通过；PR #19 |
| T2-01 | 未开始 | | |
| T2-02 | 未开始 | | |
| T2-03 | 未开始 | | |
| T2-04 | 未开始 | | |
| T2-05 | 未开始 | | |
| T2-06 | 未开始 | | |
| T2-07 | 未开始 | | |
| T2-08 | 未开始 | | |
| T2-09 | 未开始 | | |
| T2-10 | 未开始 | | |
| T2-11 | 未开始 | | |
| T2-12 | 未开始 | | |
| T3-01 | 未开始 | | |
| T3-02 | 未开始 | | |
| T3-03 | 未开始 | | |
| T3-04 | 未开始 | | |
| T3-05 | 未开始 | | |
| T3-06 | 未开始 | | |
| T3-07 | 未开始 | | |
| T3-08 | 未开始 | | |
| T3-09 | 未开始 | | |
| T3-10 | 未开始 | | |
| T3-11 | 未开始 | | |
| T3-12 | 未开始 | | |
| T3-13 | 未开始 | | |
| T3-14 | 未开始 | | |
| T3-15 | 未开始 | | |
| T3-16 | 未开始 | | |
| T4-01 | 未开始 | | |
| T4-02 | 未开始 | | |
| T4-03 | 未开始 | | |
| T4-04 | 未开始 | | |
| T4-05 | 未开始 | | |
| T4-06 | 未开始 | | |
| T4-07 | 未开始 | | |
| T4-08 | 未开始 | | |
| T4-09 | 未开始 | | |
| T4-10 | 未开始 | | |
| T4-11 | 未开始 | | |
| T4-12 | 未开始 | | |
| T4-13 | 未开始 | | |
| T5-01 | 未开始 | | |
| T5-02 | 未开始 | | |
| T5-03 | 未开始 | | |
| T5-04 | 未开始 | | |
| T5-05 | 未开始 | | |
| T5-06 | 未开始 | | |
| T5-07 | 未开始 | | |
| T5-08 | 未开始 | | |
| T5-09 | 未开始 | | |
| T5-10 | 未开始 | | |
| T5-11 | 未开始 | | |
| T6-01 | 未开始 | | |
| T6-02 | 未开始 | | |
| T6-03 | 未开始 | | |
| T6-04 | 未开始 | | |
| T6-05 | 未开始 | | |
| T6-06 | 未开始 | | |
| T6-07 | 未开始 | | |
| T6-08 | 未开始 | | |
| T6-09 | 未开始 | | |
| T6-10 | 未开始 | | |
| T6-11 | 未开始 | | |
| T7-01 | 未开始 | | |
| T7-02 | 未开始 | | |
| T7-03 | 未开始 | | |
| T7-04 | 未开始 | | |
| T7-05 | 未开始 | | |
| T7-06 | 未开始 | | |
| T7-07 | 未开始 | | |
| T7-08 | 未开始 | | |
| T7-09 | 未开始 | | |
| T7-10 | 未开始 | | |
| T7-11 | 未开始 | | |
| T7-12 | 未开始 | | |
| T7-13 | 未开始 | | |
| T7-14 | 未开始 | | |
| T7-15 | 未开始 | | |
| T8-01 | 未开始 | | |
| T8-02 | 未开始 | | |
| T8-03 | 未开始 | | |
| T8-04 | 未开始 | | |
| T8-05 | 未开始 | | |
| T8-06 | 未开始 | | |
| T8-07 | 未开始 | | |
| T8-08 | 未开始 | | |
| T9-01 | 未开始 | | |
| T9-02 | 未开始 | | |
| T9-03 | 未开始 | | |
| T9-04 | 未开始 | | |
| T9-05 | 未开始 | | |
| T9-06 | 未开始 | | |
| T9-07 | 未开始 | | |
