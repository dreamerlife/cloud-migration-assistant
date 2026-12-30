# 云迁移助手 系统架构设计文档

## 文档信息

| 项 | 内容 |
|---|---|
| 产品名称 | 云迁移助手 |
| 文档版本 | V1.6 |
| 发布日期 | 2026-12-30 |
| 负责人 | 郑鑫 |
| 需求依据 | 《云迁移助手 产品需求文档》V1.6（`REQUIREMENTS.md`） |
| 界面规范 | QDS-FE v1.1.0 |

### 修订记录

| 版本 | 日期 | 修订人 | 内容 |
|---|---|---|---|
| V1.0 | 2026-12-11 | 郑鑫 | 初版 |
| V1.1 | 2026-12-11 | 郑鑫 | 技术选型改为成熟通用技术：Redis、MinIO、mysqldump |
| V1.2 | 2026-12-11 | 郑鑫 | 与 PRD V1.4 对齐：迁移执行节点独立镜像、数据库前置检查；定稿 |
| V1.3 | 2026-12-15 | 郑鑫 | 写回迭代 0 实施决定：实施补充设计决定 5 处、Go 1.26、GitHub Actions CI、MinIO 自建镜像、OpenAPI 生成方式；补登记 ADR-09、ADR-14 ~ ADR-16 |
| V1.4 | 2026-12-16 | 郑鑫 | 按迭代 0 技术验证评审写回：Agent 短连接采集按内核能力分档与回退标记（ADR-10）、rclone 固定版本与属性同步步骤（ADR-12）、云 API 缺失项经能力上报与主机内采集/客户导入补齐（ADR-13）；需求依据更新为 PRD V1.5 |
| V1.5 | 2026-12-16 | 郑鑫 | 按迭代 1 评审修订 5.4 多租户隔离：FORCE ROW LEVEL SECURITY、`node_directory` 与无租户上下文路径（节点注册/握手/gRPC 回调/定时任务）、非超级用户应用账号与备份恢复约束；10.1 注明仓库只发布工程与发布文档，实施计划/任务进展/迭代报告由项目本地维护 |
| V1.6 | 2026-12-30 | 郑鑫 | 项目角色集合、请求级权限并集、数据迁移和并发项目经理保护，见 ADR-17 |

---

## 1. 架构目标与约束

### 1.1 架构驱动因素

| 来源 | 要求 | 对架构的影响 |
|---|---|---|
| PRD 5.1 | SaaS 与私有化使用同一套代码和数据模型 | 所有外部依赖抽象为接口，按部署形态切换实现；不依赖任何单一云厂商的 PaaS 服务 |
| PRD 5.1 | 凭据不出客户网络；SaaS 版客户不开放入向端口 | 采集节点部署在客户内网，主动向控制台发起出向长连接；凭据只在采集节点加密保存 |
| PRD PJ-05 | SaaS 多租户数据隔离 | 所有业务表带 `tenant_id`，应用层过滤与数据库行级安全（RLS）双重保护 |
| PRD 3.2 / 3.3 | 单项目十余台至 200 台主机；Agent CPU ≤ 2%、内存 ≤ 100 MB | 控制台按中等规模设计，采用模块化单体；Agent 使用无运行时依赖的单文件程序 |
| PRD 3.5 / E-12 | 评估结果可人工调整、可定版且不可修改 | 评估结果按"自动结果 + 调整记录 + 版本快照"三层存储 |
| PRD I-01 ~ I-04 | OpenAI 协议接入模型；无模型时规则问答；发往模型的数据脱敏 | 规则问答与模型问答共用同一组查询工具；脱敏在模型网关统一处理 |
| PRD 3.9 / 3.10 | 数据库、对象存储、文件迁移集成开源工具 | 迁移执行节点只负责编排，引擎以独立进程运行，按插件接入 |
| 选型原则 | 优先采用成熟、通用的开源技术 | 以生态成熟度和团队熟悉度为准；某项技术难以满足需求时，经架构决策评估后更换 |

### 1.2 质量属性目标

| 属性 | 目标 | 对应设计 |
|---|---|---|
| 性能 | 200 台主机配置采集 ≤ 10 分钟；列表加载 ≤ 2 秒；评估重算 ≤ 30 秒 | 采集节点 50 并发；指标在采集节点预聚合；评估结果持久化，增量重算 |
| 可用性 | 采集节点断连后本地缓存 7 天并自动续传 | 采集节点内置本地存储与上报队列 |
| 安全 | 凭据 AES-256 加密；TLS 1.2+；全量审计 | 见第 8 章 |
| 可扩展 | 新增一家云只需新增一个适配插件 | 云厂商适配层 SPI（6.2） |
| 可部署 | 私有化可在无公网环境运行 | 离线安装包；规格目录离线更新；模型可选 |

### 1.3 实施中补充的设计决定

实施计划 1.1 中 PRD 与本文档未写明、实施时统一的做法（随 V1.3 写回）：

| 问题 | 设计决定 | 对应任务 |
|---|---|---|
| 凭据如何录入（控制台不保存凭据） | 用户在控制台录入，控制台只在内存中经节点长连接转发给节点，节点加密保存；控制台只保存凭据别名 | T2-01 |
| 数据库评估（E-09）的数据从哪来 | 客户提供数据库只读账号，由采集节点连接数据库采集；凭据流转方式同主机凭据 | T5-04 |
| Web 配置与证书如何读取（E-07、3.2.1） | 白名单增加 `nginx -T`、`httpd -S`，由 Linux 采集器解析 | T2-03 |
| 节点在控制台的入口 | 采集任务页增加“采集节点”页签：注册命令、节点列表与在线状态 | T1-12 |
| 应用如何维护 | 资源清单与评估页支持创建应用、设置重要性与“使用 SaaS 替代”、批量归属主机 | T4-01 |

---

## 2. 总体架构

### 2.1 逻辑架构

```
┌───────────────────────────────── 管理控制台（SaaS：服务方云上 / 私有化：客户内网）─────────────────────────────────┐
│                                                                                                                    │
│  Web 前端（Vue 3 + Element Plus + QDS-FE）                                                                         │
│      │ HTTPS REST / SSE                                                                                            │
│  ┌───┴────────────────────────────────── 控制台服务（Spring Boot 模块化单体）────────────────────────────────────┐ │
│  │ 接入层：认证鉴权 · 租户上下文 · 权限 · 审计 · 限流                                                            │ │
│  │ 业务层：项目 │ 资源发现 │ 性能画像 │ 依赖分析 │ 迁移评估 │ 方案输出 │ 客户沟通 │ 数据迁移 │ AI 助手           │ │
│  │ 平台层：规则引擎 · 任务调度 · 报告引擎 · 云厂商适配层（阿里云/华为云/腾讯云/天翼云）· 模型网关 · 节点网关     │ │
│  └───┬──────────────────────┬──────────────────────┬──────────────────────┬──────────────────────────────────────┘ │
│      │                      │                      │                      │                                        │
│  PostgreSQL 15         Redis 7（缓存/锁/队列）   MinIO（报告/附件）       模型服务（可选，OpenAI 兼容）              │
└──────────────────────────────────────────────▲─────────────────────────────────────────────────────────────────────┘
                                               │ gRPC over mTLS（TCP 443，采集节点主动发起的出向双向流）
┌──────────────────────────────── 客户网络（每个隔离网段一个节点）───────────────────────────────────────────────────┐
│  采集节点（Go 单文件程序）                       迁移执行节点（Go 程序 + 迁移工具，独立镜像）                       │
│   · 无代理采集（SSH / WinRM / 跳板机）            · 对象存储与文件迁移：rclone                                     │
│   · 云 API 同步                                   · 数据库迁移：DataX、db-sync（Debezium 嵌入式）、RedisShake     │
│   · Agent 接入（TCP 8443）                        · 校验、进度上报                                                 │
│   · 凭据保险箱、本地缓存、预聚合                                                                                   │
│      ▲ gRPC over mTLS                                                                                              │
│  轻量 Agent（Go，按需安装在目标主机）                                                                              │
└────────────────────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

### 2.2 组件清单

| 组件 | 部署位置 | 语言 | 职责 | 对应需求 |
|---|---|---|---|---|
| Web 前端 | 控制台 | TypeScript | 全部页面与交互 | 全部 |
| 控制台服务 | 控制台 | Java 21 | 业务逻辑、数据存储、调度、报告、AI | 3.1 ~ 3.10 |
| 采集节点 | 客户内网 | Go | 采集、凭据保管、Agent 接入、缓存续传 | 3.2、3.3 |
| 轻量 Agent | 目标主机 | Go | 细粒度性能与连接采集 | D-03 |
| 迁移执行节点 | 客户内网或目标云 VPC | Go（编排）+ 内置工具（JRE 21、Python 3、rclone、DataX、mysqldump、pg_dump、RedisShake） | 迁移任务编排与引擎管理 | 3.9、3.10 |
| db-sync | 迁移执行节点内 | Java 21 | MySQL、PostgreSQL 增量同步 | DB-03 |
| 模型服务 | SaaS 公有服务 / 客户内网 | — | 由 DeepSeek、通义千问提供，产品不自带 | I-01 |

---

## 3. 技术架构

### 3.1 技术栈

| 层 | 选型 | 选型理由 |
|---|---|---|
| 前端框架 | Vue 3.5、Vite、TypeScript、Pinia、vue-router | 与 QDS-FE 一致 |
| 前端组件 | Element Plus、UnoCSS、ECharts | 与 QDS-FE 一致 |
| 前端基础模板 | Art Design Pro | QDS-FE 页面模板依赖其表格与搜索栏组件 |
| 后端框架 | Java 21、Spring Boot 3、Spring Security | 生态成熟，覆盖报告、模型、数据库驱动 |
| 持久层 | MyBatis-Plus、Flyway | 自带多租户插件；数据库版本化迁移 |
| 主数据库 | PostgreSQL 15 | 支持 JSONB、分区表、行级安全；私有化部署简单 |
| 缓存与队列 | Redis 7 | 缓存、分布式锁、Stream 队列一个组件解决 |
| 文件存储 | MinIO（S3 协议，私有化与集成测试使用项目自建镜像，ADR-15）；SaaS 可直接使用所在云的对象存储 | 两种部署形态使用同一套 S3 接口 |
| 模型接入 | Spring AI（OpenAI 兼容客户端，支持工具调用） | 统一对接 DeepSeek、通义千问 |
| Word / Excel | poi-tl（Word 模板）、Apache POI（Excel，SXSSF 流式写） | 模板可替换（S-07） |
| 采集节点 / Agent | Go 1.26，无 CGO，交叉编译 | 单文件、内存占用低，支持 x86_64 / ARM64 / Windows |
| SSH / WinRM | golang.org/x/crypto/ssh、masterzen/winrm | 原生支持 ProxyJump 多级跳转 |
| 节点本地存储 | SQLite | 嵌入式，满足 7 天缓存 |
| 节点通信 | gRPC + Protocol Buffers | 双向流、强类型、mTLS |
| 文件与对象迁移 | rclone | 覆盖 S3 兼容存储、SFTP、SMB、本地挂载 |
| 数据库结构 | mysqldump（MySQL）、pg_dump（PostgreSQL） | 官方工具，结构导出最完整 |
| 数据库全量 | DataX | MySQL、PostgreSQL 读写插件成熟，支持并发分片 |
| 数据库增量 | Debezium Embedded Engine（在 db-sync 中嵌入） | 无需部署 Kafka；同时覆盖 MySQL 与 PostgreSQL |
| Redis 迁移与校验 | RedisShake、redis-full-check | 业界常用的 Redis 同步与比对工具 |
| 容器与编排 | Docker；SaaS 用 Kubernetes + Helm；私有化用 Docker Compose | 私有化单机即可运行 |
| 可观测性 | OpenTelemetry、Prometheus、Grafana、Loki | 两种部署形态都随包提供 |

某项选型在开发中难以满足需求时，在架构决策记录（第 11 章）中评估替代方案后更换，并更新本文档。

### 3.2 分层架构（控制台服务）

| 层 | 职责 | 约束 |
|---|---|---|
| 接口层（api） | REST 控制器、参数校验、DTO 转换、SSE 推送 | 不含业务逻辑 |
| 应用层（app） | 用例编排、事务边界、权限判断、审计埋点 | 只调用领域层与平台层接口 |
| 领域层（domain） | 实体、领域服务、规则（6R、规格、风险、波次） | 不依赖框架与数据库 |
| 基础设施层（infra） | 数据访问、Redis、MinIO、节点网关、模型网关、云适配插件 | 实现领域层定义的接口 |

模块之间只通过应用层公开的接口调用，不直接访问其他模块的数据表；用 ArchUnit 在单元测试中校验依赖方向。

### 3.3 通信设计

| 链路 | 协议 | 端口 | 认证 | 说明 |
|---|---|---|---|---|
| 浏览器 → 控制台 | HTTPS REST、SSE | 443 | 用户会话（JWT 访问令牌 15 分钟 + 刷新令牌 7 天） | 任务进度、采集状态通过 SSE 推送 |
| 采集节点 / 迁移执行节点 → 控制台 | gRPC 双向流 | 443 | mTLS，节点证书由租户注册令牌签发 | 节点主动连接；控制台通过流下发任务，节点通过流上报结果 |
| Agent → 采集节点 | gRPC | 8443 | mTLS，Agent 证书由安装令牌签发 | 仅客户内网 |
| 采集节点 → 目标主机 | SSH / WinRM | 22 / 5985 / 5986 | 只读账号 | 白名单命令 |
| 控制台 → 模型服务 | HTTPS（OpenAI Chat Completions） | 443 | API Key | 经模型网关脱敏 |
| 控制台 → 云 API（规格目录同步） | HTTPS | 443 | 服务方只读账号 | 仅 SaaS；私有化走离线包 |

控制台 REST 接口统一前缀 `/api/v1`，以 OpenAPI 3 描述并由代码生成前端请求类型：`cma-app` 使用 springdoc-openapi 提供 `GET /v3/api-docs`（仅 `dev`/`test`/`it` 环境免认证），根目录 `make openapi` 导出 `docs/api/openapi.json` 并由 `openapi-typescript` 生成 `web/src/api/generated/schema.d.ts`，两个生成文件均入库（ADR-16）。节点协议定义在 `proto/` 目录，版本号写入 package（如 `cma.node.v1`），节点与控制台在握手时协商版本，控制台同时兼容当前与上一个协议版本；节点长连接采用 gRPC 双向流 over mTLS，经负载均衡 443 做四层 TLS 直通，节点可经 HTTP CONNECT 代理出网并按指数退避重连（ADR-09）。

---

## 4. 应用架构

### 4.1 后端模块

| 模块 | 职责 | 对应需求 |
|---|---|---|
| cma-auth | 登录、令牌、用户、租户、角色权限 | PJ-03 ~ PJ-05 |
| cma-project | 项目、成员、归档、数据保留与删除 | PJ-01 ~ PJ-06 |
| cma-discovery | 采集任务、主机记录合并、资产清单导入、中间件识别、审计导出 | D-01 ~ D-17 |
| cma-perf | 指标接收与存储、统计值计算、标签 | P-01 ~ P-06 |
| cma-dependency | 连接汇总、依赖图、异常连接、应用分组 | A-01 ~ A-05 |
| cma-assessment | 6R、规格、多云映射、兼容性、许可证、存储、网络、数据库评估、风险、人工调整、定版 | E-01 ~ E-16 |
| cma-planning | 波次推荐与调整、网络规划、割接模板 | S-01、S-02、S-04 ~ S-06 |
| cma-report | 报告生成、模板管理 | S-03、S-07 |
| cma-survey | 问卷、免登录链接、待确认事项、提醒 | C-01 ~ C-05 |
| cma-migration | 数据库、对象存储、文件迁移任务的编排与状态 | DB-01 ~ DB-06、ST-01 ~ ST-14 |
| cma-ai | 规则问答、模型问答、工具注册、脱敏、调用日志 | I-01 ~ I-08 |
| cma-cloud | 云厂商适配 SPI 与四家云插件 | D-02、E-03、E-06、E-07、E-16 |
| cma-node-gateway | 节点注册、证书签发、gRPC 会话、任务下发 | 5.1 |
| cma-platform | 规则引擎、任务调度、文件存储、审计、通知渠道 | 公共 |

### 4.2 前端模块

| 路由模块 | 页面 | 对应 PRD 原型页面 |
|---|---|---|
| dashboard | 工作台 | 工作台 |
| discovery | 采集任务、资源清单、主机详情、清单导入 | 采集任务、资源清单 |
| survey | 问卷列表、问卷填写（含免登录独立入口）、待确认事项 | 客户问卷 |
| assessment | 评估结果、存储、网络与接入、数据库、依赖拓扑、风险、波次、定版 | 评估规划 |
| migration | 迁移任务列表、新建任务、任务详情 | 数据迁移 |
| project | 项目信息、成员、角色权限 | 项目设置 |
| help | 使用说明 | 使用说明 |
| assistant | 全局助手面板 | 迁移助手 |

前端统一遵循 QDS-FE：布局外壳使用 `LayoutShellTemplate`，列表页使用 `ListPageTemplate`，详情使用 `DetailPageTemplate`，界面文案遵循第 5 章。权限在路由守卫与按钮指令（`v-perm`）两处控制，后端接口同样校验，前端只负责显示。Pinia 从项目列表读取 `roles`，路由、菜单、权限指令及权限矩阵使用同一项目的角色集合。邀请和编辑共用多选控件，每次保存提交完整集合。更新本人角色后同步项目权限，切换项目清除草稿。账号管理放在项目列表之后，默认登录落点按账号身份与当前工作台访问资格选择。

**项目多角色授权链**　`cma-common` 统一校验集合、角色顺序和权限映射，`cma-project` 负责成员、账号资格与项目经理约束，`cma-auth` 每次请求按当前租户、项目和账号解析全部角色并写入请求上下文。无成员关系拒绝访问。客户定版限制、归档、租户隔离和账号管理权限独立执行，JWT 不保存项目权限。更改或移除前在同一事务锁定项目行，再检查当前角色及拥有 PM 的成员数，审计记录完整前后集合。

### 4.3 采集节点内部结构

| 子模块 | 职责 |
|---|---|
| session | 与控制台的 gRPC 长连接、断线重连、协议协商 |
| vault | 凭据加密存储（AES-256-GCM），主密钥保存在节点本地密钥文件，权限 0600；支持任务完成后删除 |
| executor | 并发调度（默认 50），单主机执行超时 30 秒 |
| collectors | linux（SSH）、windows（WinRM）、cloud（各云 SDK）、agent（接收上报） |
| whitelist | 命令白名单，随节点版本发布并签名，执行前逐条比对 |
| aggregator | 指标预聚合：原始样本在节点内聚合为 1 分钟粒度（平均值、最大值） |
| buffer | SQLite 上报队列，断连期间缓存，上限 7 天，恢复后按时间顺序续传 |
| audit | 每条命令的执行记录，随结果上报 |

Agent 采集能力分档（ADR-10）：主机 Agent 统一采用 `/proc/net` + sock_diag 1 秒轮询；内核 ≥ 4.18 且具备 BTF 与所需权限时加载 CO-RE eBPF 程序补充短连接事件（5 秒内捕获生命周期 < 1 秒短连接 ≥ 95% 的指标仅适用于 eBPF 可用系统）；否则自动回退轮询并在能力字段上报回退原因，仅承诺长连接采集，控制台在主机上标记"依赖不完整"。

### 4.4 迁移执行节点内部结构

| 子模块 | 职责 |
|---|---|
| orchestrator | 按任务类型启动引擎进程，维护阶段状态机，处理暂停、继续、执行时间段 |
| precheck | 创建数据库任务前检查 PRD 3.9.1 的源端前置条件和目标账号权限，结果回传控制台 |
| engine/rclone | 以固定版本 `rclone` v1.76.1 的 `rclone rcd` 启动，通过远程控制接口创建传输任务、读取进度；传输完成后执行属性同步步骤（源端清单 `SourceManifest` + `chown`/`chmod`/`touch`/重建符号链接、S3 CopyObject 元数据与存储类 REPLACE），补齐 SMB/SFTP 源属性与对象存储类（ADR-12） |
| engine/datax | 生成 DataX 作业 JSON 并以子进程运行 |
| engine/schema | 用 mysqldump（`--no-data`）、pg_dump（`--schema-only`）导出结构并在目标库执行 |
| engine/db-sync | 启动 db-sync 进程：运行 Debezium 嵌入式引擎读取变更并写入目标库、上报增量延迟 |
| engine/redisshake | 生成 RedisShake 配置并以子进程运行 |
| verifier | 文件与对象逐个比对（属性校验以源端属性清单为期望值；文件→对象忽略 `/` 结尾的目录标记对象；大对象元数据修复后 ETag 变化按大小/内容校验回退）；数据库按表行数与主键分段校验和；Redis 调用 redis-full-check |
| reporter | 每 5 秒上报进度、速率、失败数；任务日志本地保留并分段上传 |

迁移任务状态机：

```
文件 / 对象：等待执行 → 扫描 → 全量迁移 → [持续增量] → 校验 → 已完成 | 校验有差异
数据库：     等待执行 → 结构迁移 → 全量迁移 → 持续增量 → 校验 → 已完成 | 校验有差异
任一阶段：   → 已暂停（超出执行时间段或人工暂停）→ 原阶段
             → 失败（引擎异常退出，自动重试 3 次后）
```

---

## 5. 数据架构

### 5.1 核心实体

| 实体 | 关键字段 | 说明 |
|---|---|---|
| tenant | id、name、type | SaaS 租户；私有化只有一个 |
| project | id、tenant_id、name、clouds[]、start/end、status、retention_days | — |
| member | project_id、user_id、roles | 每名成员每项目一行，服务方多选或单独客户，见 [ADR-17](adr/ADR-17-项目成员多角色.md) |
| node | id、tenant_id、mode（collect / migrate）、version、last_seen | 采集与迁移执行节点 |
| collect_task | id、project_id、method、targets、node_id、status | — |
| host | id、project_id、ip、hostname、os、vcpu、mem_gb、app_id、sources[]、flags[] | 合并后的主机记录 |
| host_snapshot | host_id、source、collected_at、payload（JSONB） | 每个来源的原始配置 |
| metric_1m | host_id、metric、ts、avg、max | 按天分区 |
| metric_stat | host_id、metric、window、avg、p95、peak | 统计值 |
| connection | project_id、src_host、dst_ip、dst_port、proc、first_seen、last_seen、count | 去重后的连接 |
| application | id、project_id、name、criticality、saas_replace | — |
| assessment_auto | host_id、rule_version、strategy、sizing、reasons（JSONB） | 自动结果，可随数据重算 |
| assessment_override | host_id、field、old、new、reason、by、at | 人工调整记录，只追加 |
| assessment_version | id、project_id、no、frozen_by、frozen_at、snapshot（JSONB） | 定版快照，写入后不可修改 |
| risk | id、project_id、level、type、target、status | — |
| survey / survey_answer | application_id、fields、filled_by、filled_at | 每次修改保留历史 |
| migration_task | id、project_id、type（db / obj / file）、source、target、options、status、stage | — |
| migration_diff | task_id、path_or_table、reason | 校验差异 |
| ai_call_log | id、project_id、user_id、model、masked_summary、at | — |
| audit_log | id、tenant_id、actor、action、target、at、detail | 按月分区 |

所有业务表包含 `tenant_id`、`created_at`、`updated_at`；业务主键使用 UUIDv7（有序，利于索引）。

### 5.2 存储分工

| 数据 | 存储 | 保留 |
|---|---|---|
| 业务数据 | PostgreSQL | 随项目；归档后按项目保留期删除 |
| 1 分钟性能指标 | PostgreSQL 按天分区表 | 采集周期结束后 30 天删除分区，统计值长期保留 |
| 定版快照 | PostgreSQL JSONB | 随项目 |
| 报告文件、导入文件、迁移日志 | MinIO（SaaS 可用所在云对象存储） | 随项目 |
| 会话、缓存、分布式锁、异步任务队列 | Redis | 缓存数据不做持久化依赖 |
| 凭据 | 仅采集 / 迁移执行节点本地 | 任务完成后可删除 |

容量估算：200 台主机 × 6 项指标 × 每天 1440 个点 × 30 天 ≈ 5200 万行，按天分区后单分区约 170 万行，PostgreSQL 单实例可承载。

### 5.3 评估结果的计算与定版

```
采集数据 ──► 规则引擎（rule_version）──► assessment_auto（可重算）
                                              │
人工调整 ──► assessment_override（只追加）──┤ 合并：调整值优先
                                              ▼
                                        当前评估结果（页面展示）
                                              │ 定版
                                              ▼
                                  assessment_version.snapshot（不可修改）──► 报告
```

- 数据变化时只重算受影响主机的 `assessment_auto`，不改动调整记录与已定版快照。
- 定版与当前结果的差异数 = 快照与当前结果逐主机比对（策略、规格、所属应用）后不一致的主机数。
- `assessment_version` 表的更新与删除由数据库触发器禁止；项目到期删除走专用存储过程并写入删除记录。

### 5.4 多租户隔离

| 层 | 措施 |
|---|---|
| 应用层 | 请求进入时解析租户写入上下文（`TenantContext`）；MyBatis-Plus 租户插件自动追加 `tenant_id` 条件；无租户上下文或未启用行级安全的表由仓储显式带租户条件 |
| 数据库层 | 业务表启用并强制行级安全（`FORCE ROW LEVEL SECURITY`，V6），策略为 `tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid`；连接取出后由 `TenantAwareDataSource` 执行 `set_config('app.tenant_id', …)`，无租户上下文写入哨兵租户；表属主同样受策略约束，应用数据库账号必须是非超级用户且不带 `BYPASSRLS`（默认 `cma_app`），超级用户（默认 `cma`）仅用于初始化与备份恢复；未设置会话参数的查询看到 0 行而不是报错 |
| 无租户上下文路径 | 节点注册：校验令牌后在事务开始前按令牌租户建立上下文，再在同一事务内写 `node` 与 `node_directory`；节点握手：先从不启用 RLS 的 `node_directory` 按 `node_id` 解析租户，再建立上下文查询 `node`；gRPC 流内每条回调、SSE 节点推送（按订阅租户）与账本清理（按 `node_directory` 中的租户）均显式建立并恢复上下文 |
| 文件存储 | 对象路径前缀为 `{tenant_id}/{project_id}/`，读取时校验前缀 |
| 节点 | 节点证书 CN 为 `node_id`；控制台先经 `node_directory` 解析节点所属租户并建立上下文后鉴权与处理上报，节点无法上报到其他租户 |
| 模型调用 | 调用日志按租户存储；SaaS 版不在提示词中混入其他租户数据 |

运维约束：数据库备份与恢复必须使用超级用户（或带 `BYPASSRLS` 的备份角色），普通账号（包括表属主）的 `pg_dump` 只能导出当前租户数据；未设置 `app.tenant_id` 的 DBA 查询看到 0 行，需要时先执行 `select set_config('app.tenant_id', '<租户 UUID>', false)`；后续 Flyway 脚本若包含对业务表的回填 DML，需在同一脚本内先建立 `app.tenant_id` 上下文或由超级用户执行。

---

## 6. 关键机制

### 6.1 规则引擎

- 规则以 Java 实现、按"规则集 + 版本号"注册，阈值等参数存数据库（`rule_param`），二期开放项目级修改（E-15）。
- 6R 判定按 PRD 3.5.1 的顺序执行，每条规则返回"是否命中 + 原因模板 + 引用指标"，原因用于主机详情与 AI 解释（I-05）。
- 规格计算、云盘分档、风险分级、波次推荐都作为独立规则集，统一由评估任务调用。

### 6.2 云厂商适配层

```java
public interface CloudProvider {
    String code();                                  // aliyun / huawei / tencent / ctyun
    InstanceSpec mapInstance(Family f, int vcpu, int memGb, String region);
    String mapDisk(DiskTier tier);
    String mapProduct(ProductType type);            // NAS、OSS、负载均衡、云数据库等
    ResourceSyncer syncer(CloudCredential c);       // 在采集节点执行的同步实现标识
    boolean imageAvailable(OsVersion os);
}
```

- 每家云一个插件，规格目录与产品映射以版本化数据文件随插件发布，每月更新一次；私有化通过离线更新包导入。
- 云资源同步（D-02）的实际调用在采集节点上执行（使用客户的只读 AccessKey），控制台插件只提供映射与解析。
- 云 API 缺失项与补齐（ADR-13）：云主机内存、磁盘（及部分网络）指标依赖云主机内监控组件，未安装时由主机内采集（D-01/D-03）补齐；腾讯云 COS 桶对象数/容量/存储类型、天翼云 ZOS 桶统计等无直接 API 的数据由客户导入或后续版本补齐；同步结果携带 `Capabilities`/`Supplements` 能力声明与需补齐项；首版按单地域/资源池同步，阿里云负载均衡首版仅含 CLB。

### 6.3 AI 助手

```
用户提问
   │
   ├─ 项目已配置模型且可用 ──► 模型网关：脱敏 ──► 模型（tools）──► 调用查询工具 ──► 返回结果 ──► 还原 ──► 回答
   │                                                             ▲
   └─ 未配置或调用失败（5 秒超时）──► 规则问答：意图匹配 ───────┘（同一组查询工具）
```

- **查询工具**：`list_hosts(filter)`、`get_host(id)`、`get_dependencies(app)`、`get_sizing_summary(cloud)`、`get_waves()`、`estimate_transfer(bandwidth)`、`get_risks()`、`get_report_summary(version)`。工具在服务端按当前用户的权限执行，客户角色只能查询已定版数据。
- **规则问答**：对 PRD I-02 的 8 类问题配置意图规则（关键词 + 正则 + 主机名 / IP 识别），命中后调用同一组工具，用回答模板输出。
- **脱敏**：模型网关在发送前把 IP、主机名、账号、进程参数替换为 `H001`、`IP001` 等占位符，映射表只保存在本次请求的内存中，收到回答后还原。
- **调用日志**：记录模型名、用户、时间、脱敏后的请求摘要和工具调用列表。

### 6.4 主机记录合并

- 同一项目内按 IP 合并；IP 为空的导入记录按主机名匹配。
- 字段按来源优先级取值：Agent > 无代理 > 云 API > 导入清单；每个字段同时记录取值来源。
- 导入清单与采集数据冲突时生成"字段冲突"待处理项，用户选择后写入调整记录。

### 6.5 任务调度

| 任务 | 触发 | 执行位置 |
|---|---|---|
| 采集任务 | 用户创建 | 采集节点 |
| 每日配置复采（D-14） | 每天 02:00 | 采集节点 |
| 统计值与评估更新（P-05） | 每 24 小时、采集任务完成时 | 控制台 |
| 主动提示（I-07） | 每天 09:00 | 控制台 |
| 问卷提醒（C-04） | 每天 10:00 | 控制台 |
| 项目数据到期删除（PJ-06） | 每天 03:00 | 控制台 |
| 迁移任务 | 用户创建、执行时间段 | 迁移执行节点 |

控制台定时任务使用 Spring 调度 + Redis 分布式锁保证多副本只执行一次；异步任务通过 Redis Stream 分发。

---

## 7. 部署架构

### 7.1 SaaS

```
服务方云 VPC
 ├─ 负载均衡（HTTPS 443，Web 与 gRPC 共用，按路径和协议分流）
 ├─ Kubernetes
 │   ├─ web（Nginx 静态资源）× 2
 │   ├─ console（控制台服务）× 3，按 CPU 自动扩缩
 │   └─ node-gateway（gRPC 长连接）× 2
 ├─ PostgreSQL 主从（云数据库）
 ├─ Redis 主从
 └─ 对象存储（报告与附件）

客户内网：采集节点 / 迁移执行节点（出向 443 连接负载均衡）
```

- 负载均衡对外 443：Web 走 HTTPS；节点 gRPC 长连接采用四层 TLS 直通到 node-gateway，不在负载均衡终止 mTLS（ADR-09）。
- 负载均衡空闲超时须大于节点心跳间隔 30 秒（建议 ≥ 60 秒），并开启 TCP keepalive；节点经 HTTP CONNECT 代理出网时同样适用。

### 7.2 私有化

| 规模 | 部署方式 | 服务器 |
|---|---|---|
| 标准 | Docker Compose 单机：web、console、node-gateway、PostgreSQL、Redis、MinIO | 8 vCPU、16 GB 内存、500 GB 磁盘 |
| 高可用 | 两台控制台服务器 + 客户提供的 PostgreSQL 主从 | 每台 8 vCPU、16 GB 内存 |

- 交付物：离线镜像包、安装脚本、升级脚本、规格目录离线更新包。
- 数据库账号：应用使用非超级用户表属主账号（默认 `cma_app`），超级用户（默认 `cma`）仅用于初始化、运维与备份恢复；私有化 compose 由 `initdb/01-app-role.sh` 幂等创建应用账号并在升级时转移既有对象所有权，SaaS/托管数据库须由 DBA 按同样口径预置账号。
- 模型：在配置中填写客户内网 DeepSeek 或通义千问服务的地址与密钥；未填写时助手为规则问答。
- 文件存储默认使用随包部署的 MinIO（使用项目基于官方源码自建的镜像 `ghcr.io/<owner>/minio`，ADR-15），可改为客户已有的 S3 兼容存储。

性能测试结果低于 PRD 第 4 章指标时，按测试结果调整服务器配置并更新本表。

### 7.3 节点部署

采集节点与迁移执行节点的配置、操作系统与端口要求见 PRD 5.2、5.3。节点安装流程：

1. 控制台生成节点注册令牌（24 小时有效，单次使用）。
2. 客户在内网服务器执行安装命令，节点用令牌换取 mTLS 证书（有效期 1 年，到期前 30 天自动续签）。
3. 节点与控制台建立长连接，在控制台显示为在线。

---

## 8. 安全架构

| 领域 | 措施 |
|---|---|
| 身份认证 | 用户名密码（BCrypt）；登录失败 5 次锁定 15 分钟 |
| 访问控制 | 按 PRD 2.1 对同一项目的服务方角色取权限并集，客户角色独立，后端每个接口声明所需权限；客户角色的数据查询强制追加"仅已定版"条件 |
| 凭据安全 | 凭据只在节点保存，AES-256-GCM 加密；控制台只保存凭据别名；凭据从不在接口和日志中输出 |
| 命令安全 | 白名单随节点版本签名发布；节点拒绝执行任何未在白名单中的命令；sudo 只用于 PRD 3.2.3 的命令 |
| 传输安全 | 全链路 TLS 1.2+；节点与 Agent 使用 mTLS |
| 数据安全 | 数据库磁盘加密（SaaS 使用云数据库加密，私有化依赖客户存储）；导出脱敏；模型调用脱敏 |
| 审计 | PRD 4 所列操作全部写入 `audit_log`，只追加，保留 ≥ 180 天，可按项目导出 |
| 免登录问卷链接 | 随机 32 字节令牌，绑定单个应用问卷，30 天过期，只能读写该问卷 |
| 依赖安全 | CI 中执行依赖漏洞扫描并生成 SBOM，发现高危漏洞即阻断发布 |

---

## 9. 可靠性、性能与可观测性

| 项 | 设计 |
|---|---|
| 采集吞吐 | 50 并发 × 单主机 ≤ 30 秒，200 台主机 ≤ 2 分钟完成命令执行，余量用于解析与上报 |
| 指标写入 | 节点预聚合为 1 分钟粒度并按批上报（每批 ≤ 5000 点）；控制台使用 PostgreSQL COPY 批量写入 |
| 列表性能 | 资源清单接口分页与筛选在数据库完成；主机标签与当前策略冗余存储在 `host` 表，避免实时计算 |
| 评估重算 | 按主机增量重算；全量重算 200 台主机在后台任务中执行 |
| 断连续传 | 节点本地队列按序号续传，控制台按序号幂等写入 |
| 迁移任务容错 | 引擎进程异常退出自动重试 3 次；文件与对象迁移依赖 rclone 跳过已完成文件实现断点续传 |
| 可观测性 | 控制台与节点输出 OpenTelemetry 指标、链路与结构化日志；节点心跳每 30 秒一次，90 秒未收到判定离线 |

---

## 10. 项目架构

### 10.1 代码仓库

采用单仓库（monorepo），统一版本号，一次发布包含全部组件。

```
cloud-migration-assistant/
├── README.md                    # 项目说明
├── CHANGELOG.md                 # 版本变更记录
├── web/                         # 前端（Vue 3 + QDS-FE）
│   ├── src/
│   │   ├── api/                 # 由 OpenAPI 生成的请求与类型
│   │   ├── layouts/             # LayoutShellTemplate
│   │   ├── views/               # dashboard / discovery / survey / assessment / migration / project / help
│   │   ├── components/          # 业务组件（依赖拓扑、目录树、库表树等）
│   │   ├── stores/              # Pinia
│   │   ├── directives/          # v-perm
│   │   └── styles/              # design-tokens.scss（来自 QDS-FE）
│   └── package.json
├── server/                      # 控制台服务（Maven 多模块）
│   ├── cma-common/              # 通用工具、异常、分页、租户上下文
│   ├── cma-platform/            # 规则引擎、调度、文件存储、审计、通知
│   ├── cma-auth/
│   ├── cma-project/
│   ├── cma-discovery/
│   ├── cma-perf/
│   ├── cma-dependency/
│   ├── cma-assessment/
│   ├── cma-planning/
│   ├── cma-report/
│   ├── cma-survey/
│   ├── cma-migration/
│   ├── cma-ai/
│   ├── cma-cloud/
│   │   ├── cma-cloud-api/       # CloudProvider SPI
│   │   ├── cma-cloud-aliyun/
│   │   ├── cma-cloud-huawei/
│   │   ├── cma-cloud-tencent/
│   │   └── cma-cloud-ctyun/
│   ├── cma-node-gateway/
│   └── cma-app/                 # Spring Boot 启动模块、配置、Flyway 脚本
├── node/                        # 采集节点、迁移执行节点、Agent（Go）
│   ├── cmd/
│   │   ├── cma-node/            # 采集与迁移执行（--mode=collect|migrate；迁移镜像额外内置工具）
│   │   └── cma-agent/
│   ├── internal/
│   │   ├── session/  vault/  executor/  whitelist/  aggregator/  buffer/
│   │   ├── collectors/{linux,windows,cloud,agent}/
│   │   └── migration/{orchestrator,rclone,datax,dbsync,redisshake,verifier}/
│   └── go.mod
├── db-sync/                     # 数据库增量同步（Java，Debezium 嵌入式）
├── proto/                       # gRPC 协议定义（cma.node.v1）
├── deploy/
│   ├── helm/                    # SaaS
│   ├── compose/                 # 私有化
│   ├── images/                  # 自建镜像构建（MinIO，ADR-15）
│   ├── offline/                 # 离线包构建脚本
│   └── test/                    # 技术验证环境（不进入生产部署）
├── docs/                        # 工程技术文档（PRD 与架构唯一版本、接口、数据库、协议、ADR、运维、交付材料、界面规则）
└── .github/workflows/           # GitHub Actions 流水线（ADR-14）
```

### 10.2 模块依赖规则

```
cma-app ──► 各业务模块 ──► cma-platform ──► cma-common
                │
                └──► cma-cloud-api（不依赖具体云插件）
cma-cloud-* ──► cma-cloud-api
```

- 业务模块之间只能依赖对方的 `*-api` 包（应用层接口与 DTO），禁止依赖对方的领域与基础设施代码。
- 具体云插件只在 `cma-app` 中装配。
- 依赖规则用 ArchUnit 测试强制检查。

### 10.3 版本与分支

| 项 | 规则 |
|---|---|
| 版本号 | 语义化版本 `主.次.修订`；一期发布为 1.0.0 |
| 分支 | `main` 保持可发布；迭代分支 `feat/iter-N`（全部迭代任务与迭代报告共用，每迭代只提 1 个 PR）；必要时的独立任务分支 `feat/<任务编号>-<描述>`（如 `feat/T4-06-sixr`）；修复分支 `fix/<描述>`；发布分支 `release/<版本>` |
| 合并 | 合并请求需 1 人评审，流水线全部通过（分支保护必需检查 `ci-ok`） |
| 提交信息 | Conventional Commits，关联需求编号 |
| 兼容 | 控制台兼容当前与上一个版本的节点；节点升级由控制台推送 |

### 10.4 持续集成与交付

CI 平台采用 GitHub Actions（ADR-14），工作流定义在 `.github/workflows/ci.yml`；自建 MinIO 镜像由 `.github/workflows/minio-image.yml` 在镜像定义变化或手动触发时构建并推送到 GHCR（ADR-15）。

```
提交 / 合并请求 / 推送 main / v* 标签 / 手动触发
  → lint（ESLint + vue-tsc / Checkstyle / golangci-lint / shellcheck 与脚本测试）
  → test（前端构建与 Vitest；控制台 Maven 单元与 Testcontainers 集成测试；
          节点 go vet 与 go test -race；db-sync 打包）
  → scan（Trivy 文件系统扫描，HIGH/CRITICAL 且已有修复版本即阻断，豁免登记 .trivyignore；输出 CycloneDX SBOM）
  → build（多架构镜像构建：console、web、node-collect 支持 amd64/arm64，node-migrate 支持 amd64；
           合并请求不推送，main 推送 edge 与提交号，v* 标签推送同名版本）
  → ci-ok 汇总（分支保护必需检查，任一阶段失败即阻断合并）
  → 发布：SaaS 先预发后生产；私有化生成离线包（T9-05、T9-06）
```

### 10.5 环境

| 环境 | 用途 | 数据 |
|---|---|---|
| dev | 开发联调 | 模拟数据 |
| test | 测试与验收（PRD 第 8 章） | 测试主机池：Linux 70 台、Windows 30 台，以及 MySQL 8.0、PostgreSQL 14、Redis 6.2、MinIO 测试源 |
| staging | SaaS 预发 | 脱敏数据 |
| prod | SaaS 生产 | 真实数据 |
| private-lab | 私有化安装、升级与离线环境验证 | 模拟数据 |

---

## 11. 架构决策记录

| 编号 | 决策 | 备选方案 | 理由 |
|---|---|---|---|
| ADR-01 | 控制台采用模块化单体 | 微服务 | 单项目 ≤ 200 台主机，负载不高；私有化单机部署要求组件尽量少；模块边界清晰，后续可按模块拆分 |
| ADR-02 | 采集节点、迁移执行节点、Agent 使用 Go | Java、Python | 单文件无运行时依赖，资源占用满足 Agent 限制，交叉编译覆盖 ARM64 与 Windows |
| ADR-03 | 性能指标存 PostgreSQL 分区表 | 时序数据库 | 数据量在单实例承载范围内；减少私有化组件 |
| ADR-04 | 节点主动向控制台建立 gRPC 长连接 | 控制台主动连接节点 | 客户不开放入向端口；凭据留在节点 |
| ADR-05 | 缓存、分布式锁与异步队列统一使用 Redis | Redis + RabbitMQ | 一期异步任务量小，Redis Stream 可以满足；少一个组件，私有化更易部署 |
| ADR-06 | 数据库增量使用 Debezium 嵌入式引擎 | Debezium + Kafka Connect；Canal | 无需部署 Kafka；同时覆盖 MySQL 与 PostgreSQL |
| ADR-07 | 规则问答与模型问答共用查询工具 | 两套独立实现 | 回答口径一致；模型只能通过工具取数，便于权限控制与追溯 |
| ADR-08 | 文件存储使用 MinIO（S3 协议） | 本地磁盘、NAS | 两种部署形态使用同一套 S3 接口；SaaS 可不改代码切换到云对象存储 |
| ADR-09 | 节点长连接采用 gRPC 双向流 over mTLS，负载均衡 TLS 直通，支持 HTTP CONNECT 代理与指数退避重连 | WebSocket over HTTPS；负载均衡终止 TLS 后重连后端 | 端到端 mTLS 保留节点身份；HTTP/2 经 CONNECT 隧道透明通过；空闲超时须大于 30 秒心跳（≥ 60 秒）；代理环境 1000 次断线重连全部恢复，门禁通过（T0-06） |
| ADR-14 | CI 平台采用 GitHub Actions | GitLab CI | 代码托管在 GitHub，托管执行机即开即用；使用 GHCR 镜像仓库；`ci-ok` 必需检查阻断合并；Trivy 扫描、SBOM 与多架构镜像在同一条流水线 |
| ADR-15 | 私有化与测试用 MinIO 镜像由官方源码自建，发布到项目 GHCR | Docker Hub 官方镜像（已下架）、第三方转存镜像、换用其他 S3 兼容存储 | 官方源码固定发布标签构建，来源可追溯；构建一次各处复用；SaaS 使用所在云对象存储 |
| ADR-16 | OpenAPI 文档由 springdoc 生成，前端类型随 OpenAPI 重新生成 | 手写 OpenAPI 描述；构建时生成类型不入库 | 接口描述随代码自动生成；`make openapi` 一条命令导出 `docs/api/openapi.json` 并生成前端类型，两者入库便于审阅与离线构建 |

---

## 12. 技术风险

| 风险 | 影响 | 应对措施 |
|---|---|---|
| 选型在开发中难以满足需求 | 进度延误 | 一期第一个迭代对 db-sync、rclone 属性保留、Agent 连接采集做技术验证；不满足时按第 11 章流程更换 |
| db-sync 增量写入目标库的一致性 | 数据差异 | 按主键幂等写入；按事务顺序应用；以 DB-04 校验作为发布门禁 |
| Agent 在不同内核版本上采集短连接的能力不同 | 依赖不完整 | 统一采用 `/proc/net` 与 sock_diag 1 秒轮询；内核 ≥ 4.18 且具备 BTF/权限时启用 eBPF 补充短连接（捕获率 ≥ 95% 仅适用于此模式）；无 eBPF 内核回退轮询仅承诺长连接采集，能力差异在主机上标记"依赖不完整"（ADR-10） |
| 节点长连接在客户代理环境下被中断 | 任务下发延迟 | 支持 HTTP CONNECT 代理；30 秒心跳；断线指数退避重连（1 s → 30 s）；负载均衡 TLS 直通且空闲超时 ≥ 60 秒（ADR-09） |
| 规格目录与产品映射不准确 | 评估结果错误 | 发布前逐项与各云官方目录核对；每月更新 |
| 私有化环境硬件与操作系统差异 | 安装失败 | 安装前环境检查脚本；private-lab 覆盖支持的操作系统 |

---

## 附录 A：需求与架构对照

| PRD 章节 | 架构落点 |
|---|---|
| 2.1 角色权限 | 8 安全架构、4.2 前端权限 |
| 3.1 项目与成员 | cma-auth、cma-project、5.4 多租户隔离 |
| 3.2 资源发现 | cma-discovery、4.3 采集节点、6.4 主机记录合并 |
| 3.3 性能画像 | cma-perf、4.3 aggregator、5.2 存储分工 |
| 3.4 依赖分析 | cma-dependency |
| 3.5 迁移评估 | cma-assessment、6.1 规则引擎、6.2 云厂商适配层、5.3 定版 |
| 3.6 方案输出 | cma-planning、cma-report |
| 3.7 客户沟通 | cma-survey |
| 3.8 AI 助手 | cma-ai、6.3 |
| 3.9 数据库迁移 | cma-migration、4.4 迁移执行节点、db-sync |
| 3.10 对象存储与文件迁移 | cma-migration、4.4 迁移执行节点 |
| 4 非功能需求 | 1.2、8、9 |
| 5 部署 | 7 部署架构 |
