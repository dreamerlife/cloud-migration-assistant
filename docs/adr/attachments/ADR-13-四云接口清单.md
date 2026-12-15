# ADR-13 附件：四云 D-02 资源与监控接口清单、权限与限流

查询日期：2026-12-15。限流值为各云官方文档标注值；未标注者标注“文档未标注”，并在实现中采用保守 5 QPS（待有权限/资源后实测复核）。所有接口均为只读 GET/POST 查询类。

## 1. 阿里云

| D-02 数据项 | 接口（API / Action） | API 版本 | 所需只读权限（RAM Action） | 限流值（文档） | 文档出处（查询日期 2026-12-15） | 说明 / 实测前提 |
|---|---|---|---|---|---|---|
| 云主机实例 | ECS `DescribeInstances` | `2014-05-26` | `ecs:DescribeInstances` | 1000 次/60 秒（≈16.67 QPS） | [ECS 流控信息](https://help.aliyun.com/zh/ecs/developer-reference/api-ecs-2014-05-26-quota) | `PageNumber/PageSize≤100`；支持 NextToken |
| 云盘 | ECS `DescribeDisks` | `2014-05-26` | `ecs:DescribeDisks` | 1000 次/60 秒 | [ECS 流控信息](https://help.aliyun.com/zh/ecs/developer-reference/api-ecs-2014-05-26-quota) | `PageSize≤100` |
| VPC | VPC `DescribeVpcs` | `2016-04-28` | `vpc:DescribeVpcs` | 360 次/60 秒 | [VPC 流控信息](https://help.aliyun.com/zh/vpc/developer-reference/api-vpc-2016-04-28-quota) | `PageSize≤50` |
| 子网（交换机） | VPC `DescribeVSwitches` | `2016-04-28` | `vpc:DescribeVSwitches` | 360 次/60 秒 | [VPC 流控信息](https://help.aliyun.com/zh/vpc/developer-reference/api-vpc-2016-04-28-quota) | `PageSize≤50` |
| 安全组 | ECS `DescribeSecurityGroups` | `2014-05-26` | `ecs:DescribeSecurityGroups` | 1000 次/60 秒 | [ECS 流控信息](https://help.aliyun.com/zh/ecs/developer-reference/api-ecs-2014-05-26-quota) | 仅清单；规则需 `DescribeSecurityGroupAttribute`（25 次/秒，`ecs:DescribeSecurityGroupAttribute`）另查 |
| 负载均衡 | SLB `DescribeLoadBalancers` | `2014-05-15` | `slb:DescribeLoadBalancers` | 文档未标注（保守 5 QPS） | [DescribeLoadBalancers](https://help.aliyun.com/zh/slb/classic-load-balancer/developer-reference/api-slb-2014-05-15-describeloadbalancers) | 仅经典负载均衡 CLB；ALB/NLB 需另接 API |
| 弹性公网 IP | VPC `DescribeEipAddresses` | `2016-04-28` | `vpc:DescribeEipAddresses` | 流控页未见该接口条目（保守 5 QPS） | [VPC 流控信息](https://help.aliyun.com/zh/vpc/developer-reference/api-vpc-2016-04-28-quota) | `PageSize≤50` |
| 对象存储桶清单 | OSS `ListBuckets`（`GET /`，GetService） | OSS XML API | `oss:ListBuckets` | 文档未标注具体 QPS（受账号总 QPS 上限约束；超限返回 503 `MetaOperationQpsLimitExceeded`，保守 5 QPS） | [ListBuckets](https://help.aliyun.com/zh/oss/developer-reference/listbuckets) | 返回桶名、所属地域、存储类型 |
| 桶对象数/容量/存储类型 | OSS `GetBucketStat`（`GET /?stat`） | OSS XML API | `oss:GetBucketStat` | 文档未标注具体 QPS（保守 5 QPS） | [GetBucketStat](https://help.aliyun.com/zh/oss/developer-reference/getbucketstat) | 逐桶调用；数据非实时，延迟可能超过 1 小时；返回 `ObjectCount`/`Storage` 及 Standard/IA/Archive/ColdArchive 分类型统计 |
| 14 天监控指标 | CMS `DescribeMetricList` | `2019-01-01` | `cms:DescribeMetricList`（自定义策略如校验失败可用系统策略 `AliyunCloudMonitorReadOnlyAccess`） | 50 次/秒 | [云监控流控信息](https://help.aliyun.com/zh/cms/developer-reference/api-cms-2019-01-01-quota) | Namespace `acs_ecs_dashboard`：`cpu_total`、`memory_usedutilization`、`diskusage_utilization`、`networkin_rate`、`networkout_rate`；支持粒度 60/300/900 秒；`memory_usedutilization`、`diskusage_utilization` 需云监控 Agent 上报；NextToken 分页 |

## 2. 华为云

| D-02 数据项 | 接口（API / HTTP） | 版本 | 所需只读权限（IAM Action） | 限流值（文档） | 文档出处（查询日期 2026-12-15） | 说明 / 实测前提 |
|---|---|---|---|---|---|---|
| 云主机实例 | ECS `ListServersDetails`：`GET /v1/{project_id}/cloudservers/detail` | ECS v2 | `ecs:cloudServers:listServersDetails`（企业项目场景另需 `ecs:cloudServers:list`） | 公开文档未公布单接口限流（保守 5 QPS） | [ECS API 参考](https://support.huaweicloud.com/api-ecs/ecs-api-pdf.pdf) | marker/limit 分页；`project_id` 可由 `HUAWEI_PROJECT_ID` 提供或经 IAM 项目接口自动查询 |
| 云盘 | EVS `ListVolumes`：`GET /v2/{project_id}/cloudvolumes/detail` | EVS v2 | `evs:volumes:list` | 公开文档未公布单接口限流（保守 5 QPS） | [查询所有云硬盘详情](https://support.huaweicloud.com/api-evs/evs_04_2005.html) | marker/limit 分页 |
| VPC | VPC `ListVpcs`：`GET /v1/{project_id}/vpcs` | VPC v2 | `vpc:vpcs:list` | 公开文档未公布单接口限流（保守 5 QPS） | [VPC API 参考](https://support.huaweicloud.com/api-vpc/vpc_apiv3_0003.html) | marker/limit，单次最多 2000 |
| 子网 | VPC `ListSubnets`：`GET /v1/{project_id}/subnets` | VPC v2 | `vpc:subnets:list` | 公开文档未公布单接口限流（保守 5 QPS） | [VPC API 参考](https://support.huaweicloud.com/api-vpc/vpc_apiv3_0003.html) | marker/limit |
| 安全组 | VPC `ListSecurityGroups`：`GET /v1/{project_id}/security-groups` | VPC v2 | `vpc:securityGroups:list` | 公开文档未公布单接口限流（保守 5 QPS） | [VPC API 参考](https://support.huaweicloud.com/api-vpc/vpc_apiv3_0003.html) | 返回安全组清单（响应含规则） |
| 负载均衡 | ELB `ListLoadBalancers`：`GET /v3/{project_id}/elb/loadbalancers` | ELB v3 | `elb:loadbalancers:list` | 公开文档未公布单接口限流（保守 5 QPS） | [Querying Load Balancers](https://support.huaweicloud.com/intl/en-us/api-elb/ListLoadBalancers.html) | marker/limit（limit 最大 2000），`page_info.next_marker` 分页 |
| 弹性公网 IP | EIP `ListPublicips`：`GET /v1/{project_id}/publicips`（终端节点 `vpc.<region>.myhuaweicloud.com`） | EIP v2 | `vpc:publicIps:list` | 公开文档未公布单接口限流（保守 5 QPS） | [弹性公网 IP 接口参考](https://support.huaweicloud.com/api-eip/%E5%BC%B9%E6%80%A7%E5%85%AC%E7%BD%91IP%E6%8E%A5%E5%8F%A3%E5%8F%82%E8%80%83-pdf.pdf) | 实测发现 `eip.<region>.myhuaweicloud.com` 不可达，改用 VPC 终端节点后调用成功 |
| 对象存储桶清单 | OBS `ListBuckets`（`GET /`） | OBS v3（SDK） | `obs:bucket:ListAllMyBuckets` | 公开文档未公布单接口限流（保守 5 QPS） | [OBS 权限配置](https://support.huaweicloud.com/perms-cfg-obs/obs_40_0054.html) | 返回桶名、Location、创建时间 |
| 桶对象数/容量/存储类型 | OBS `GetBucketStorageInfo`（`GET /?storageinfo`） | OBS v3（SDK） | `obs:bucket:GetBucketStorage`（注意：`OBS ReadOnlyAccess`/`OBS Buckets Viewer` 默认不含该权限，需自定义策略） | 公开文档未公布单接口限流（保守 5 QPS） | [获取桶存量信息](https://support.huaweicloud.com/api-obs/obs_04_0054.html) | 后台统计有时延；返回对象数、容量及 Standard/Warm/Cold 分类型统计 |
| 14 天监控指标 | CES `ShowMetricData`（`GET /V1.0/{project_id}/metric-data`）；备选 `BatchListMetricData`（`POST /V1.0/{project_id}/batch-query-metric-data`） | CES v1 | `ces:metricData:list` | 500 次/分钟（≈8.33 QPS）；超限返回 `ces.0429` 或 429 | [批量查询监控数据](https://support.huaweicloud.com/api-ces/ces_03_0034.html) | Namespace `SYS.ECS`：`cpu_util`、`mem_util`、`disk_util_inband`、`network_incoming_bytes_rate_inband`、`network_outgoing_bytes_rate_inband`；`dim.0=instance_id,<id>`；`from/to` 毫秒时间戳；Period 支持 60/300/1200/3600 等；`mem_util`/`disk_util_inband` 需安装云监控 Agent（Telescope） |

## 3. 腾讯云

| D-02 数据项 | 接口（API / Action） | 版本 | 所需只读权限（CAM Action） | 限流值（文档） | 文档出处（查询日期 2026-12-15） | 说明 / 实测前提 |
|---|---|---|---|---|---|---|
| 云主机实例 | CVM `DescribeInstances` | `2017-03-12` | `cvm:DescribeInstances` | 40 次/秒 | [DescribeInstances](https://cloud.tencent.com/document/api/213/15728) | Limit≤100 + Offset 分页 |
| 云盘 | CBS `DescribeDisks` | `2017-03-12` | `cbs:DescribeDisks` | 100 次/秒 | [查询云硬盘列表](https://cloud.tencent.com/document/product/362/16315) | Limit≤100 + Offset 分页 |
| VPC | VPC `DescribeVpcs` | `2017-03-12` | `vpc:DescribeVpcs` | 100 次/秒 | [VPC API 概览](https://cloud.tencent.com/document/product/215/15755) | Limit≤100 + Offset；限频维度为 API + 接入地域 + 子账号 |
| 子网 | VPC `DescribeSubnets` | `2017-03-12` | `vpc:DescribeSubnets` | 50 次/秒 | [VPC API 概览](https://cloud.tencent.com/document/product/215/15755) | Limit≤100 + Offset |
| 安全组 | VPC `DescribeSecurityGroups` | `2017-03-12` | `vpc:DescribeSecurityGroups` | 50 次/秒 | [VPC API 概览](https://cloud.tencent.com/document/product/215/15755) | 仅安全组清单；规则需 `DescribeSecurityGroupPolicies` 另查 |
| 负载均衡 | CLB `DescribeLoadBalancers` | `2018-03-17` | `clb:DescribeLoadBalancers` | 20 次/秒 | [CLB API 概览](https://cloud.tencent.com/document/product/214/30667) | Limit≤100 + Offset |
| 弹性公网 IP | VPC `DescribeAddresses` | `2017-03-12` | `vpc:DescribeAddresses` | 20 次/秒 | [VPC API 概览](https://cloud.tencent.com/document/product/215/15755) | Limit≤100 + Offset |
| 对象存储桶清单 | COS `GetService`（`GET /`，XML API） | COS XML API v5 | `cos:GetService` | 文档未标注管理类接口 QPS（保守 5 QPS） | [COS 访问管理](https://cloud.tencent.com/document/product/598/69901) | 返回桶名、地域、创建时间 |
| 桶对象数/容量/存储类型 | **无直接 API** | — | — | — | [COS 常见问题 436/50743](https://cloud.tencent.com/document/faq/436/50743) | 官方 FAQ 明确 COS 无直接获取桶大小的 API（建议经云监控指标或 ListObjects 统计）；V1 缺失项由客户导入补齐 |
| 14 天监控指标 | Monitor `GetMonitorData`；备选 `DescribeBaseMetrics` | `2018-07-24` | `monitor:GetMonitorData`、`monitor:DescribeBaseMetrics` | 50 次/秒 | [监控 API 概览](https://cloud.tencent.com/document/product/248/30343) | Namespace `QCE/CVM`：`BaseCpuUsage`（宿主机采集，无需组件）、`CpuUsage`/`MemUsage`/`CvmDiskUsage`（需安装 CVM 监控组件）、`LanOuttraffic`/`LanIntraffic`（Mbps）；维度 `InstanceId`；单请求最多 50 实例/7200 数据点；指标说明见 [云服务器监控指标](https://cloud.tencent.com/document/product/248/6843) |

## 4. 天翼云

| D-02 数据项 | 接口（API / HTTP） | 版本 / 路径 | 所需只读权限（天翼云 IAM Action） | 限流值（文档） | 文档出处（查询日期 2026-12-15） | 说明 / 实测前提 |
|---|---|---|---|---|---|---|
| 云主机实例 | ECS 查询云主机列表：`POST /v4/ecs/list-instances` | 2022-09-09 / v4 | `ecs:cloudServers:list`、`ecs:*:list`、`ecs:*:get` | 10000 次/60 秒（≈166.67 QPS） | [ECS 查询云主机列表](https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=25&api=8309&data=87&isNormal=1&vid=81) | `pageNo/pageSize`（单可用区 ≤50，多可用区 ≤200）；实现改用官方 EOP 签名轻量客户端（官方 ctecs SDK v1.0.8 重复声明无法编译，v1.0.6 响应映射缺失 VPC/子网/IP 字段） |
| 云盘 | EBS 云硬盘列表查询：`GET /v4/ebs/list-ebs` | v4 | `evs:volumes:list`、`evs:volumes:get` | 公开文档未汇总请求速率（保守 5 QPS） | [EBS 云硬盘列表查询](https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=35&api=7338&data=48&isNormal=1) | 使用官方 `ctebs` SDK；分页 |
| VPC | VPC `GET /v4/vpc/new-list` | v4 | `vpc:vpcs:list`、`vpc:*:list`、`vpc:*:get` | 公开文档未标注请求速率（保守 5 QPS） | [查询 VPC 列表](https://www.ctyun.cn/document/10026755/10040788) | 使用官方 `ctvpc` SDK；pageSize≤50 |
| 子网 | VPC `GET /v4/vpc/new-list-subnet` | v4 | `vpc:subnets:list`、`vpc:*:list`、`vpc:*:get` | 公开文档未标注请求速率（保守 5 QPS） | [查询子网](https://www.ctyun.cn/document/10026755/10040797) | 使用官方 `ctvpc` SDK；pageSize≤50 |
| 安全组 | VPC `GET /v4/vpc/new-query-security-groups` | v4 | `vpc:securityGroups:list`、`vpc:*:list`、`vpc:*:get` | 公开文档未标注请求速率（保守 5 QPS） | [安全组查询](https://www.ctyun.cn/document/10026755/10040907) | 使用官方 `ctvpc` SDK；返回安全组清单 |
| 负载均衡 | ELB 查看负载均衡实例列表：`GET /v4/elb/list-loadbalancer` | 2022-09-09 / v4 | `elb:*:list`、`elb:*:get` | 公开文档未标注请求速率（保守 5 QPS） | [查看负载均衡实例列表](https://www.ctyun.cn/document/10026756/10042251) | EOP 签名轻量客户端；终端节点 `ctelb-global.ctapi.ctyun.cn` |
| 弹性公网 IP | EIP 查询指定地域已创建的弹性 IP：`POST /v4/eip/list` | v4 | `vpc:publicIps:list`、`vpc:publicIps:get` | 文档未标注该接口速率（新版 `/v4/eip/new-list` 文档标注 300 次/60 秒；本实现保守 5 QPS） | [查询指定地域已创建的弹性 IP](https://www.ctyun.cn/document/10026753/10040758) | EOP 签名轻量客户端；`pageSize≤50`；终端节点 `ctvpc-global.ctapi.ctyun.cn` |
| 对象存储桶清单 | ZOS OpenAPI `GET /v4/oss/list-buckets` | 2022-10-27 / v4 | `zos:*:List`、`zos:*:Get`（资源 `ctrn:zos:::<BucketName>`） | 100 次/60 秒（≈1.67 QPS） | [ZOS 查询所有桶](https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=9&api=6247&data=105&vid=99) | EOP 签名轻量客户端；返回桶名、地域、存储类型（STANDARD/STANDARD_IA/GLACIER）；实测长沙42 返回 `oss.order.RegionNotOrdered`（未在该资源池开通对象存储服务） |
| 桶对象数/容量 | OpenAPI 概览列出 `putObjectNum`、`getBucketStatistics`，公开文档未确认请求路径 | 2022-10-27 | `zos:*:Get`/`zos:*:List`（待确认） | 未确认 | [ZOS OpenAPI 概览](https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=9&vid=99) | V1 缺失项由客户导入补齐；OOS 经典版 S3 `HEAD /{bucket}` 或 `X-RGW-Object-Count`/`X-RGW-Bytes-Used` 作后续备选核实 |
| 14 天监控指标 | 云监控 历史监控数据查询 v4.2：`POST /v4.2/monitor/query-history-metric-data` | 2022-09-09 / v4.2 | `cm:monitor:query`、`cm:*:list`、`cm:*:get` | 2000 次/60 秒（≈33.33 QPS） | [历史监控数据查询 v4.2](https://eop.ctyun.cn/ebp/ctapiDocument/search?sid=22&api=14173&data=90&isNormal=1&vid=84) | `service=ecs`、`dimension=ecs`；维度键 `uuid`（实测 `/v4/monitor/query-items` 确认）；指标 `cpu_util`、`mem_util`、`disk_util`、`net_in_bytes_rate`、`net_out_bytes_rate`；`mem_util`/`disk_util` 需 UVP VMTools/监控 Agent；单次 itemNameList≤10、设备≤10；`period≥60` |

## 5. 说明

- 限流口径：实现使用令牌桶按接口控制；未在文档标注速率的接口使用保守 5 QPS（Burst=1），待有真实资源/权限后按响应头与错误码复核。
- 权限策略 JSON 样例位于 `docs/delivery/permissions/`：`aliyun-ram-readonly.json`、`huawei-iam-readonly.json`、`tencent-cam-readonly.json`、`ctyun-iam-readonly.json`。
- 实时性/前提：监控指标中内存与磁盘指标在四家云均依赖云主机内监控 Agent/VMTools；未安装时由主机内采集（D-01 无代理 / D-03 Agent）补齐。
