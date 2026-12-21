# ADR-13：四家云只读 API 数据可得性、限流与缺失项补齐方案

| 项 | 内容 |
|---|---|
| 状态 | 已实测（2026-12-15，四云只读 API 冒烟实测；空账号/未开通资源项待复核） |
| 日期 | 2026-12-15 |
| 关联任务 | T0-10 |

## 背景

PRD D-02 要求输入只读 AccessKey 与地域，同步云主机实例、云盘、VPC、子网、安全组、负载均衡、弹性公网 IP、对象存储桶清单及每个桶的对象数/容量/存储类型，以及近 14 天的 CPU、内存、磁盘、网络监控指标，首批支持阿里云、华为云、腾讯云、天翼云。实施计划第 8 章门禁要求：若云 API 拿不到 D-02 所需数据，缺失项改由主机内采集或客户导入补齐，并在 PRD 中标注。

本任务完成三件事：
1. 基于各云官方 API 文档与 Go SDK 整理 D-02 每项资源/指标 → 接口 → 所需权限 → 限流值（含文档出处与查询日期），形成四张表：[ADR-13 附件：四云接口清单](attachments/ADR-13-四云接口清单.md)；
2. 生成四家云最小只读权限策略样例 JSON（`docs/delivery/permissions/`）；
3. 在 `node/internal/collectors/cloud` 实现可复用的只读采集适配层（统一 Provider 接口、统一模型、能力声明与需补充项、限流、失败重试 3 次、分页、API 版本锁定、凭据仅从环境变量读取、脱敏日志），并用真实只读 AK 完成一次四云只读冒烟实测。

## 决策

### 1. 采集架构与可复用接口

- 公共包 `cloud`（`node/internal/collectors/cloud`）：
  - `Provider` 接口：`Name/Region/Capabilities/ListInstances/ListDisks/ListVPCs/ListSubnets/ListSecurityGroups/ListLoadBalancers/ListEIPs/ListBuckets/QueryMetrics`，以及 `CollectAll` 汇总为 `Snapshot`；统一资源模型覆盖实例、云盘、VPC、子网、安全组、LB、EIP、桶（含 `BucketStorageClass` 分存储类型对象数/容量）与监控时序列 `MetricSeries`。
  - `Capabilities` 声明每项资源/指标是否支持、是否需监控 Agent、粒度/保留期说明；`Supplements` 上报缺失项与门禁补齐方式（`host_collect` / `customer_import`）。T3-04~T3-07 可据此在同步结果中直接上报需补齐项。
  - 凭据：`LoadCredentials(provider)` 仅从环境变量读取（主名称与文档化别名），`Credentials.String()` 与日志统一脱敏；不写入任何文件/日志，错误信息只包含缺失变量名。
  - 限流：按接口配置令牌桶（`RateSpec{QPS, Burst, Documented, Source, Note}`），每个接口独立限流器；未在文档公布速率的接口标记 `Documented=false` 并采用保守 5 QPS/Burst=1。
  - 重试：失败自动重试 3 次（首次请求 + 3 次重试，共最多 4 次），指数退避 500 ms → 8 s 封顶；可重试判定覆盖 429/5xx/限流错误码/网络错误，鉴权错误（401/403、InvalidAccessKeyId/AuthFailure 等）与参数错误不重试；支持 ctx 取消。
  - 分页、错误映射（`APIError{Provider, API, Status, Code, Message, RequestID, Kind, Retryable}`）与 SDK 错误脱敏；`SafeLogger` 对 AK/SK、Signature、Authorization、Eop-Authorization、SecurityToken 等字段脱敏。
- 四家子包：
  - `aliyun`：官方 Go SDK（`alibabacloud-go/ecs-20140526/v6`、`vpc-20160428/v6`、`slb-20140515/v4`、`cms-20190101/v10`、`aliyun-oss-go-sdk`）。API 版本锁定 ECS `2014-05-26`、VPC `2016-04-28`、SLB `2014-05-15`、CMS `2019-01-01`、OSS XML API。
  - `huawei`：官方 SDK（`huaweicloud-sdk-go-v3` 的 ecs/v2、evs/v2、vpc/v2、elb/v3、eip/v2、ces/v1 与 `huaweicloud-sdk-go-obs`）。`HUAWEI_PROJECT_ID` 可选，未设置时通过 SDK IAM 项目查询接口自动解析；EIP v2 使用 VPC 终端节点 `vpc.<region>.myhuaweicloud.com`（实测 `eip.<region>` 不可达）。
  - `tencent`：官方 SDK（`tencentcloud-sdk-go/tencentcloud` 的 cvm/cbs/vpc/clb/monitor 与 `cos-go-sdk-v5`）。API 版本锁定 CVM/CBS/VPC `2017-03-12`、CLB `2018-03-17`、Monitor `2018-07-24`、COS XML API v5。
  - `ctyun`：EBS/VPC/子网/安全组使用官方 `ctyun-sdk-go`（`ctebs`/`ctvpc`）；ECS、ELB、EIP、云监控、ZOS OpenAPI 按官方 EOP 签名规范实现轻量 HTTP 客户端（`eop.go`，签名算法与官方 `ctyunsdk.GetSign` 在单测中逐字节比对）。原因：官方 `ctecs` v1.0.8 存在重复声明无法编译、v1.0.6 响应映射丢失 VPC/子网/IP 字段；其余产品无官方 Go SDK。另：官方 SDK 默认的 `PrintLogHttpHook` 会打印含 AK 的请求头，故仅注册无日志的 User-Agent hook 并禁用默认 hook。
  - SDK 选择评估：华为 SDK 模块解包约 266 MB（单模块，仅引入所需 services）；腾讯 SDK 按产品分模块约 7.3 MB；阿里云为模块化 SDK；天翼云 SDK 很小。`node/go.mod/go.sum` 已 tidy，Trivy v0.70.0（HIGH/CRITICAL、ignore-unfixed）扫描 `node/go.mod` 为 0 漏洞，无需新增 `.trivyignore`。备选“全部自实现 REST + 签名”未采用（除天翼云受限部分），因官方 SDK 已提供成熟签名与模型且更易维护。

### 2. 权限策略样例与授权范围

最小只读策略 JSON 位于 `docs/delivery/permissions/`。所有策略仅授予 D-02 所需查询动作，无任何写/删除/创建权限：

| 云 | 策略文件 | 授权范围 | 对应接口与 Action 说明 |
|---|---|---|---|
| 阿里云 | [aliyun-ram-readonly.json](../delivery/permissions/aliyun-ram-readonly.json) | `Resource: "*"`（账号级只读；无写操作） | ECS：`ecs:DescribeInstances/DescribeDisks/DescribeSecurityGroups/DescribeSecurityGroupAttribute`；VPC：`vpc:DescribeVpcs/DescribeVSwitches/DescribeEipAddresses`；SLB：`slb:DescribeLoadBalancers`；CMS：`cms:DescribeMetricList/DescribeMetricMetaList`（若自定义策略校验拒绝，可改用系统策略 `AliyunCloudMonitorReadOnlyAccess`）；OSS：`oss:ListBuckets/GetBucketStat/GetBucketInfo`（需逐桶资源级访问时可按桶 ARN 收窄） |
| 华为云 | [huawei-iam-readonly.json](../delivery/permissions/huawei-iam-readonly.json) | 旧版角色与策略版本 `1.1`，不限定资源（全部资源只读）；若用新版身份策略（v5）需按官方要求补充资源 URN | ECS：`ecs:cloudServers:listServersDetails`、`ecs:cloudServers:list`；EVS：`evs:volumes:list`；VPC/EIP：`vpc:vpcs:list`、`vpc:subnets:list`、`vpc:securityGroups:list`、`vpc:publicIps:list`；ELB：`elb:loadbalancers:list`；OBS：`obs:bucket:ListAllMyBuckets`、`obs:bucket:GetBucketStorage`、`obs:bucket:ListBucket`（注意系统策略 `OBS ReadOnlyAccess` 不含 `GetBucketStorage`，需自定义策略）；CES：`ces:metricData:list` |
| 腾讯云 | [tencent-cam-readonly.json](../delivery/permissions/tencent-cam-readonly.json) | `resource: ["*"]`（全部资源只读） | CVM：`cvm:DescribeInstances`；CBS：`cbs:DescribeDisks`；VPC：`vpc:DescribeVpcs/DescribeSubnets/DescribeSecurityGroups/DescribeAddresses`；CLB：`clb:DescribeLoadBalancers`；Monitor：`monitor:GetMonitorData/DescribeBaseMetrics`；COS：`cos:GetService/GetBucket` |
| 天翼云 | [ctyun-iam-readonly.json](../delivery/permissions/ctyun-iam-readonly.json) | 服务级动作不写 `Resource`（天翼云仅部分服务支持资源级授权）；ZOS 单独 Statement 授权 `ctrn:zos:::*`（可按桶收窄为 `ctrn:zos:::<BucketName>` / `.../<ObjectName>`） | ECS：`ecs:*:list/get`、`ecs:cloudServers:list/get`；EVS：`evs:*:list/get`、`evs:volumes:list/get`；VPC：`vpc:*:list/get/get*/check` 及 `vpc:vpcs/subnets/securityGroups/publicIps:list`、`vpc:publicIps:get`；ELB：`elb:*:list/get`；云监控：`cm:monitor:query`、`cm:*:list/get`；ZOS：`zos:*:Get`、`zos:*:List` |

### 3. 接口清单与限流（摘要）

完整四张表（每项资源/指标、接口、API 版本、权限、限流值、文档链接与查询日期 2026-12-15）见 [ADR-13 附件](attachments/ADR-13-四云接口清单.md)。限流摘要：
- 阿里云：ECS 查询 1000/60s、VPC 360/60s、CMS DescribeMetricList 50/s；SLB/EIP/OSS 管理类接口文档未标注具体值，采用保守 5 QPS。
- 华为云：CES ShowMetricData 500/min；ECS/EVS/VPC/ELB/EIP/OBS 文档未公布单接口限流值，采用保守 5 QPS。
- 腾讯云：CVM DescribeInstances 40/s、CBS 100/s、VPC VPC 100/s、Subnets 50/s、SecurityGroups 50/s、Addresses 20/s、CLB 20/s、Monitor 50/s；COS 管理类未标注，保守 5 QPS。
- 天翼云：ECS list-instances 10000/60s、云监控历史查询 2000/60s（33.3 QPS）、ZOS list-buckets 100/60s；EBS/VPC/子网/安全组/ELB/EIP 未找到明确速率，保守 5 QPS。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| 官方 Go SDK 为主 + 天翼云受限部分官方 EOP 签名轻量客户端（采纳） | 官方签名与模型、版本可锁定；天翼云在 SDK 缺失/有缺陷处仍严格按官方签名规范且单测与官方 SDK 签名结果一致；所有 SDK 均可注入 mock Transport/RoundTripper 做离线单测 | 依赖体积增大（华为 SDK 解包约 266 MB、go.mod 间接依赖增多）；需自行封装限流/重试/分页与统一模型；天翼云官方 SDK 默认 hook 会输出含 AK 的请求日志，必须禁用并自实现安全 hook |
| 全部云自实现 REST 客户端与签名 | 依赖最小、日志完全可控、请求可精细观测限流响应头 | 重复实现四套签名/模型/错误解析，易与云 API 版本漂移；维护成本高 |
| 仅用官方 SDK 默认配置（不封装限流/重试/脱敏） | 实现最短 | 违反“失败自动重试 3 次、按限流控制频率、日志不含 AccessKey”的技术约定；部分 SDK 默认日志会泄露 AK；无法统一 mock 测试 |

## 验证数据

### 1. 文档调研与接口清单（2026-12-15）

见附件 [ADR-13 四云接口清单](attachments/ADR-13-四云接口清单.md)。所有链接均为 2026-12-15 实际访问/检索的官方文档页面；未标注限流值的接口如实标注“文档未标注”，不编造数值。

### 2. 四云真实只读实测（2026-12-15）

实测方式：使用用户提供的四家云只读 AccessKey（仅通过环境变量在单条命令进程内注入，来自本机钥匙串，未打印、未写入文件或日志），运行 `node/internal/collectors/cloud/smoke` 中的 `TestRealReadOnlySmoke`（`CMA_CLOUD_REAL_TEST=1`）。测试环境 macOS 14 arm64、Go 1.26.4、直连公网端点。每次 API 调用均经过本次交付的限流、重试、错误映射与脱敏逻辑；以下为实际返回摘要（无资源时计数为 0 表示接口成功返回空列表，不代表编造数据）。

| 云 | 地域 / 资源池 | 调用结果（接口清单） | 实际返回计数 | 监控指标（近 14 天请求，period=3600，合成实例 ID 验证 API 可用性） | 备注 |
|---|---|---|---|---|---|
| 阿里云 | `cn-hangzhou` | 8 类资源接口全部成功（instances/disks/vpcs/subnets/security_groups/load_balancers/eips/buckets） | 实例 0、云盘 0、VPC 1、子网 1、安全组 1、LB 0、EIP 0、桶 0 | 成功：CMS `DescribeMetricList` 返回 5 条指标序列（`cpu_total`、`memory_usedutilization`、`diskusage_utilization`、`networkin_rate`、`networkout_rate`），数据点 0（合成实例 ID 无数据） | 账号在该地域仅可见 VPC/子网/安全组；已用非空 VPC/子网/安全组响应验证解析映射 |
| 华为云 | `cn-north-1`（`HUAWEI_PROJECT_ID` 未设置，SDK 经 IAM 项目查询接口自动解析 project_id） | 8 类资源接口全部成功 | 实例 0、云盘 0、VPC 0、子网 0、安全组 1、LB 0、EIP 0、桶 0 | 成功：CES `ShowMetricData` 返回 5 条序列（`cpu_util`、`mem_util`、`disk_util_inband`、`network_incoming_bytes_rate_inband`、`network_outgoing_bytes_rate_inband`），数据点 0 | 实测发现 `eip.cn-north-1.myhuaweicloud.com` 30s 超时不可达，已改为 VPC 终端节点 `vpc.cn-north-1.myhuaweicloud.com` 后 EIP 调用成功；非空安全组验证基本映射 |
| 腾讯云 | `ap-guangzhou` | 8 类资源接口全部成功 | 实例 0、云盘 0、VPC 0、子网 0、安全组 0、LB 0、EIP 0、桶 0 | 失败：`GetMonitorData` 对合成实例返回 `InvalidParameterValue: unauthorized operation or the instance has been destroyed`（非鉴权错误；因账号该地域无实例，未能验证真实指标数据） | COS `GetService` 返回空桶列表；所有接口鉴权与请求构造通过 |
| 天翼云 | 长沙42 资源池，`RegionID=200000002401` | 7 类资源接口成功（instances/disks/vpcs/subnets/security_groups/load_balancers/eips）；桶列表失败 | 实例 0、云盘 0、VPC 0、子网 0、安全组 0、LB 0、EIP 0、桶失败 | 成功：云监控历史查询 v4.2 返回 5 条序列（`cpu_util`、`mem_util`、`disk_util`、`net_in_bytes_rate`、`net_out_bytes_rate`），数据点 0；并通过 `/v4/monitor/query-items` 实测确认 ECS 维度键为 `uuid`、指标名以上述为准 | ZOS `GET /v4/oss/list-buckets` 实际返回 `oss.order.RegionNotOrdered`：`未在此资源池开通对象存储服务`（记录为实际报错，不视为代码失败）；其余 7 类 API 签名与请求通过 |

说明与待复核项：
- 上述账号在对应地域/资源池内资源为空（仅阿里/华为各见 1 个安全组等），因此“非空大列表分页、14 天实际监控数据点值、指标 Agent 有无差异”尚未在真实资源上验证；代码逻辑由 mock HTTP Transport 单元测试覆盖。建议后续用含实例/桶的只读 AK 复跑 `TestRealReadOnlySmoke` 完成复核。
- 真实 AK 可能具备较宽权限，尚未用按上述最小策略 JSON 绑定的子账号验证全部 Action（尤其阿里云 CMS 自定义策略 Action 与天翼云 IAM 1.1 三元组）；建议合并前/迭代内用最小策略子账号复核一次。
- 限流响应头未做主动压测（避免触发封禁）；客户端限流器按文档值在每次请求前等待，单测验证了令牌桶/间隔与重试退避。文档未标注速率的接口保守 5 QPS 待有资源时结合响应头复核。
- 天翼云长沙42 的 ZOS 对象存储服务未开通；`zos-global.ctapi.ctyun.cn` 为 OpenAPI 终端节点，ZOS 原生/S3 Endpoint 为 `https://changsha42.zos.ctyun.cn`，开通后可复核桶列表与对象数/容量接口。

### 3. 自动化测试与覆盖

- Go 单元测试（mock HTTP Transport / 接口注入）覆盖：限流令牌桶与并发/取消、重试 3 次指数退避与不可重试错误、分页（含重复 token 与最大页数）、错误分类与脱敏、凭据 env 读取（主名称与别名、华为 project_id 可选）与日志脱敏、四云各接口请求构造/签名（含阿里云 ACS 签名头、华为 X-Auth/签名头、腾讯 TC3 签名与 X-TC-Action/Version、天翼云 EOP 签名与官方 `GetSign` 对比）、四云响应解析与错误映射、能力声明与限流表完整性。
- 覆盖率（`go test -cover ./internal/collectors/cloud/...`）：`cloud` 95.2%、`aliyun` 86.6%、`huawei` 84.5%、`tencent` 88.3%、`ctyun` 84.8%（均满足领域/核心 ≥80%、其余 ≥60%）。
- `cd node && go vet ./... && gofmt -l . && go test -race ./...` 全部通过（含生成协议代码后）。
- Trivy v0.70.0：`trivy fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --skip-dirs web/node_modules .` 对 `node/go.mod` 与其他目标均为 0 漏洞，无新增 `.trivyignore`。

### 4. 缺失项分析与门禁补齐方案

| 缺失/受限项 | 涉及云 | 原因与限制 | 门禁补齐方案 | 需 PRD 标注（不直接改 PRD） |
|---|---|---|---|---|
| 内存/磁盘使用率监控（及部分网络指标） | 四家云 | 内存/磁盘指标依赖云主机内监控 Agent/VMTools（阿里云云监控 Agent；华为云 Telescope；腾讯云 CVM 监控组件，`CpuUsage/MemUsage/CvmDiskUsage` 需组件、`BaseCpuUsage` 免组件；天翼云 UVP VMTools）；未安装时 API 无数据 | 主机内采集：D-01 无代理或 D-03 轻量 Agent 采集；同步结果中标记缺失项与需补齐项 | D-02/3.3 说明内存/磁盘等主机内指标在未装云监控 Agent 时由主机内采集补齐；腾讯云 CPU 基础指标用 BaseCpuUsage |
| 对象存储桶对象数/容量/存储类型 | 腾讯云 COS | 官方 FAQ 明确 COS 无直接获取桶大小 API；存储类型为对象级属性，桶无单一存储类型 | 客户导入（对象存储桶清单/统计）；后续可选经云监控 `Qce/COS` 指标或 ListObjects 估算 | D-02 对象存储桶“每个桶的对象数、容量、存储类型”在腾讯云需客户导入或后续版本补齐 |
| ZOS 桶对象数/容量；ZOS 桶列表实测受限 | 天翼云 | ZOS OpenAPI 公开文档确认 `list-buckets` 但对象数/容量接口路径未确认；长沙42 实测返回未开通对象存储服务 | 客户导入；开通 ZOS 后按实际接口路径复核补齐；OOS 经典版 S3 `HEAD /{bucket}` 可作后续备选 | D-02 天翼云对象存储桶统计需客户导入或后续补齐；需在目标资源池开通 ZOS |
| 安全组规则明细 | 阿里云、腾讯云（D-02 仅要求安全组清单） | 清单接口不返回完整规则，需另调 DescribeSecurityGroupAttribute / DescribeSecurityGroupPolicies | 如后续需求要求规则，扩展现有只读接口或客户导入 | 若评估需要规则明细，需在 PRD/接口清单中明确范围 |
| ALB/NLB 负载均衡 | 阿里云 | SLB `DescribeLoadBalancers` 仅覆盖经典 CLB，ALB/NLB 属其他产品 API | 客户导入或后续接入 ALB/NLB 只读接口 | D-02 “负载均衡”范围在阿里云首版仅含 CLB，其余类型客户导入/后续扩展 |
| 14 天监控粒度/保留期与跨地域/分页 | 四家云 | 各云保留期与最小粒度未统一在接口页公布（天翼云基础监控文档 5 分钟、query-items period 15/60 秒；阿里云 CMS 60/300/900 秒）；所有采集按单地域/单资源池执行，需按地域循环；分页上限各异 | 适配层分页与时间范围参数化；缺失时段由主机内采集/客户导入补齐；上层按地域遍历 | D-02 说明监控粒度和保留期以云平台文档为准；首版按单地域同步，跨地域需逐地域执行 |
| 监控指标项名称/维度差异（实测修正） | 天翼云（及腾讯云无实例时验证受限） | 天翼云云监控 ECS 维度键为 `uuid`，磁盘指标为 `disk_util`、网络为 `net_in_bytes_rate/net_out_bytes_rate`；腾讯云合成实例报 InvalidParameterValue | 已通过 query-items 实测修正天翼云代码；腾讯云需有实例后复核指标数据 | 无需额外 PRD 标注（属实现细节），但需记录“真实指标数据待有资源复核” |

**门禁结论**：**通过（有条件）**。四家云 D-02 的资源清单与监控指标均存在公开只读 API 且已用真实只读 AK 完成接口可达性与签名/请求构造实测；缺失/受限项按第 8 章门禁改由主机内采集（D-01/D-03）或客户导入补齐，上述 PRD 标注内容清单提交 PRD 维护人后续修订。

### 5. 对后续任务的影响

- **T3-04~T3-07（云 API 同步）**：直接复用 `node/internal/collectors/cloud` 的 `Provider` 接口、统一资源/指标模型、`Capabilities`/`Supplements`、限流表（`RateLimits`）、重试策略（默认 3 次）、分页与凭据读取；按地域/资源池循环调用 `CollectAll` 或分项方法，将 `Snapshot.Errors` 与 `Supplements` 写入同步结果供界面展示需补齐项。需为各云子任务按 `docs/ops/configuration.md` 登记的 env 名称注入只读凭据；华为云建议显式设置 `HUAWEI_PROJECT_ID` 以避免每次 IAM 自动查询；天翼云需确认目标资源池已开通对应产品（ZOS）。
- **T3-10（云产品映射核对）**：`docs/adr/attachments/ADR-13-四云接口清单.md` 汇总的产品/接口口径可作为云产品映射核对记录的基础；如需更新 PRD 3.5.2，以官方目录为准。
- **权限材料**：`docs/delivery/permissions/` 四份 JSON 可直接用于客户安全审批与只读子账号创建；建议实际创建后用子账号复跑冒烟测试。
- **PRD 标注**：本任务未修改 `docs/REQUIREMENTS.md`，需标注清单见第 4 节表格与本节汇总，待 PRD 维护人处理。

### 6. 空账号/待复核项（真实 AK 复跑指引）

后续拿到含资源的只读 AK 或按最小策略创建的子账号后，可设置环境变量并运行：
`CMA_CLOUD_REAL_TEST=1 go test -count=1 -run TestRealReadOnlySmoke -v ./internal/collectors/cloud/smoke/`（可用 `CMA_CLOUD_REAL_PROVIDER=aliyun|huawei|tencent|ctyun` 单云执行）。凭据只从环境变量读取，输出已脱敏。

### 7. 2026-12-21 真实只读 AK 复核（T3-04~T3-07 收尾）

使用用户提供的只读 AK（经 macOS 钥匙串 + 单条命令进程环境变量注入，未落盘/未打印），运行 `TestRealReadOnlySmoke` 与新增 `TestRealSyncCollectorSmoke`（真实 `SyncCollector` 端到端同步）：

| 云 | 地域/资源池 | 接口冒烟 | 真实 SyncCollector 同步结果 | 说明 |
|---|---|---|---|---|
| 阿里云 | `cn-hangzhou` | 8 类资源全部可达；安全组 1、子网 1、VPC 1，实例/云盘/桶/EIP/SLB 为空；监控 5 序列 0 点 | summary 主机 1（无实例）、resources sg/subnet/vpc 各 1、supplements 3 类、无凭据泄露 | 需含实例/桶的账号地域复核监控数据点 |
| 华为云 | `cn-north-1` | 8 类资源全部可达；安全组 1，其余为空；监控 5 序列 0 点（`HUAWEI_PROJECT_ID` 未设置，IAM 自动解析成功） | summary 主机 1、resources security_groups 1、supplements 3 类、无凭据泄露 | 同上 |
| 腾讯云 | `ap-guangzhou` | 8 类资源接口成功（资源为空）；合成实例监控返回 `InvalidParameterValue`（无实例时的预期结果） | summary 主机 1、resources 空、supplements 3 类、无凭据泄露 | 需含实例账号复核 `BaseCpuUsage` 真实数据点 |
| 天翼云 | 长沙42 `200000002401` | 8 类资源全部成功：实例 6、云盘 9、VPC 4、子网 70、安全组 7、EIP 7、桶 38；监控 10 序列各 30 点 | 实例主机 6 条、metrics 1870 点、resources buckets 38 / disks 9 / eips 7 / security_groups 7 / subnets 70 / vpcs 4、supplements 3 类、无凭据泄露 | 实测发现官方 ctebs SDK 将 `provisionedIops` 声明为 string 而 XSSD 盘返回数字，导致 `list-ebs` 反序列化失败；已改为 EOP 自实现忽略该字段并加回归用例，修复后全量可达 |

结论：四家云均已完成一次真实只读 AK 同步（节点 `SyncCollector` 层），天翼云拿到完整资源与 14 天监控数据点；阿里云/华为云/腾讯云当前账号在所选地域资源为空（接口可达、无错误、缺失项按 ADR-13 上报），真实实例监控数据点待有资源账号/地域复核。控制台入库链路由 `CloudSyncIT` 覆盖。
