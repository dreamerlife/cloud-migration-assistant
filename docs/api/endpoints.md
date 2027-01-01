# 接口清单

> 状态：**计划** 表示尚未实现；实现后改为 **已实现**，并在"任务"列写明实际任务编号。路径均省略前缀 `/api/v1`。

## 认证与账号

计划任务：无（认证与邀请均已实现）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| POST | `/auth/login` | 登录；邮箱存在于多个租户时须带 `tenantId` | — | 已实现（T1-01） |
| POST | `/auth/refresh` | 刷新令牌；旧刷新令牌一次性失效 | — | 已实现（T1-01） |
| POST | `/auth/logout` | 退出，吊销刷新令牌 | — | 已实现（T1-01） |
| GET | `/auth/me` | 当前登录用户 | 登录即可 | 已实现（T1-01） |
| POST | `/auth/invitations/{token}/accept` | 设置密码并直接登录：接受项目成员邀请或账号激活令牌（7 天内有效，一次性） | — | 已实现（T1-05） |

登录、刷新、激活与当前账号的用户对象均返回 `customerAccount`，表示账号是否来自客户邀请。账号来源与项目角色分开，既有项目关系不随升级改变。

登录请求体 `{ "email", "password", "tenantId"? }`，返回 `{ accessToken, refreshToken, expiresIn, user }`；`user` 含 `adminLevel`（`PLATFORM_ADMIN` / `TENANT_ADMIN` / `null`）；访问令牌 15 分钟，刷新令牌 7 天且刷新时轮换；连续 5 次密码错误锁定 15 分钟（`40102`），锁定到期自动解锁。

## 平台管理与账号开通

对应任务：T1-01、T1-05、T1-06、T1-11（PJ-01、PJ-03、D-11）

平台管理员创建客户租户与首个租户管理员；租户管理员在本租户内开通服务方账号（待激活），两者共用 `/auth/invitations/{token}/accept` 激活设置密码并登录。管理身份每次请求从 `app_user.admin_level` 数据库校验（不信任令牌声明）：平台管理员接口要求 `PLATFORM_ADMIN`，租户管理员接口要求 `TENANT_ADMIN`，无权限返回 `40301`，未登录返回 `40101`。租户管理员接口的租户只取自登录主体，不接受请求参数 `tenantId`。账号激活链接 7 天有效、一次性，重发激活撤销旧链接；自动创建的租户管理员/服务方账号 `password_hash` 为空（待激活）。

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/platform/tenants` | 客户租户列表（含首个租户管理员邮箱与激活状态；平台保留租户不返回） | 平台管理员 | 已实现 |
| POST | `/platform/tenants` | 创建客户租户及首个租户管理员，返回激活链接与邮件状态 | 平台管理员 | 已实现 |
| POST | `/platform/tenants/{tenantId}/admins` | 为没有管理员的存量客户租户设置首位管理员 | 平台管理员 | 已实现（T1-05） |
| GET | `/platform/audit-logs` | 平台管理审计，分页只读 | 平台管理员 | 已实现（T1-06） |
| GET | `/tenant/audit-logs` | 当前租户管理审计，分页只读 | 租户管理员 | 已实现（T1-06） |
| POST | `/platform/tenants/{tenantId}/admins/{userId}/resend-activation` | 重发未激活租户管理员激活链接（撤销旧令牌） | 平台管理员 | 已实现 |
| GET | `/tenant/accounts` | 本租户账号列表（姓名、邮箱、管理身份、激活状态、创建时间） | 租户管理员 | 已实现 |
| POST | `/tenant/accounts` | 开通服务方账号（不分配项目角色），返回激活链接与邮件状态 | 租户管理员 | 已实现 |
| POST | `/tenant/accounts/{userId}/resend-activation` | 仅重发本租户待激活的普通服务方账号链接（撤销旧令牌） | 租户管理员 | 已实现 |

- 创建租户请求体 `{ "name", "adminEmail", "adminName" }`，返回 `{ tenantId, tenantName, createdAt, admin, activationUrl, mailSent }`；开通服务方账号请求体 `{ "email", "name" }`，返回 `{ account, activationUrl, mailSent }`。`activationUrl` 含明文令牌，只返回给管理员（邮件失败时 `mailSent=false` 可手工转发），不写入日志与审计详情。
- 重发激活返回 `{ activationUrl, mailSent }`；已激活账号重发返回 `40901`；同租户重复邮箱返回 `40901`；目标不存在或跨租户访问返回 `40401`。
- 审计动作：`TENANT_CREATE`（创建租户）、`ACCOUNT_CREATE`（创建租户管理员/服务方账号）、`ACTIVATION_RESEND`（重发激活）、`ACCOUNT_ACTIVATED`（账号激活设置密码）、`PLATFORM_ADMIN_BOOTSTRAP`（首次部署 Bootstrap 创建平台管理员）。
- 补设管理员请求体 `{ "existing": true, "email": "staff@example.org" }` 表示按本租户邮箱选择已激活的普通服务方账号。该模式不重设密码，不发激活信，返回空链接。`existing=false` 必须同时填写姓名 `name`，仅可新建，返回激活链接和 `mailSent`。同一租户串行校验，有管理员时拒绝重复设置（40901）。设置行为记录 `TENANT_ADMIN_ASSIGN`，新增账号另记 `ACCOUNT_CREATE`。
- 两个管理审计接口只读当前管理身份所在租户、`project_id is null` 的上述六种管理动作，不混入登录及项目审计。支持 `page`、`size`、`action`、`from`、`to`，时间范围左闭右开。平台创建租户和补设行为归平台，租户内开户与激活归本租户。普通项目成员、另一类管理员均无权访问。
- `mailSent=true` 仅表示 SMTP 已接受。未启用、不可用、发送异常或缺少对外地址而不能寄出有效链接时返回 false。未配置对外地址时接口返回相对路径，控制台按浏览器来源补全后展示和复制。激活通知及结果显示租户标识，同邮箱多租户登录时使用。
- 管理员账号列表的 `customerAccount` 标识客户来源。客户邀请与服务方激活不可交叉使用，管理员不得向客户签发服务方链接。首次设密、令牌消费及撤销其他未用链接在同一事务内，竞争失败、过期、已设密或来源不符返回 40001。项目邀请不负责密码重置。
- 项目邀请新邮箱只允许客户角色。已有账号获授 ENGINEER、ARCHITECT 或 PM（含角色变更）须为本租户已激活服务方账号，包含租户管理员，不含平台管理员和客户，违规返回 40001。成员响应的 `serviceEligible` 控制角色选项。创建项目同样校验资格，不符合返回 40301。项目原有成员及角色不自动调整。

## 项目与成员

计划任务：无（成员管理已完成）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects` | 项目列表（只返回当前用户参与的项目，带出本人在项目中的角色） | 登录即可 | 已实现（T1-04） |
| POST | `/projects` | 创建项目；创建人自动成为项目经理 | 已激活服务方账号 | 已实现（T1-04） |
| GET | `/projects/{projectId}` | 项目详情 | VIEW | 已实现（T1-04） |
| PUT | `/projects/{projectId}` | 编辑项目 | MEMBER | 已实现（T1-04） |
| POST | `/projects/{projectId}/archive` | 归档（停止采集任务；归档后写接口返回 `40302`） | MEMBER | 已实现（T1-04） |
| POST | `/projects/{projectId}/unarchive` | 取消归档 | MEMBER | 已实现（T1-04） |
| GET | `/projects/{projectId}/members` | 成员列表（含是否已设置密码） | MEMBER | 已实现（T1-05） |
| POST | `/projects/{projectId}/members` | 邀请成员：按项目角色集合邀请；仅客户可通过新邮箱邀请 | MEMBER | 已实现（T1-05） |
| PUT | `/projects/{projectId}/members/{userId}` | 替换全部角色（项目至少保留一名项目经理） | MEMBER | 已实现（T1-05） |
| DELETE | `/projects/{projectId}/members/{userId}` | 移除成员（项目至少保留一名项目经理） | MEMBER | 已实现（T1-05） |

项目成员合同（PJ-03、PJ-04，V25 配套）

- POST `/projects/{projectId}/members` 请求示例 `{"email":"user@example.org","roles":["ENGINEER","ARCHITECT"]}`。新客户邮箱仅可选 `["CUSTOMER"]`，生成一次性客户邀请。已开通账号直接加入，服务方资格要求见上节。响应 `{ member, inviteUrl, mailSent }`。
- PUT `/projects/{projectId}/members/{userId}` 以 `{"roles":["ENGINEER","PM"]}` 整体替换角色，成功返回更新后的成员。空集合、重复、未知、空元素、客户混选或仅传旧字段 `role` 一律返回 40001。顺序按 ENGINEER、ARCHITECT、PM 规范化，客户只返回单独 CUSTOMER。拒绝撤销或移除最后一名项目经理（40901）。成员管理须具备 MEMBER，归档写拒绝 40302。
- 项目列表、详情、创建与编辑、归档及恢复响应，以及成员列表、邀请和修改响应均使用 `roles` 数组。新建项目默认 `["PM"]`。不提供单值回退。权限按项目内任一角色满足即允许，客户仍须通过定版校验。账号管理权限独立。
- 邀请、移除审计包含 `roles`，变更审计的 `from`、`to` 均为完整数组。首次设置密码的客户邀请记录保留历史角色，不参与授权。接受邀请请求体 `{"password":"…"}`（至少 8 位），成功后返回访问令牌与刷新令牌。
- 升级须配套切换新版控制台、前端与调用脚本。数据库与旧版服务不兼容，见部署手册。

项目请求体 `{ "name", "customer", "clouds": ["aliyun"|"huawei"|"tencent"|"ctyun"], "startDate", "endDate" }`（日期为 `YYYY-MM-DD`）；返回 `{ id, name, customer, clouds, startDate, endDate, status, retentionDays, archivedAt, createdAt, updatedAt, roles }`。列表与创建是租户级操作，此时还没有项目上下文，因此不按项目角色校验；编辑、归档、取消归档按 PRD 2.1「管理项目与成员」仅项目经理可执行（权限码 `MEMBER`）。

## 节点

计划任务：无（节点状态推送已在 T1-12 实现）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| POST | `/projects/{projectId}/nodes/registration-tokens` | 生成注册令牌（24 小时有效、单次使用） | TASK | 已实现（T1-08） |
| GET | `/projects/{projectId}/nodes` | 节点列表（模式、版本、在线状态、最后心跳） | WORKBENCH | 已实现（T1-08） |
| DELETE | `/projects/{projectId}/nodes/{nodeId}` | 注销节点并断开长连接 | TASK | 已实现（T1-08） |
| GET | `/projects/{projectId}/nodes/registration-info` | 节点接入信息（控制台对外的 gRPC 地址） | WORKBENCH | 已实现（T1-12） |
| POST | `/nodes/register` | 节点注册：令牌 + CSR 换 mTLS 证书 | 免认证（令牌鉴权） | 已实现（T1-08） |
| GET | `/public/nodes/install.sh` | 节点一键安装与注册脚本 | 免认证 | 已实现 |
| GET | `/public/nodes/bin/{artifact}` | 节点二进制（`cma-node-linux-amd64`、`cma-node-linux-arm64`） | 免认证 | 已实现 |
| GET | `/public/nodes/bin/{artifact}.sha256` | 节点二进制 SHA-256 校验和（`<hex>  cma-node`） | 免认证 | 已实现 |
| GET | `/public/agents/install.sh` | Agent 一键安装脚本（Linux，T3-02） | 免认证 | 已实现（T3-02） |
| GET | `/public/agents/install.ps1` | Agent 一键安装脚本（Windows PowerShell，B-05） | 免认证 | 已实现（B-05） |
| GET | `/public/agents/bin/{artifact}` | Agent 二进制（`cma-agent-linux-amd64`、`cma-agent-linux-arm64`、`cma-agent-windows-amd64.exe`） | 免认证 | 已实现（T3-02、B-05） |
| GET | `/public/agents/bin/{artifact}.sha256` | Agent 二进制 SHA-256 校验和（`<hex>  cma-agent`） | 免认证 | 已实现（T3-02） |
| GET | `/public/agents/ca.crt` | 控制台 CA 证书（PEM，Agent 校验节点证书链，T3-03） | 免认证 | 已实现（T3-03） |
| GET | `/stream/nodes?projectId={projectId}` | 节点状态推送（SSE） | WORKBENCH | 已实现（T1-12） |

节点按项目注册（用户决定：`node` 表增加 `project_id`），因此接口挂在项目路径下按项目角色校验。
权限码从迭代 0 文档的 `VIEW` 调整为 `TASK`（仅交付工程师）：注册令牌等于授予一台服务器接入控制台的权限，
PRD 2.1 权限表中与之最接近的是「管理采集任务与凭据」。

生成注册令牌请求体 `{ "mode": "collect" | "migrate" }`，返回 `{ token, mode, expiresAt }`；明文令牌只返回一次，仓储只保存 SHA-256 摘要。

节点注册请求体 `{ "token", "name", "csrPem" }`（`csrPem` 为节点生成的 PKCS#10 CSR，私钥不离开节点），返回 `{ nodeId, mode, certificatePem, caCertificatePem, expiresAt }`。令牌无效、已使用或已过期统一返回 `40001`。证书由内置 CA 签发，CN 为节点标识，有效期 1 年；节点在到期前 30 天通过已建立的 mTLS 流提交 `CertRenewRequest` 续签。

节点列表项为 `{ id, projectId, mode, name, version, online, lastSeen, registeredAt, certExpiresAt, lastSeq, revoked, agentAdvertiseAddr }`；`online` 由 `lastSeen` 派生（90 秒未收到上行消息即离线），不单独持久化；`agentAdvertiseAddr` 来自节点 Hello 上报，格式为 `host:port`，旧节点或未配置时为 `null`。节点状态推送 SSE 与列表同构，包含该字段。

节点接入信息返回 `{ grpcAddress }`：`grpcAddress` 取自 `cma.node-gateway.public-grpc-address`（节点可达的 `host:port`），未配置时为 `null`，前端提示工程师手工填写。

节点状态推送是 `text/event-stream` 长连接：订阅时立即下发一次快照（节点列表 JSON，与 `GET /projects/{projectId}/nodes` 同构），之后每 2 秒比对一次、有变化才下发，保证节点上线后 5 秒内列表刷新；无变化时每 15 秒发一个注释帧（`: ping`）保活。单条连接最长 5 分钟，到期由客户端自动重连；单个项目的并发订阅上限默认 20，超出返回 `40901`。

节点安装包分发为免认证接口：`GET /public/nodes/install.sh` 返回一键安装脚本（`text/x-shellscript`）；`GET /public/nodes/bin/cma-node-linux-{amd64,arm64}` 返回二进制，`.sha256` 后缀返回 `<hex>  cma-node` 校验和。控制台镜像未随附对应二进制时返回 `50304`，未知文件名返回 `40401`。

- 项目标识走查询参数（`EventSource` 无法自定义请求头），鉴权仍用 `Authorization: Bearer`。
- **客户端的 `Accept` 须同时包含 `application/json`**：映射不声明 `produces`（响应类型由 `SseEmitter` 设为 `text/event-stream`），业务错误（`40301`、`40401` 等）按 JSON 返回；只声明 `text/event-stream` 时错误响应会因内容协商失败而变成 406。

## 审计

计划任务：无（审计已完成）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/audit-logs` | 审计日志查询（按项目、按时间倒序分页） | WORKBENCH | 已实现（T1-06） |
| GET | `/projects/{projectId}/audit-logs/export` | 导出 CSV | WORKBENCH | 已实现（T1-06） |

查询参数：`action`（动作过滤）、`from` / `to`（ISO-8601 UTC 时间，`to` 为不含的上界）、`page` / `size` / `sort`（通用分页）。返回 `{ items, total, page, size }`，条目为 `{ id, projectId, actor, action, target, detail, createdAt, actionLabel, actorLabel, targetLabel, detailSummary }`，`detail` 为 JSON 对象（可能为 null）。原始 `actor` / `action` / `target` / `detail` 为追溯用的存储字段；界面与 CSV 只展示 `actionLabel`、`actorLabel`、`targetLabel`、`detailSummary`，操作人、对象名称按页批量解析（用户姓名、节点名称、采集任务名称、主机名/IP），查不到时给出产品级兜底文案，不回退展示标识。

项目设置 → 审计日志可按操作、日期查询，导出使用相同条件。日期按本地时区转换为起始日零时至结束日次日零时的左闭右开区间。

云资源同步详情和同步清理对象按「厂商 · 地域中文名」展示，未收录的地域显示原编码。`target`、`detail` 保留原始值，CSV 使用相同的 `targetLabel`、`detailSummary`。

导出返回 `text/csv`（UTF-8 带 BOM）附件 `audit-logs.csv`，表头为「时间,操作人,动作,对象,详情」；导出动作本身写入一条 `EXPORT` 审计。归档项目仍可查询与导出。

已登记动作：采集重试 `COLLECT_TASK_RETRY`、登录 `LOGIN_SUCCESS` / `LOGIN_FAILED`、接受邀请 `INVITATION_ACCEPTED`、项目 `PROJECT_CREATE` / `PROJECT_UPDATE` / `PROJECT_ARCHIVE` / `PROJECT_UNARCHIVE`、成员 `MEMBER_INVITE` / `MEMBER_ROLE_CHANGE` / `MEMBER_REMOVE`、导出 `EXPORT`、凭据使用 `CREDENTIAL_USE`（T2-01）、采集命令 `COLLECT_COMMAND`（T2-02）、Agent 安装令牌 `AGENT_INSTALL_TOKEN`（T3-02）、Agent 批量下发 `AGENT_DEPLOY`（T3-02）、Agent 远程控制 `AGENT_CONTROL`（T3-01、T3-03）、云 API 同步 `CLOUD_SYNC`（T3-04）、资产清单导入 `INVENTORY_IMPORT` / `INVENTORY_IMPORT_APPLY`（T3-09）、无代理采样 `SAMPLING_START` / `SAMPLING_RENEW` / `SAMPLING_STOP` / `SAMPLING_FAILED` / `SAMPLING_TAKEOVER`（A-04）；人工调整、定版、模型调用在对应任务落地时接入（`ADJUST`、`FREEZE`、`MODEL_CALL`）。日志保留不少于 180 天。

## 采集任务

A-00 在 T2-07 的任务与 SSE 上增加采样意图、校验及摘要；A-03 节点调度与 A-04 控制台作业处理器、在线复核续期、归档撤销、Agent 接管与指标入库校验已接线。未完成双向能力协商时拒绝开启，不降级成单次任务。

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/collect-tasks` | 任务列表（分页） | WORKBENCH | 已实现（T2-07、A-00） |
| POST | `/projects/{projectId}/collect-tasks` | 创建任务并下发到在线采集节点 | TASK | 已实现（T2-07、A-00） |
| GET | `/projects/{projectId}/collect-tasks/{taskId}` | 任务详情与失败明细 | WORKBENCH | 已实现（T2-07、A-00） |
| GET | `/projects/{projectId}/collect-tasks/{taskId}/sampling` | 任务下逐主机采样作业分页与跳过原因 | WORKBENCH | 已实现（A-04） |
| POST | `/projects/{projectId}/collect-tasks/{taskId}/retry` | 重试失败主机（可选目标、替换主凭据） | TASK | 已实现（T2-07、T2-10、A-00） |
| POST | `/projects/{projectId}/collect-tasks/{taskId}/cancel` | 取消（下发 `TaskControl`） | TASK | 已实现（T2-07、A-00） |
| DELETE | `/projects/{projectId}/collect-tasks/{taskId}` | 删除已结束任务及其失败明细（未结束或采样仍在进行返回 `40901`） | TASK | 已实现（T2-07） |
| GET | `/stream/projects/{projectId}/collect-tasks` | 进度推送（SSE），含采样摘要 | WORKBENCH | 已实现（T2-07、A-00） |
| POST | `/projects/{projectId}/collect-tasks/{taskId}/stop-sampling` | 仅停止该任务的采样，保留配置结果；重复停止幂等 | TASK | 已实现（A-04） |

采样作业分页响应：`jobs` 为分页结果，条目为 `{ id, taskId, hostId, target, method, status, revision, startedAt, expiresAt, issuedAt, authorizedUntil, lastSampledAt, failureCount, failureReason, stopReason, updatedAt }`（不返回凭据别名与版本）；`skips` 为 `[{ target, reason }]`，原因取 `binding_missing` / `already_sampling` / `agent_takeover`。停止采样接口只停止该任务下仍有效的作业，返回更新后的任务详情；配置结果、失败明细与其他任务作业不变。持续采样完成后不自动删除凭据，仅释放使用关系。

创建请求体 `{ "name", "nodeId", "method": "ssh" | "winrm", "targets": ["IP" | "CIDR" | "主机名"], "credentialAlias", "jumpHosts"?: [{ "address", "credentialAlias" }], "items"?: ["system", ...], "samplingEnabled"?: boolean, "perfDays"?: 7 | 14 | 30, "concurrency"?: 1 ~ 200 }`：

- `targets` 在服务层解析、校验并去重（保留输入顺序）：IPv4 / IPv6 字面量按规范形式保存；IPv4 CIDR 前缀 ≤ 30 时排除网络地址与广播地址，`/31`、`/32` 保留全部地址；IPv6 CIDR 展开全部地址；主机名按 RFC 1123 校验并转小写、去掉末尾点。展开去重后仍超过 500 个返回 `40002`，非法地址或空目标返回 `40001`（`data` 含字段错误）。
- 缺省值：`items=[]`、`samplingEnabled=false`、`perfDays=14`、`concurrency=50`、`jumpHosts=[]`；`jumpHosts` 仅 SSH 支持且最多 8 级，地址为 `host` 或 `host:port`（默认端口 22 由节点补齐，IPv6 带端口用 `[addr]:port`）。
- SSH / WinRM 仅在 `samplingEnabled=true` 时请求持续采样。旧任务、旧客户端缺少该字段时保持单次，即使传入 14 天。重试继承原模式和周期并重新校验全部别名。云同步的历史窗口及 Agent 安装回退不授予持续采样权限。
- 开启采样须使用保留型主凭据与跳板凭据。校验失败返回 `40001`，字段为 `credentialAlias` 或 `jumpHosts[i].credentialAlias`。周期只允许 7、14、30 天。未协商能力时返回 `40901`，不下发、不保留待执行任务。
- `credentialAlias` 与各级跳板机 `credentialAlias` 必须已在项目凭据中登记且绑定到 `nodeId`，类型与采集方式匹配（SSH 用 `ssh_password` / `ssh_key`，WinRM 用 `winrm_password`）；否则 `40001`。
- 任务写入 `collect_task`（初始 `pending`）后经选中节点的 mTLS 长连接下发 `CollectTask`；节点必须是本项目未注销的采集节点且在线（90 秒内有上行消息），离线返回 `50301` 且不保留任务记录。
- 列表为通用分页（`page` / `size`，按 `createdAt` 倒序）；列表、详情、创建、重试、取消与 SSE 条目同构：`{ id, projectId, nodeId, name, method, targets, options: { credentialAlias, jumpHosts, items, perfDays, concurrency, samplingEnabled }, sampling, status, percent, failures: [{ target, reason, detail }], createdBy, retryOf, createdAt, updatedAt, startedAt, finishedAt }`。
- `sampling` 返回 `enabled`、`days`、`startedAt`、`expiresAt`、`status`、`total`、`pending`、`running`、`degraded`、`stopping`、`completed`、`stopped`、`failed`、`skipped`。总数只统计实际作业，跳过另计。无作业时无采样状态和时间，单次模式无采样天数。停止中优先，其次是异常（含失败与活动作业并存）、运行、待启动、失败、停止和到期。配置进度及失败明细保持独立。
- 状态词表（`collect_task.status`）：`pending` / `running` / `completed` / `failed` / `cancelled` / `stopped`，终态为 `completed` / `failed` / `cancelled` / `stopped`。节点 `TaskEvent` 仅上报 `running` / `completed` / `failed` / `cancelled`（部分主机失败时状态仍为 `completed`，失败主机见 `failures`）；项目归档把未结束的 `pending` / `running` 置为 `stopped`。
- 重试失败主机：仅允许终态且 `failures` 非空的任务（`pending` / `running` / `stopped` 或无失败主机返回 `40901`），不传请求体时重试全部失败目标。传入 `{ "targets": ["web-01"], "credentialAlias": "ssh-new" }` 时，`targets` 为原任务失败目标的非空不重复子集（最多 500），可省略主凭据别名沿用原值。校验节点、凭据类型、清理状态及采样或安装保留要求，沿用跳板与其他选项。新任务下发到原节点，`retryOf` 指向原任务，下发后记录 `COLLECT_TASK_RETRY`。`method=agent` 的重试任务会重新签发安装令牌（7 天有效，可用次数为本次选择的失败主机数）并随任务下发；原凭据被自动删除时可改选同节点可用凭据。
- 取消：仅允许 `pending` / `running` 任务（已结束返回 `40901`），向节点下发 `TaskControl{ task_id, action: "cancel" }` 成功后任务置为 `cancelled`；节点离线返回 `50301`。
- 删除：仅允许终态任务（`pending` / `running` 返回 `40901`），删除任务记录、失败明细与已结束的 `perf_sampling` 作业（`perf_sampling_binding` 级联清理）；该任务仍有活动采样作业（`pending` / `running` / `degraded` / `stopping`）时返回 `40901`，需先停止采样；重试任务保留并解除 `retryOf` 引用；主机、指标与审计记录不受影响。
- 单次任务首次进入 `completed`（含部分失败）且事务提交后，仅按绑定版本异步清理 `autoDelete=true` 的主凭据。失败、取消、归档停止和重复上报不清理。独立跳板凭据不随主凭据删除。缺少版本绑定的历史任务不能按别名清理新凭据。持续采样结束只释放使用关系。
- 节点上报：`TaskEvent` / `HostBatch` / `ConnectionBatch` / `AuditBatch` 由节点网关按 `(node_id, seq)` 幂等分发；`HostBatch` 写入 `host` 与 `host_snapshot` 并按 T2-08 规则做多来源合并（同项目按 IP、IP 为空按主机名；字段优先级 Agent > 无代理 > 云 API > 导入清单；`host.sources` / `host.field_sources` 记录来源；每个来源原始结果保存在 `host_snapshot`），`ConnectionBatch` 按项目与源 IP 解析源主机后按 `(project_id, src_host, dst_ip, dst_port)` 去重合并。已归档项目的上报一律拒绝（`40302`），不写入且回滚序号账本。
- 进度推送为 `text/event-stream`：订阅时立即下发一次最近 200 个任务的 JSON 数组快照，之后每 2 秒比对、有变化才推送；无变化每 15 秒发 `: ping` 注释帧；单条连接最长 5 分钟，单个项目并发订阅上限默认 20（超出 `40901`）。客户端 `Accept` 须同时包含 `application/json`。
- 归档项目上的写接口（创建、重试、取消、删除）返回 `40302`；读接口与 SSE 仍可访问。非项目成员或权限不足返回 `40301`，任务不存在或跨项目访问返回 `40401`，未登录返回 `40101`。

**合同样例（A-00）**

例如单次请求和持续请求可以使用同一保留型别名。下面的 UUID 是合同样例值。

```json
[
  {"name":"单次调研","nodeId":"01996000-0000-7000-8000-000000000001","method":"ssh","targets":["host-a"],"credentialAlias":"keep"},
  {"name":"持续调研","nodeId":"01996000-0000-7000-8000-000000000001","method":"ssh","targets":["host-a"],"credentialAlias":"keep","samplingEnabled":true,"perfDays":14}
]
```

两个对象分别提交，不接受数组请求体。下列为任务响应与 SSE 的字段摘录。第二条以已入库作业演示独立计数，当前版本尚未启用调度。

```json
[
  {"options":{"samplingEnabled":false,"perfDays":14},"status":"pending","sampling":{"enabled":false,"total":0,"skipped":0}},
  {"options":{"samplingEnabled":true,"perfDays":14},"status":"completed","sampling":{"enabled":true,"days":14,"status":"running","total":1,"running":1,"skipped":0}}
]
```

## 凭据

计划任务：无（凭据流转已完成）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/credentials` | 凭据别名与元数据列表 | VIEW | 已实现（T2-01、A-00） |
| POST | `/projects/{projectId}/credentials` | 录入/更新凭据（经选中在线采集节点 vault 保存，控制台只存别名与元数据） | TASK | 已实现（T2-01、A-00） |
| DELETE | `/projects/{projectId}/credentials/{alias}` | 删除（先删除节点 vault 中的凭据） | TASK | 已实现（T2-01、A-00） |

录入请求体 `{ "alias", "nodeId", "type": "ssh_password" | "ssh_key" | "winrm_password" | "cloud_ak_sk", "username", "secret", "passphrase"?, "autoDelete": true|false }`（`cloud_ak_sk` 时 `username` 为只读 AccessKey、`secret` 为 SecretKey，T3-04）：`secret` 为密码或私钥（私钥口令为可选 `passphrase`），只在请求内存中经节点 mTLS 长连接下发到选中的在线采集节点（`mode=collect`），由节点 vault 以 AES-256-GCM 加密保存（主密钥 0600），节点确认后控制台才写入元数据。控制台不保存 `username`、`secret`、`passphrase`，不写日志，响应不回显明文；列表项为 `{ alias, type, nodeId, autoDelete, createdAt, updatedAt, cleanupStatus, inUse }`，`inUse` 表示仍被未结束采集任务或有效采样作业占用（A-04）。

- 同一别名更新同一节点时覆盖节点 vault 中的凭据并保留 `createdAt`；已绑定到其他节点时返回 `40901`，需先删除旧凭据，避免旧节点残留加密副本。
- 节点离线返回 `50301`，节点未确认或超时返回 `50303`。保存失败不写入新元数据。删除先登记 `cleanupStatus=deleting`，节点确认后按相同版本删除元数据。失败保留 `failed` 状态并记录审计，允许再次手动删除，默认可用状态为 `ready`。
- 采集或采样仍占用别名时禁止覆盖和删除。自动删除型别名不得由并行任务重复占用，冲突返回 `40901`。凭据版本仅供内部匹配，API 和 SSE 不返回。
- `autoDelete` 是凭据属性。任务成功后的清理语义见上方采集任务条目。
- 归档项目上的 POST / DELETE 返回 `40302`，GET 仍可查看；审计动作 `CREDENTIAL_USE` 的 `detail` 记录 `action`（`store`/`delete`/`auto_delete`）、`alias`、`type`、`nodeId`、`autoDelete`，不记录任何敏感值。

## 主机与清单

计划任务：无（T3-08、T3-09、T3-16 已实现；导出清单待后续任务）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/hosts` | 主机列表（运行状态、Agent 状态等组合筛选、分页） | VIEW | 已实现（T2-11） |
| GET | `/projects/{projectId}/hosts/{hostId}` | 主机详情 | VIEW | 已实现（T2-11） |
| GET | `/projects/{projectId}/hosts/sudoers` | 下载 PRD 3.2.3 只读 sudoers 配置片段（仅含 4 条只读命令；客户角色 40303，非成员 40301，归档只读可访问） | VIEW | 已实现（T3-08） |
| GET | `/projects/{projectId}/hosts/filters` | 主机筛选项（应用、来源、标签） | VIEW | 已实现（T2-11） |
| GET | `/projects/{projectId}/hosts/{hostId}/metrics` | 主机性能曲线、统计值与缺失时段（`days=7/14/30`，默认 14；`metrics` 可选筛选；客户 40303、非成员 40301、跨项目 40401、归档只读） | VIEW | 已实现（T3-16） |
| GET | `/projects/{projectId}/hosts/export` | 导出清单 | VIEW | 计划 |
| GET | `/templates/inventory` | 清单模板下载（PRD 3.2.4 + ADR-13 对象存储桶 sheet，`poi-ooxml`） | 登录即可 | 已实现（T3-09） |
| POST | `/projects/{projectId}/inventory-imports` | 上传清单并比对（xlsx/csv，≤2000 行，超限/非法 `40003`，归档 `40302`） | TASK | 已实现（T3-09） |
| POST | `/projects/{projectId}/inventory-imports/{importId}/apply` | 确认合并与逐条冲突解决（写 `inventory_adjustment` 与审计） | TASK | 已实现（T3-09） |

- 模板下载 `GET /api/v1/templates/inventory`：需登录（任意已登录用户），返回 `cma-inventory-template.xlsx`（`资产清单` 与 `对象存储桶` 两个 sheet，PRD 3.2.4 + ADR-13 缺失项列）。
- 上传 `POST /projects/{projectId}/inventory-imports`：`multipart/form-data` 字段 `file`，支持 `.xlsx` / `.csv`，文件 ≤ 10MB（控制台 `spring.servlet.multipart.max-file-size=10MB`、`max-request-size=12MB`；超过 10MB 由容器拦截返回 `41301`）、数据行 ≤ 2000，行数超限/格式非法/环境值非法/仅表头返回 `40003`；CSV/XLSX 单元格对 `=`/`+`/`-`/`@` 开头内容加前导单引号防公式注入。返回 `{ id, projectId, filename, status, totalRows, matchedCount, uncollectedCount, extraCount, conflictCount, bucketRowCount, matched[], uncollected[], extra[], conflicts[], createdAt }`，四类明细项含 `key`（如 `row-6`）、`ip`、`hostname`、`row`、`conflicts[{field, collectedValue, importValue}]`。
- 确认合并 `POST /projects/{projectId}/inventory-imports/{importId}/apply`：请求体 `{ "decisions": [{ "key": "row-6", "field": "hostname"|"app_name", "choice": "collected"|"import" }] }`（缺省按 `collected`；字段或取值非法返回 `40001` 且字段定位 `decisions`）；返回 `{ id, status, createdHosts, flaggedExtra, resolvedConflicts, importedBuckets }`。合并行为：清单有未采集 → 新建主机并标记 `未采集`、应用不存在自动创建；已采集清单无 → 标记 `清单外`；`import` 来源字段不覆盖更高优先级来源（`agent`/`ssh`/`winrm`/`cloud_api`）已有字段，仅用户显式选择 `import` 时覆盖并写 `field_sources=import`；每条冲突写 `inventory_adjustment`，上传/合并分别写审计 `INVENTORY_IMPORT` / `INVENTORY_IMPORT_APPLY`；保留 `host_snapshot(source=import)`；对象存储桶 sheet 按 `provider + region + bucketName` upsert `cloud_resource(resource_kind=bucket)`（与云同步同一行，payload 含 `object_count`/`size_bytes`/`storage_class`/`source=customer_import`）。重复确认返回 `40001`，归档 `40302`，跨项目 `40401`，非成员 `40301`。

- 列表查询参数：通用分页 `page` / `size`（按 `updatedAt` 倒序，`size` ≤ 100）、`keyword`（主机名 / IP / 操作系统模糊匹配，忽略 `%`、`_` 通配）、`source`（`agent` / `ssh` / `winrm` / `cloud_api` / `import`，非法返回 `40001`）、`appId`、`tag`（主机 `flags` 标签）。列表项为 `{ id, projectId, ip, hostname, osName, osVersion, vcpu, memGb, appId, appName, sources, flags, roles, fieldSources, updatedAt, powerStatus, powerStatusAt, agentStatus, agentLastSeenAt, agentControlAt, publicIps }`；`sources` 为历史来源（包含 `agent` 表示历史上曾由 Agent 采集），`agentStatus` 为当前 Agent 状态（`installed` / `stopped` / `uninstalled`，仅无代理/云 API/导入发现的主机为 `null`），`agentLastSeenAt` 为最近 Agent 上报时间，`agentControlAt` 为最近停止/卸载成功回执时间。`publicIps` 为云侧公网地址（EIP/固定公网 IP，纯地址不含掩码），只读、仅云 API 同步整体刷新（旧节点未上报保持原值，解绑清空），无公网地址为空数组；以公网地址上报的采集按该列辅助匹配到同一主机，`ip` 仍为私网主身份。
- 列表可独立或组合传入 `powerStatus` 与 `agentStatus`，和其他查询条件取交集，先筛选再分页和统计。空白不筛选，非法值返回 `40001` 并定位字段。运行状态支持 `running`（运行中）、`stopped`（已关机）、`starting`、`stopping`、`restarting`、`creating`、`error`、`unknown`（厂商返回未识别值）、`none`（没有云状态，显示 —）。Agent 筛选支持 `installed`、`stopped`（已停止）、`uninstalled`、`none`（未安装，匹配空状态）。
- 列表和详情的 `powerStatus` 仅取本主机最新 `cloud_api` 快照的 `cloud.status`，按 `collected_at`、快照 ID 倒序取首条。`powerStatusAt` 为该快照的采集时间，无快照时为空。主机运行状态随云同步刷新，独立于 Agent 安装与控制状态。两列默认展示，可通过列设置独立隐藏。
- 主机详情为 `{ host: 列表项, middleware: [{ type, version, instanceKey, evidence }], processes: [{ pid, user, comm, args }], ports: [{ protocol, address, port, process, pid }], disks: [{ name, type, model, sizeBytes, rotational, mountpoint }], partitions: [{ device, mountpoint, fstype, sizeBytes, usedBytes, availableBytes }] }`；`middleware` 来自 T2-09 识别结果（`host_middleware`），`processes`、`ports`、`disks`、`partitions` 取来源优先级最高的有效快照（`host_snapshot`，规则同 T2-09 识别）；`disks`/`partitions` 解析快照 `resources.disks`、`resources.partitions`（Linux `lsblk`/`df`，Windows `Win32_DiskDrive`/`Win32_LogicalDisk`）。
- 性能曲线 `GET /api/v1/projects/{projectId}/hosts/{hostId}/metrics`：查询参数 `days` 支持 `7`/`14`/`30`（默认 14，非法 `40001` 且字段定位 `days`），`metrics` 可选逗号分隔 9 类指标（`cpu,mem,disk_used,disk_iops_r,disk_iops_w,disk_bps_r,disk_bps_w,net_rx,net_tx`，非法 `40001` 且字段定位 `metrics`）；返回 `{ hostId, days, from, to, series: [{ metric, points: [{ ts, avg, max }] }], stats: [{ metric, windowDays, avg, p95, peak }], gaps: [{ startTs, endTs }] }`。`series` 按指标稳定顺序返回请求指标（无数据为空数组），`stats` 与返回曲线同窗口同口径计算（`avg` 为窗口内分钟 `avg` 均值、`p95` 为 `percentile_cont(0.95)`、`peak` 为 `max(max)`，空窗口不返回该指标统计值），`gaps` 先触发 T3-14 断点检测/持久化（补采闭合后自动清除）再返回 `[from, to]` 内缺失区间；客户角色未定版 `40303`，非项目成员 `40301`，跨项目/跨租户主机 `40401`，归档项目只读可查。
- 筛选项返回 `{ applications: [{ id, name }], sources: [...], tags: [...] }`，用于列表筛选下拉。
- 权限 `VIEW`；客户角色仅可查看已定版结果，未定版返回 `40303`（`CustomerScope.requireFrozen`）；归档项目只读仍可访问；非项目成员 `40301`，主机不存在或跨项目 `40401`，未登录 `40101`。
- 性能：V11 为 `host` 增加分页与筛选索引；`HostQueryIT` 集成测试写入 2000 台主机后连续 3 次请求第 1 页（`size=20`）最大耗时 ≤ 2 秒，并校验关键字/来源/应用/标签筛选结果。

## Agent

计划任务：无（T3-02、T3-03 已实现）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/agents/install-info` | 一键安装命令默认参数（Agent 接入地址、控制台地址、是否跳过证书校验） | WORKBENCH | 已实现（T3-02） |
| POST | `/projects/{projectId}/agents/install-tokens` | 生成 7 天安装令牌与一键安装命令 | TASK | 已实现（T3-02） |
| POST | `/projects/{projectId}/agents/deploy` | 批量下发：经 SSH/WinRM 探测系统，自动跳过 3.2.2 不支持主机改走无代理并计数 | TASK | 已实现（T3-02） |
| POST | `/projects/{projectId}/agents/control` | Agent 远程控制：`stop` 停止采集 / `uninstall` 卸载并清理服务、证书、工作目录与程序目录（生成 `controlId` 与 120 秒有效期，定向发往该 Agent 所属采集节点；返回 `status=issued` 仅表示已下发待确认） | TASK | 已实现（T3-01、T3-03、B-04） |
| GET | `/projects/{projectId}/agents/control/{controlId}` | 查询控制指令状态与 Agent 回传的执行结果：`issued` / `completed` / `failed` / `expired` | WORKBENCH | 已实现（B-04） |
| GET | `/public/agents/install.sh` | Agent 一键安装脚本（Linux） | 免认证 | 已实现（T3-02） |
| GET | `/public/agents/install.ps1` | Agent 一键安装脚本（Windows PowerShell） | 免认证 | 已实现（B-05） |
| GET | `/public/agents/bin/{artifact}` | Agent 二进制（`cma-agent-linux-amd64`、`cma-agent-linux-arm64`、`cma-agent-windows-amd64.exe`） | 免认证 | 已实现（T3-02、B-05） |
| GET | `/public/agents/bin/{artifact}.sha256` | Agent 二进制 SHA-256 校验和（`<hex>  cma-agent`） | 免认证 | 已实现（T3-02） |
| GET | `/public/agents/ca.crt` | 控制台 CA 证书（PEM，仅公钥证书，T3-03） | 免认证 | 已实现（T3-03） |

- 安装默认参数 `GET /projects/{projectId}/agents/install-info` 返回 `{ serverAddr, consoleUrl, insecure }`：取控制台配置 `CMA_AGENT_DEFAULT_SERVER_ADDR` / `CMA_AGENT_DEFAULT_CONSOLE_URL` / `CMA_AGENT_DEFAULT_INSECURE`，未配置时为空字符串与 `false`。「一键安装命令」表单切换采集节点时优先预填该节点的 `agentAdvertiseAddr`（来自节点 Hello 上报），无节点值或未选择节点时回退控制台默认 `serverAddr`，仍为空则留空要求填写，允许手动覆盖；`CMA_AGENT_DEFAULT_SERVER_ADDR` 仅作私有化可选兜底，SaaS 可留空。
- 生成安装令牌请求体 `{ "nodeId"?, "maxUses"?, "serverAddr"?, "consoleUrl"?, "insecure"? }`（`maxUses` 1~1000，默认 100；`serverAddr` / `consoleUrl` 至少由请求提供或控制台配置提供，缺失返回 `40001`；优先预填已配置的 `consoleUrl`，为空时使用 `window.location.origin`，允许修改为目标主机可达的地址），返回 `{ id, token, expiresAt, maxUses, serverAddr, installCommand, installCommandWindows }`；令牌明文只返回一次，仓储只保存 SHA-256 摘要，有效期 7 天；`installCommand` 形如 `curl -fsSL [-k] <console>/api/v1/public/agents/install.sh | sudo bash -s -- --token <令牌> --server <采集节点地址> --console <console> [--insecure]`；当 `consoleUrl` 使用 HTTPS 时，`installCommandWindows` 为直接粘贴至管理员 PowerShell 的命令，验证 TLS 和脚本内容摘要后执行。HTTP 下此字段为空串，Linux 命令仍可用。`insecure` 仅作用于 Linux。
- 批量下发请求体 `{ "nodeId", "method": "ssh"|"winrm", "targets", "credentialAlias", "jumpHosts"?, "concurrency"?, "fallbackToAgentless"? }`，返回 `{ deployTaskId, agentlessTaskId, tokenId, tokenExpiresAt, supportedTargets, unsupportedSkipped, unsupportedSkippedCount, agentlessFallbackCount, ebpfFallbackCount }`：已采集过的目标按 `host` 表 OS 信息预筛选 PRD 3.2.2 不支持系统（CentOS 6 及更早、RHEL 6 及更早、Windows Server 2008 R2 及更早、32 位），跳过安装并为这些目标创建无代理采集任务（`method = 请求 method`）；支持的目标创建 `method = agent` 任务并随 `CollectTask.install_token` 下发安装令牌。节点侧探测到的不支持系统经 `AgentInstallBatch` 上报后自动创建无代理回退任务；主凭据与 SSH 跳板凭据均须为保留型凭据（`autoDelete=false`），使用自动删除型凭据返回 `40001`（字段 `credentialAlias` / `jumpHosts[i].credentialAlias`）；运行时回退任务在独立事务中创建，创建失败时写 `AGENT_DEPLOY` 失败审计（`detail.result=failed`）并记录告警，不回滚上报事务、不关闭节点上报流；受支持的 Windows 主机经 WinRM 执行 `install.ps1`，取得新进程首个上报确认并校验 `cma-agent.exe --capabilities` 后上报 `installed` 与能力回退状态。节点重启/重连后控制台不会自动重发 `pending/running` 任务，被打断的任务需人工取消后重新下发。
- 资源清单的主机操作与资源详情提供 Agent 控制；历史来源 `sources` 与当前 Agent 状态 `agentStatus` 解耦，入口按 `agentStatus` 控制：无 Agent 记录不显示，`uninstalled` 置灰并提示「Agent 已卸载」，`stopped` 置灰并提示重启 Agent；Agent 再次上报后自动恢复为 `installed`。执行状态按回执显示；当前浏览器会话按用户、项目和主机保留最近的控制 ID，重新打开可查询结果。WinRM 未开启时，任务详情可带入目标与节点生成单次安装命令。批量下发可打开安装或回退任务。
- 远程控制请求体 `{ "hostId", "action": "stop"|"uninstall" }`，返回 `{ hostId, hostIp, action, controlId, status, issuedAt, expiresAt }`：`hostIp` 取 Agent 实际上报的 IP 原文，按该次上报所属的采集节点定向下发 `ConsoleMessage.agent_control_request`（携带 `controlId` 与签发/到期时间），所属节点离线返回 `50301`，主机或节点不存在返回 `40401`，Agent 已卸载、绑定尚未建立或地址已不属于该主机返回 `40901`，参数非法 `40001`；写审计 `AGENT_CONTROL`（记录 hostId/nodeId/hostIp/action/controlId/expiresAt）。`status` 固定为 `issued`，只表示指令已下发等待 Agent 确认，不代表执行成功；采集节点只对当前活跃（90 秒内有上报）的 Agent 安装实例绑定指令，实例变化（重新安装）、过期或被新指令覆盖时旧指令失效；节点无法入队时（参数无效、指令已过期、目标主机无在线 Agent 实例或实例长时间未上报）直接向控制台回传 `AgentControlResult(ok=false)` 与产品级失败原因，避免仅显示 `expired` 未确认。执行结果由 Agent 经采集节点回传（`AgentReport.control_result` → `NodeMessage.agent_control_result`），`GET /projects/{projectId}/agents/control/{controlId}` 返回 `{ hostId, hostIp, action, controlId, status, error, issuedAt, expiresAt, completedAt }`：回执须匹配指令所属租户、项目、采集节点及上报地址，下发失败也记录为 `failed`，超过 `expiresAt` 仍未确认返回 `expired`；指令不存在或跨项目返回 `40401`。
- 归档项目写操作返回 `40302`；仅交付工程师（`TASK`）可调用；跨项目不可用（`40301`/`40401`）。
- 安装包分发为免认证接口：`GET /public/agents/install.sh` 返回 Linux 一键安装脚本（`text/x-shellscript`）；`GET /public/agents/install.ps1` 返回 Windows 一键安装脚本（`text/plain;charset=UTF-8`，B-05）；`GET /public/agents/bin/cma-agent-linux-{amd64,arm64}` 与 `cma-agent-windows-amd64.exe` 返回二进制，`.sha256` 后缀返回 `<hex>  cma-agent` 校验和；`GET /public/agents/ca.crt` 返回 CA 证书（PEM，安装脚本写入配置目录供 Agent 校验节点证书链，T3-03）。安装脚本按平台分别检查所需产物，Linux 检查两种架构，Windows 仅检查 x64 EXE。对应产物缺失返回 `50305`，未知文件名返回 `40401`。`install.ps1` 与 `ca.crt` 通过响应头 `X-Content-SHA256` 提供响应体的 SHA-256 十六进制摘要。

## 应用与依赖

计划任务：T4-01、T4-02

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/applications` | 应用列表 | VIEW | 计划 |
| POST | `/projects/{projectId}/applications` | 创建应用 | VIEW | 计划 |
| PUT | `/projects/{projectId}/applications/{appId}` | 编辑应用 | VIEW | 计划 |
| POST | `/projects/{projectId}/applications/{appId}/hosts` | 批量归属主机 | VIEW | 计划 |
| GET | `/projects/{projectId}/dependencies` | 应用级依赖拓扑 | VIEW | 计划 |
| GET | `/projects/{projectId}/hosts/{hostId}/connections` | 主机出入向连接 | VIEW | 计划 |

## 评估

计划任务：T4-06 ~ T5-06

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/assessment/summary` | 6R 分布与规格汇总（?cloud=） | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/hosts/{hostId}` | 单机评估与原因 | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/cloud-compare` | 四云对比 | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/storage` | 存储评估 | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/network` | 网络与接入 | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/databases` | 数据库评估 | VIEW | 计划 |
| GET | `/projects/{projectId}/assessment/transfer` | 数据迁移估算（?bandwidth=） | VIEW | 计划 |
| POST | `/projects/{projectId}/assessment/hosts/{hostId}/overrides` | 人工调整 | ADJUST | 计划 |
| GET | `/projects/{projectId}/assessment/overrides` | 调整记录 | VIEW | 计划 |
| GET | `/projects/{projectId}/risks` | 风险清单 | VIEW | 计划 |
| PUT | `/projects/{projectId}/risks/{riskId}` | 更新风险状态 | VIEW | 计划 |
| GET | `/projects/{projectId}/versions` | 定版列表与差异数 | VIEW | 计划 |
| POST | `/projects/{projectId}/versions` | 定版 | FREEZE | 计划 |

## 波次

计划任务：T5-07

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/waves` | 波次推荐 | VIEW | 计划 |

## 报告

计划任务：T6-01、T6-02

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| POST | `/projects/{projectId}/versions/{versionNo}/reports` | 生成报告（Word + Excel） | FREEZE | 计划 |
| GET | `/projects/{projectId}/reports/{reportId}/files/{type}` | 下载 docx / xlsx | FREEZE | 计划 |

## 问卷

计划任务：T5-08、T5-09

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/surveys` | 问卷状态列表 | VIEW | 计划 |
| PUT | `/projects/{projectId}/surveys/{appId}` | 代填 | VIEW | 计划 |
| POST | `/projects/{projectId}/surveys/{appId}/links` | 生成免登录链接 | VIEW | 计划 |
| GET | `/public/surveys/{token}` | 免登录读取 | — | 计划 |
| PUT | `/public/surveys/{token}` | 免登录提交 | — | 计划 |
| GET | `/projects/{projectId}/confirmations` | 待确认事项 | VIEW | 计划 |
| PUT | `/projects/{projectId}/confirmations/{id}` | 记录结论 | VIEW | 计划 |

## AI 助手

计划任务：T6-03 ~ T6-07

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| POST | `/projects/{projectId}/assistant/messages` | 提问（SSE 流式返回） | VIEW | 计划 |
| GET | `/projects/{projectId}/assistant/mode` | 当前模式 | VIEW | 计划 |
| PUT | `/projects/{projectId}/assistant/settings` | 模型配置与开关 | VIEW | 计划 |

## 工作台

计划任务：T6-10

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/dashboard` | 工作台指标与待办 | WORKBENCH | 计划 |

## 数据迁移

计划任务：T7-03、T8-07

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| GET | `/projects/{projectId}/migration-tasks` | 任务列表（?type=db|obj|file） | WORKBENCH | 计划 |
| POST | `/projects/{projectId}/migration-tasks` | 创建任务 | MIGRATION | 计划 |
| POST | `/projects/{projectId}/migration-tasks/precheck` | 前置检查（数据库、目标写权限） | MIGRATION | 计划 |
| GET | `/projects/{projectId}/migration-tasks/{taskId}` | 任务详情 | WORKBENCH | 计划 |
| POST | `/projects/{projectId}/migration-tasks/{taskId}/actions/{action}` | 控制：start / pause / resume / sync / verify / cancel | MIGRATION | 计划 |
| GET | `/projects/{projectId}/migration-tasks/{taskId}/diffs` | 校验差异（可导出） | WORKBENCH | 计划 |
| GET | `/projects/{projectId}/migration-sources/{hostId}/tree` | 目录树或库表树（?path=） | WORKBENCH | 计划 |
| POST | `/projects/{projectId}/migration-tasks/estimate` | 耗时与出流量估算 | MIGRATION | 计划 |
| GET | `/stream/projects/{projectId}/migration-tasks` | 进度推送（SSE） | WORKBENCH | 计划 |

## 云 API 同步

计划任务：无（T3-04 ~ T3-07 已实现）

| 方法 | 路径 | 说明 | 权限 | 状态 |
|---|---|---|---|---|
| POST | `/projects/{projectId}/cloud-sync` | 触发云 API 同步或从成功任务再次同步（AK/SK 仅经内存 + 节点 mTLS 流传递） | TASK | 已实现（T3-04） |
| GET | `/projects/{projectId}/cloud-resources` | 查询已同步云资源（支持 provider/resourceKind 筛选） | VIEW | 已实现（T3-04） |
| GET | `/projects/{projectId}/cloud-supplements` | 查询 ADR-13 缺失项与补齐来源 | VIEW | 已实现（T3-04） |

- 触发同步请求体 `{ "nodeId", "provider": "aliyun"|"huawei"|"tencent"|"ctyun", "regions": ["cn-hangzhou", ...], "credentialAlias", "perfDays"?: 7|14|30, "sourceTaskId"?: UUID }`（`perfDays` 默认 14）：`credentialAlias` 必须是绑定在该 `nodeId` 上的 `cloud_ak_sk` 凭据（AK/SK 只经内存与节点 mTLS 流进入节点 vault，控制台只存别名与元数据，不落库、不写日志/审计）；创建 `CollectTask(method=cloud_api, targets=[provider:region], items=[cloud_resources, metrics], perfDays)` 并下发到节点，返回任务；节点离线返回 `50301` 且回滚任务；写审计 `CLOUD_SYNC`（记 provider/nodeId/regions/perfDays，再次同步附 sourceTaskId，展示投影为原任务名称）。
- 再次同步仍使用 `POST /projects/{projectId}/cloud-sync`，指定 `sourceTaskId`，并明确提交本次凭据别名。校验原任务属于当前项目、为已完成且无失败目标的云 API 任务，厂商、全部地域、节点、性能周期保持原样。原任务不存在返回 `40401`，不满足状态或类型要求返回 `40901`，范围不一致返回 `40001`。重新绑定所选凭据版本，成功后按凭据删除策略清理。新任务独立创建，审计记录原任务 ID，不占用失败重试关系。
- 权限与归档：触发 `TASK`、查询 `VIEW`（客户角色未定版读取云资源/缺失项返回 `40303`）；非项目成员 `40301`，归档项目触发同步 `40302`；参数非法返回 `40001`。
- 地域显示目录为 `web/src/data/cloud-regions.json`，由 Web 直接导入、`cma-platform` 在 Maven 构建时打包。按厂商和地域编码共同匹配，`displayOnly` 仅用于已有资源及历史记录。新建任务的天翼云地域仅列长沙42（`200000002401`）。地域搜索支持中文名称和原编码，任务目标、失败重试与再次同步仍提交原编码。对象存储优先取桶实际位置，阿里云 OSS 位置可带 `oss-` 前缀。
- 维护地域目录时参考 [阿里云 ECS](https://help.aliyun.com/zh/ecs/user-guide/regions-and-zones)、[阿里云 OSS](https://help.aliyun.com/zh/oss/user-guide/regions-and-endpoints)、[华为云 ECS SDK](https://github.com/huaweicloud/huaweicloud-sdk-go-v3/blob/master/services/ecs/v2/region/region.go)、[华为云区域](https://support.huaweicloud.com/usermanual-aos/rf_04_0020.html)、[腾讯云 CVM](https://cloud.tencent.com/document/product/213/6091) 和 [腾讯云 COS](https://cloud.tencent.com/document/product/436/6224)。实际可用范围由云账号授权和对应服务决定。
- 资源清单 → 云资源按类型查询云盘、VPC、子网、安全组、负载均衡与弹性公网 IP，支持厂商、地域与名称或 ID 筛选。对象存储保留独立页签。
- 查询返回：`cloud-resources` 为 `{id, provider, region, resourceKind, resourceId, name, payloadJson, syncedAt}`（`resourceKind` 取 `disk`/`vpc`/`subnet`/`security_group`/`load_balancer`/`eip`/`bucket`）；`cloud-supplements` 为 `{id, provider, region, item, reason, fallback, updatedAt}`（`fallback` 取 `host_collect`/`customer_import`/`monitor_api`/`none`）。
- 入库路径：节点执行 `cloud_api` 任务，实例经 `HostBatch(source=cloud_api)` 走多来源合并（优先级 `agent > ssh/winrm > cloud_api > import`，同步触发中间件识别）；云 API 主机优先按 payload `cloud.provider + cloud.region + cloud.instance_id` 匹配已有主机并刷新 IP、主机名、OS、规格等字段，未命中再按 IP 回退（目标 IP 已被项目内其他主机占用时保留原 IP 并记录告警，避免唯一约束冲突导致整批回滚）；首条实例记录或无实例时 `cloud.summary=true` 的地域摘要记录携带 `cloud_resources` 与 `supplements`，控制台入库 `cloud_resource`/`cloud_sync_supplement`（摘要记录不创建主机），并视为该厂商+地域的完整快照：删除云上已不存在的云资源及带该厂商/地域 `cloud_api` 快照的陈旧主机（失败项 `cloud_errors`/`cloud.errors` 标记的资源类型与 `instance` 不清理；主机无论是否含 agent/ssh 等来源、是否存在评估/调整/风险/采样数据，均在事务内连同关联数据一并删除，并写入 7 天删除墓碑屏蔽残留 Agent 上报重建主机（命中残留上报时滑动续期，仅云 API 重新创建主机时清除墓碑），主机最新 `cloud_api` 快照属于其他厂商/地域时保留；某资源类型本次为空数组/采集失败或快照中没有任何实例时跳过对应陈旧清理并在服务端日志输出 skipped 原因；`payload.source=customer_import` 的客户导入补齐资源保留；自动清理写入审计动作 `CLOUD_SYNC_RECONCILE`）；节点对实例采集失败或“整份快照为空且存在采集错误”按同步失败上报，并在节点日志输出按资源类型脱敏的失败原因；桶的 `object_count`/`size_bytes` 未采集时 payload 省略对应字段（页面显示缺失，不把未知当 0）；近 14 天监控经 `MetricBatch` 上报并由控制台 `MetricBatchHandler` 入库 `metric_1m`（T3-12）。华为云（T3-05）：`project_id` 按凭据 AK 经 IAM 自动解析，EIP 走 VPC 终端节点，OBS `GetBucketStorage` 缺失与 Telescope 未安装的内存/磁盘指标以 `supplements`（`host_collect`/`none`）上报。腾讯云（T3-06）：CPU 使用免组件 `BaseCpuUsage`，内存/磁盘依赖监控组件（`host_collect`），COS 桶对象数/容量/存储类型缺失以 `customer_import` 上报供 T3-09 导入补齐。天翼云（T3-07）：`region` 为资源池 `RegionID`，监控维度键 `uuid`；ZOS 未开通（`RegionNotOrdered`）或桶统计缺失记入 `cloud_errors` 与 `customer_import` 缺失项且不中断其他资源，UVP VMTools 未安装时内存/磁盘指标以 `host_collect` 上报。
