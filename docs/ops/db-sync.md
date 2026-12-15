# db-sync（数据库增量同步）运维说明

> 技术验证结论见 [ADR-11](../adr/ADR-11-数据库增量同步方案.md)；T0-08 只实现同构 DML 增量同步，生产化集成见 T8-04。

## 1. 运行方式

`db-sync` 是独立的 Java 21 可执行 jar（构建：`mvn -B -f db-sync/pom.xml package`，CI 任务 `build-db-sync`），由迁移执行节点以子进程方式启动：

```bash
java -Xmx512m -jar db-sync-1.0.0-SNAPSHOT.jar --spec /path/task.json
# 或直接命令行参数（与 --spec 同时使用时命令行覆盖 JSON）
java -jar db-sync-1.0.0-SNAPSHOT.jar \
  --source-type mysql --source-jdbc jdbc:mysql://src:3306/db --source-user sync --source-password ... \
  --target-type mysql --target-jdbc jdbc:mysql://dst:3306/db --target-user sync --target-password ... \
  --tables orders:orders:id+tenant_id:src_ts_ms --offset-file /var/lib/cma/dbsync/task-1/offsets.dat \
  --status-port 18080 --batch-size 500 --commit-interval-ms 200 --target-pool-size 8
```

同一任务只支持同构数据库（MySQL→MySQL 或 PostgreSQL→PostgreSQL），且表必须有主键（无主键表按 PRD 3.9.1 只做全量迁移）。

启动前需先完成全量迁移（迭代 8 由 DataX 执行），本进程默认 `snapshotMode=no_data` 仅从当前 binlog/WAL 位点开始增量同步；首次启动会创建 PostgreSQL publication/replication slot（`slotName`、`publicationName`）或 MySQL schema history 文件。进程收到 SIGTERM/SIGINT 时优雅关闭：停止 Debezium、把最后批次的偏移量刷盘、保存延迟统计并关闭连接池。

## 2. 任务规格（JSON）

```json
{
  "source": {
    "type": "postgresql",
    "jdbcUrl": "jdbc:postgresql://127.0.0.1:5432/app",
    "user": "sync",
    "password": "***",
    "database": "app",
    "schema": "public"
  },
  "target": {
    "type": "postgresql",
    "jdbcUrl": "jdbc:postgresql://127.0.0.1:5433/app",
    "user": "sync",
    "password": "***",
    "database": "app",
    "schema": "public"
  },
  "tables": [
    {"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}
  ],
  "offsetFile": "/var/lib/cma/dbsync/task-1/offsets.dat",
  "schemaHistoryFile": "/var/lib/cma/dbsync/task-1/schema-history.dat",
  "metricsFile": "/var/lib/cma/dbsync/task-1/metrics.json",
  "statusHost": "127.0.0.1",
  "statusPort": 18080,
  "batchSize": 500,
  "commitIntervalMs": 200,
  "targetPoolSize": 8,
  "snapshotMode": "no_data",
  "slotName": "cma_dbsync",
  "publicationName": "cma_dbsync_pub",
  "topicPrefix": "cma",
  "serverId": 184054,
  "ddlPolicy": "ignore",
  "offsetFlushIntervalMs": 1000
}
```

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `source.type` / `target.type` | 必填 | `mysql` 或 `postgresql`，源与目标必须相同 |
| `source.jdbcUrl` / `target.jdbcUrl` | 必填 | JDBC 地址；主机、端口、库名用于 Debezium 连接，密码也可用环境变量由节点注入规格文件 |
| `source.user` / `target.user` | 必填 | 源账号需满足 PRD 3.9.1 权限（MySQL：SELECT/RELOAD/SHOW VIEW/REPLICATION SLAVE/REPLICATION CLIENT；PostgreSQL：REPLICATION 属性 + SELECT，并需建 publication/slot 权限）；目标账号需写入权限 |
| `source.database` / `target.database` | JDBC URL 中的库名 | 库名 |
| `source.schema` / `target.schema` | PostgreSQL `public`；MySQL 取库名 | schema（MySQL 下等价于库名） |
| `tables[].sourceTable` / `targetTable` | `targetTable` 默认同名 | 表名，可用 `schema.table` 指定；目标可不同名 |
| `tables[].primaryKey` | 必填 | 主键列（支持复合主键），用于幂等 upsert/delete |
| `tables[].timestampColumn` | 可选 | 源端毫秒时间戳列（如 `src_ts_ms`），insert/update 的延迟以此列为源端时间；delete 使用 Debezium `source.ts_ms` |
| `offsetFile` | 必填 | Debezium 偏移量文件（FileOffsetBackingStore），**必须放在节点持久化数据目录**，重启后据此续传 |
| `schemaHistoryFile` | `<offsetFile>.history` | MySQL schema history 文件（PostgreSQL 不使用） |
| `metricsFile` | 可选 | 退出时写入延迟分布（含 1 ms 直方图）；重启时自动加载合并，用于跨重启累计 P50/P95/P99 |
| `statusHost` / `statusPort` | `127.0.0.1` / `18080` | 状态接口监听地址与端口（仅本机回环，供迁移执行节点上报） |
| `batchSize` | 500 | 目标端批量提交的最大变更条数（映射 Debezium `max.batch.size`，应用层同时按此分块） |
| `commitIntervalMs` | 200 | 目标端批量提交的最大等待时间（映射 Debezium `poll.interval.ms`，应用层提交策略同样使用） |
| `targetPoolSize` | 8 | 目标库 HikariCP 连接池大小 |
| `snapshotMode` | `no_data` | Debezium 快照模式；增量场景使用 `no_data`（仅 schema/位点，不复制数据） |
| `slotName` / `publicationName` | `cma_dbsync` / `<slotName>_pub` | PostgreSQL logical replication slot 与 publication 名，同一实例多任务需唯一 |
| `topicPrefix` | `cma` | Debezium topic 前缀，同一实例多任务需唯一 |
| `serverId` | 184054 | MySQL Debezium `database.server.id`，同一实例多任务需唯一 |
| `ddlPolicy` | `ignore` | `ignore`：忽略 DDL/TRUNCATE 并计数（验证范围仅同构 DML）；`fail`：遇到 DDL/TRUNCATE 立即失败退出 |
| `offsetFlushIntervalMs` | 1000 | 偏移量文件刷盘间隔；应用设置 `OffsetCommitPolicy.always()`，每个目标事务提交后再提交偏移量 |

命令行等价的表清单格式：`source:target:pk1+pk2[:timestampColumn]`（多个表用逗号分隔，`target` 可留空表示同名，如 `orders::id`）。

## 3. 状态接口

`GET http://<statusHost>:<statusPort>/health` 返回 `{"status":"UP"}`；`GET /status` 返回 JSON：

```json
{
  "status": "RUNNING",
  "lagSeconds": 0.12,
  "lastSourceTsMs": 1797318400123,
  "processedEvents": 12345,
  "committedBatches": 112,
  "eventsByOp": {"insert": 2400, "update": 6200, "delete": 3745, "read": 0, "ddl": 0, "truncate": 0, "tombstone": 0, "unknown": 0},
  "ignoredDdlEvents": 0,
  "ignoredTruncateEvents": 0,
  "connectorStarted": true,
  "streamingStarted": true,
  "latency": {"count": 12345, "minMs": 5, "maxMs": 210, "meanMs": 96.3, "p50Ms": 95, "p95Ms": 180, "p99Ms": 205},
  "uptimeSeconds": 120.0
}
```

`lagSeconds` 为“当前时间 − 最近处理变更的源端时间（秒）”；运行中若长时间无变更则保持缓慢增长，节点侧上报时可结合 `processedEvents` 与任务状态判断。`/status` 仅用于本机监控，不包含密码等凭据。

## 4. 偏移量、重启与一致性

- 偏移量由 Debezium `FileOffsetBackingStore` 写入 `offsetFile`；目标事务提交成功后才 `markProcessed` + `markBatchFinished`，`OffsetCommitPolicy.always()` 立即持久化。
- 采用**至少一次投递 + 主键幂等写入**实现最终一致：若进程在目标提交后、偏移量刷盘前崩溃，重启后重放该批次，`INSERT ... ON DUPLICATE KEY UPDATE` / `ON CONFLICT DO UPDATE` 与 `DELETE WHERE pk` 保证结果一致。
- 优雅重启（SIGTERM）会等待当前批次提交并刷盘偏移量，不丢不重；测试覆盖了中途重启场景。
- 目标表列类型通过 JDBC 元数据读取并按类型绑定；连接会话统一 UTC（MySQL `connectionTimeZone=UTC`，PostgreSQL `SET TIME ZONE 'UTC'`），避免时间戳时区漂移。
- DDL 与 TRUNCATE 不在本期增量验证范围：默认忽略并记录计数；结构变更由结构迁移（T8-02）与割接流程控制（暂停写入 → 变更结构 → 全量/增量重新对齐）。

## 5. 校验工具与长跑脚本

- 校验：`com.cma.dbsync.verify.ChecksumVerifier`，按表行数 + 主键分桶哈希（每桶行数 + FNV-1a 64 位与 CRC32C 32 位异或）比对源/目标，输出 JSON（`matched`、`sourceRows`、`targetRows`、`mismatchedBuckets`、`diff`），差异为 0 时退出码 0。JSON、MySQL 与 PostgreSQL 同构表均可用。
- 缩短版集成测试：`cd db-sync && mvn -B -f db-sync/pom.xml package` 默认运行（Testcontainers 启动 `mysql:8.0` / `postgres:14`，每个引擎 10 万行、稳定 TPS 混合写入、中途重启、校验差异 0），约 1 分钟，CI `build-db-sync` 自动执行。
- 1 小时长跑（不进 CI）：`bash db-sync/scripts/t0-08-longrun.sh`；默认 1000 万行种子、各引擎 100 TPS 混合写入持续 3600 秒、1800 秒时重启一次，使用 `db-sync/scripts/docker-compose.yml` 启动 MySQL 8.0 ×2、PostgreSQL 14 ×2。常用环境变量：`DURATION_SECONDS`、`SEED_ROWS`、`TPS`、`RESTART_AT_SECONDS`、`WORKDIR`（默认 `/tmp/cma-t008-longrun`，日志与状态文件在工作目录，不入库）、`RESULTS_DIR`（默认 `db-sync/results`）。结束后结果 JSON 写入 `db-sync/results/t0-08-longrun-*.json`。

## 6. 安全与资源

- 任务规格文件包含数据库凭据：由迁移执行节点生成到仅本进程可读的临时目录（`chmod 600`）并在任务结束后删除；`db-sync` 不在日志中输出密码。
- 目标连接池默认 8；单任务 JVM 建议 `-Xmx512m`（长跑实测够用）。`batchSize`/`commitIntervalMs` 直接决定峰值写入压力与增量延迟，调大吞吐更高但延迟上升；推荐 500 / 200 ms。
- MySQL 源端需满足 PRD 3.9.1（`log_bin=ON`、`binlog_format=ROW`、`binlog_row_image=FULL`、binlog 保留 ≥3 天）；PostgreSQL 源端需 `wal_level=logical`、`max_replication_slots`/`max_wal_senders` 有空闲。
