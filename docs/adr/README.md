# 架构决策记录（ADR）

> 新决策复制 `template.md` 为 `ADR-NN-<标题>.md`，并在下表登记；同步更新 `ARCHITECTURE.md` 第 11 章。

| 编号 | 决策 | 状态 | 来源 |
|---|---|---|---|
| ADR-01 | 控制台采用模块化单体 | 已采纳 | 架构 V1.2 |
| ADR-02 | 采集节点、迁移执行节点、Agent 使用 Go | 已采纳 | 架构 V1.2 |
| ADR-03 | 性能指标存 PostgreSQL 分区表 | 已采纳 | 架构 V1.2 |
| ADR-04 | 节点主动向控制台建立 gRPC 长连接 | 已采纳 | 架构 V1.2 |
| ADR-05 | 缓存、分布式锁与异步队列统一使用 Redis | 已采纳 | 架构 V1.2 |
| ADR-06 | 数据库增量使用 Debezium 嵌入式引擎 | 已采纳 | 架构 V1.2 |
| ADR-07 | 规则问答与模型问答共用查询工具 | 已采纳 | 架构 V1.2 |
| ADR-08 | 文件存储使用 MinIO（S3 协议） | 已采纳 | 架构 V1.2 |
| ADR-09 | [节点长连接传输方案](ADR-09-节点长连接传输方案.md) | 已采纳 | T0-06 |
| ADR-10 | [Agent 短连接采集方式](ADR-10-Agent短连接采集方式.md) | 已采纳（Docker 矩阵验证；待真实主机复核） | T0-07 |
| ADR-11 | [数据库增量同步采用 Debezium 嵌入式引擎 + 目标库按主键幂等写入](ADR-11-数据库增量同步方案.md) | 已采纳 | T0-08 |
| ADR-12 | [rclone 属性保留补齐方案](ADR-12-rclone属性保留补齐方案.md) | 已采纳 | T0-09 |
| ADR-13 | [四云 API 数据可得性](ADR-13-四云API数据可得性.md) | 已实测 | T0-10 |
| ADR-14 | [CI 平台采用 GitHub Actions](ADR-14-CI平台.md) | 已采纳 | T0-02 |
| ADR-15 | [MinIO 镜像由官方源码自建，发布到项目 GHCR](ADR-15-MinIO镜像.md) | 已采纳 | T0-04 |
| ADR-16 | [OpenAPI 文档由 springdoc 生成，前端类型随 OpenAPI 重新生成](ADR-16-OpenAPI文档与前端类型生成.md) | 已采纳 | T0-05 |
