# ADR-11 验证记录（T0-08）

日期：2026-12-15　环境：macOS 14.6.1 arm64、Docker Desktop 27.3.1（Linux 容器，VM 内存 7.9 GB）、JDK 21.0.13.1、Maven 3.9.8、主机 16 GB 内存 / 8 核

## 1. 验证环境

复现脚本与配置在 `db-sync/scripts/`（`t0-08-longrun.sh`、`docker-compose.yml`）。拓扑（全部在 Docker Desktop 内，端口映射到本机回环）：

```
MySQL 8.0 源 (13306) ──Debezium MySqlConnector──► db-sync(JVM) ──HikariCP──► MySQL 8.0 目标 (13307)
PostgreSQL 14 源 (15432) ──Debezium PostgresConnector──► db-sync(JVM) ──HikariCP──► PostgreSQL 14 目标 (15433)
```

- MySQL 源端启动参数：`--server-id=1 --log-bin=mysql-bin --binlog-format=ROW --binlog-row-image=FULL --binlog-expire-logs-seconds=259200 --local-infile=1`（与 PRD 3.9.1 前置条件一致）；目标端仅 `--local-infile=1`。源/目标账号使用 root（验证环境；生产按 PRD 3.9.1 最小权限账号）。
- PostgreSQL 源/目标启动参数：`wal_level=logical`、`max_replication_slots=10`、`max_wal_senders=10`、`max_connections=100`、`shared_buffers=256MB`、`max_wal_size=2GB`；使用超级用户 `postgres`。
- 测试表（两引擎同构）：

```sql
-- MySQL
CREATE TABLE orders (
  id BIGINT NOT NULL, customer_id INT NOT NULL, status INT NOT NULL,
  amount DECIMAL(12,2) NOT NULL, note VARCHAR(64) NOT NULL,
  src_ts_ms BIGINT NOT NULL, updated_at TIMESTAMP(3) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
-- PostgreSQL
CREATE TABLE orders (
  id BIGINT PRIMARY KEY, customer_id INTEGER NOT NULL, status INTEGER NOT NULL,
  amount NUMERIC(12,2) NOT NULL, note VARCHAR(64) NOT NULL,
  src_ts_ms BIGINT NOT NULL, updated_at TIMESTAMP(3) NOT NULL
);
```

- 任务规格：`snapshotMode=no_data`、`batchSize=500`、`commitIntervalMs=200`、`targetPoolSize=8`、`offsetFlushIntervalMs=1000`、`ddlPolicy=ignore`；MySQL `topicPrefix=cma_t008_mysql`、`serverId=184054`；PostgreSQL `slotName=cma_t008_pg`、`publicationName=cma_t008_pg_pub`、`topicPrefix=cma_t008_pg`。状态端口 MySQL 18081、PostgreSQL 18082。
- JVM：db-sync `-Xmx512m`、写入生成器 `-Xmx384m`、校验器 `-Xmx512m`、种子生成 `-Xmx512m` / 加载 `-Xmx256m`。

## 2. 种子数据与持续写入

- 种子 CSV 由 `DataGenerator generate` 确定性生成（25 秒，约 700 MB）：`id` 1..10000000、`customer_id=id%10000`、`status=id%7`、`amount=(id%100000).(id%100 padded 2)`、`note=seed-<id>`、`src_ts_ms=1765756800000+id`、`updated_at=2026-12-15 00:00:00.000`。
- 并行加载到 4 个库（`LOAD DATA LOCAL INFILE` / `CopyManager.copyIn`），加载耗时 155 秒；加载后清理 MySQL 源端 binlog（`RESET MASTER`）并 `CHECKPOINT`；确认两目标表行数均为 10000000。
- db-sync 启动并出现 `Starting streaming` 后，分别向两源库插入 1 行探针（`id=11000000`，`note=probe`），等待 `/status` 的 `processedEvents ≥ 1`，确认流式复制与目标写入就绪后再启动写入生成器。
- 写入生成器：两引擎各自单连接按绝对时间表稳定 100 TPS（10 ms/op），每个操作一个事务并提交，`src_ts_ms` 取执行前 `System.currentTimeMillis()`，`updated_at=CURRENT_TIMESTAMP(3)`；操作比例 20% insert（`id` 从 10000001 递增）、50% update（随机存活 id）、30% delete（随机存活 id，用 BitSet 跟踪存活集），固定随机种子 42，持续 3600 秒。实际结果见下表（`db-sync/results/t0-08-longrun-*-writer.json` 含逐秒操作数）。
- 延迟定义：源端提交时间 = insert/update 行内 `src_ts_ms`；delete 使用 Debezium 事件 `source.ts_ms`（MySQL 行事件时间戳为秒级精度，可能引入 <1 s 量化误差）；目标端可见时间 = 目标事务 `commit()` 返回后的 `System.currentTimeMillis()`；延迟 = 可见时间 − 源端时间，按 1 ms 分桶统计 P50/P95/P99，`metricsFile` 在退出时落盘并在重启后合并。时钟为同一主机同一时钟源。

## 3. 1 小时长跑结果

命令：`SKIP_BUILD=1 bash db-sync/scripts/t0-08-longrun.sh`（脚本默认参数；结果汇总 `db-sync/results/t0-08-longrun-summary.json`）。长跑开始 2026-12-15 15:12:54，结束 2026-12-15 16:17:12，总墙钟耗时 64.3 分钟（含种子加载 155 秒、1 小时写入、重启与校验）。

| 引擎 | 写入变更数 | 实际 TPS | 行数（源 / 目标） | 校验差异（差异桶） | 延迟 P50 (ms) | 延迟 P95 (ms) | 延迟 P99 (ms) | 门禁 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| MySQL 8.0 → MySQL 8.0 | 360,001 | 100.00 | 9,963,365 / 9,963,365 | 0 | 187 | 985 | 1150 | 通过 |
| PostgreSQL 14 → PostgreSQL 14 | 360,001 | 100.00 | 9,963,365 / 9,963,365 | 0 | 230 | 383 | 471 | 通过 |

补充数据（来自 `db-sync/results/t0-08-longrun-*.json`）：

- **MySQL 写入**：360,001 条（insert 71,779 / update 179,807 / delete 108,415），实际 100.00 op/s，目标 TPS 100；`behindCount=31783`（约 8.8% 的操作因单事务+网络耗时略超 10 ms 时间片而落后，由绝对时间表立即补发，平均 TPS 达标）；最终源/目标行数 9,963,365（初始 10000000 + 探针 1 + 插入 71,779 − 删除 108,415）。
- **PostgreSQL 写入**：360,001 条（insert 71,779 / update 179,807 / delete 108,415），实际 100.00 op/s，`behindCount=17175`（约 4.8%，同上）；最终行数 9,963,365。
- **重启**：在写入开始后约 1800 秒发送 SIGTERM 优雅停止两路 db-sync（停止耗时包含在重启总耗时内），停机 2 秒后以相同规格/偏移量文件重启；重启总耗时 5484 ms（含 JVM 启动、Debezium 恢复流式、等待首批事件处理）。停止后两偏移量文件均存在且非空；第二个进程从偏移量续传，处理的变更数小于总写入量（未从头重放）。两引擎延迟统计 `count` 均为 **360,002** = 360,001 条写入 + 1 条探针（与预期处理事件数完全一致，重启未产生重复投递；`db-sync/results/t0-08-longrun-*-latency.json` 为跨重启合并后的分布），重启期间单条最大延迟为 MySQL 6029 ms / PostgreSQL 4671 ms，仅影响重启窗口内约 0.15% 的事件（P95/P99 仍远低于 5 秒）。`db-sync/results/t0-08-longrun-*-status-final.json` 保存了重启后进程的累计状态。
- **校验**：`ChecksumVerifier` 以 64 桶对源/目标全表流式扫描（行数 + 列清单 + 每桶 96 位摘要）：MySQL 匹配 true、差异桶 0、行数 9,963,365；PostgreSQL 匹配 true、差异桶 0、行数 9,963,365。
- **门禁**：校验差异为 0 且延迟 P95 ≤ 5000 ms，结论**通过**。

## 4. CI 缩短版集成测试

`cd db-sync && mvn -B clean package` 默认执行 Testcontainers 集成用例（需要 Docker）：

| 用例 | 容器镜像 | 流程 | 结果 | 耗时 |
|---|---|---|---|---|
| `MysqlIncrementalSyncTest` | `mysql:8.0` ×2 | 建表 → 10 万行种子 → 进程内写入器探针（upsert/delete 幂等、类型绑定）→ 启动 db-sync → 探针流式确认 → 100 TPS 混合写入 14 秒 → 约 4 秒时 SIGTERM 重启 → 行数+64 桶哈希差异 0 → 篡改一行校验器报差异 | 通过 | 约 33.9 s |
| `PostgresIncrementalSyncTest` | `postgres:14` ×2（`wal_level=logical`） | 同上 | 通过 | 约 21.6 s |

单元/集成测试合计 54 个，全部通过；JaCoCo 覆盖率：

| 范围 | 指令覆盖率 | 要求 |
|---|---|---|
| `com.cma.dbsync.core`（领域/核心逻辑） | 93.2% | ≥ 80% |
| 总体（bundle） | 80.3% | ≥ 60% |
| `com.cma.dbsync.engine` | 85.9% | ≥ 60% |
| `com.cma.dbsync.spec` | 88.4% | ≥ 60% |
| `com.cma.dbsync.status` | 92.4% | ≥ 60% |
| `com.cma.dbsync.tools` | 72.4% | ≥ 60% |
| `com.cma.dbsync.verify` | 69.3% | ≥ 60% |

覆盖率门禁已绑定到 `db-sync/pom.xml` 的 `test` 阶段（JaCoCo check：core ≥ 80%，bundle ≥ 60%），`mvn -B -f db-sync/pom.xml package` 在 CI `build-db-sync` 中执行；1 小时长跑仅通过 `db-sync/scripts/t0-08-longrun.sh` 运行，不在默认测试中。

## 5. Debezium 升级与 Trivy 验证

- 评估时 Maven Central 上 Debezium `<latest>` 为 `3.8.0.CR1`（预发布），最新稳定 `Final` 为 `3.7.1.Final`；升级到 `3.7.1.Final`，集成测试与长跑全部通过。
- 升级前后依赖覆盖对比：移除 Kafka 3.9.2、Guava、protobuf、org.lz4、jose4j、plexus-utils 等覆盖；保留并更新 Jackson 2.21.7、lz4-java 1.11.4、snappy-java 1.1.10.9、Jetty BOM 12.0.36（修复版本依据 Trivy 数据库及 Maven Central 已发布版本）。
- `.trivyignore` 删除 Jetty 9.4 的 `CVE-2026-2332` 与 `CVE-2026-10050` 两条豁免并更新注释；保留 Spring 6.2.x 3 条与 MCP SDK 1 条。
- 扫描命令：`trivy v0.70.0 fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --skip-dirs web/node_modules .`，退出码 0；`db-sync/pom.xml` 0 漏洞；对构建产物 `db-sync/target/db-sync-1.0.0-SNAPSHOT.jar` 扫描结果 0 漏洞。

## 6. 复现命令

```bash
# 构建与默认测试（单元 + 缩短版集成，需 Docker）
cd db-sync && mvn -B clean package

# 1 小时长跑（独立脚本，不进 CI；默认 1000 万行、100 TPS、3600 秒、1800 秒时重启）
SKIP_BUILD=1 bash db-sync/scripts/t0-08-longrun.sh
# 快速冒烟（小数据、短时长）
SEED_ROWS=20000 DURATION_SECONDS=30 RESTART_AT_SECONDS=10 TPS=50 \
  WORKDIR=/tmp/cma-t008-dry RESULTS_DIR=/tmp/cma-t008-dry-results \
  SKIP_BUILD=1 bash db-sync/scripts/t0-08-longrun.sh
```

长跑脚本的日志与偏移量/状态文件位于 `$WORKDIR`（默认 `/tmp/cma-t008-longrun`，`*.log` 不入库），汇总与原始 JSON 结果复制到 `db-sync/results/`；容器默认在脚本结束时清理（`KEEP_CONTAINERS=1` 可保留排查）。

## 7. 限制与说明

- 本验证针对同构 DML 增量（insert/update/delete/read）；DDL 与 TRUNCATE 默认忽略并计数（`ddlPolicy=ignore`），`ddlPolicy=fail` 可快速失败；DDL 同步与割接策略属于 T8-04/T8-02 范围。
- 增量起点为 `snapshotMode=no_data`，全量迁移（DataX）不在 T0-08 范围内；验证中用相同的种子数据灌入源/目标模拟全量完成状态。
- 延迟为单机 Docker 回环网络 + 本地时钟测量，未覆盖跨地域/公网网络条件；delete 的源端时间为 Debezium `source.ts_ms`（MySQL binlog 行事件秒级时间戳），与 insert/update 的表字段毫秒时间戳相比精度较粗，但整体 P95 远低于 5 秒门禁。
- 验证表单列主键、7 列常见数据类型（BIGINT/INT/DECIMAL/VARCHAR/TIMESTAMP）；复合主键、标识符校验、类型转换与 DDL 分类由单元测试覆盖；生产表结构类型需在 T8-04 扩展并测试（如 JSON、BLOB、枚举等）。
- 首次在 Docker Desktop 默认磁盘空间不足的环境中运行长跑时，4 个库并行灌入 1000 万行会遇到 `No space left on device`；清理 Docker 构建缓存（`docker builder prune -af`，释放约 16 GB）后复跑成功；脚本运行约需 15–20 GB Docker 可用磁盘。
