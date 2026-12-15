# ADR-11：数据库增量同步采用 Debezium 嵌入式引擎 + 目标库按主键幂等写入

| 项 | 内容 |
|---|---|
| 状态 | 已采纳（门禁通过） |
| 日期 | 2026-12-15 |
| 关联任务 | T0-08（后续：T8-03、T8-04、T8-06） |

## 背景

PRD 3.9（DB-03）要求 MySQL、PostgreSQL 同构迁移先全量、再持续同步增量，并显示增量延迟（秒）；PRD 3.9.1 规定增量对象必须有主键或非空唯一键，无主键表只做全量。迭代 8 的验收目标是 MySQL 8.0、PostgreSQL 14 完成结构、全量、增量迁移后校验差异为 0。ADR-06 已选定使用 Debezium 作为数据库增量组件；T0-08 作为迭代 0 的技术门禁，需要验证 `db-sync/` 基于 Debezium 嵌入式引擎（不依赖 Kafka 集群）的可行性：MySQL→MySQL、PostgreSQL→PostgreSQL 增量同步、按主键幂等写入、偏移量持久化、状态与延迟上报、数据校验，并满足“1000 万行源表持续写入 1 小时，校验差异 0，延迟 P95 ≤ 5 秒”。未通过时需改用 Debezium + Kafka Connect（迭代 8 增加 5 人天）。

## 决策

- **引擎与版本**：采用 **Debezium 3.7.1.Final Embedded Engine**（截至 2026-12-15 Maven Central 最新稳定版；3.8 线仅有 Alpha/Beta/CR）与 `debezium-connector-mysql`、`debezium-connector-postgres`，运行在 JDK 21。使用 `DebeziumEngine.create(Json.class)` + `ChangeConsumer`（单消费者顺序处理，保证按源端事务顺序应用），无需 Kafka/Connect 集群。JSON 转换关闭 schema 包装（`key/value.converter.schemas.enable=false`），`decimal.handling.mode=string`、`time.precision.mode=connect`，使事件可稳定地按目标列元数据绑定到 JDBC 参数。
- **增量起点**：全量迁移由 DataX 在迭代 8 完成（T8-03）；`db-sync` 默认 `snapshotMode=no_data`（仅捕获 schema/位点、不复制数据），启动后从当前 MySQL binlog 位点 / PostgreSQL LSN 开始增量。验证脚本先以 `LOAD DATA LOCAL INFILE` / `COPY` 将相同的 1000 万行灌入源与目标，模拟全量迁移完成后的割接前状态。
- **按主键幂等写入**：目标端使用 **HikariCP**（`targetPoolSize` 默认 8）和 JDBC 事务，按事件到达（事务）顺序应用；批量提交由 `batchSize`（默认 500，映射 Debezium `max.batch.size` 并由应用层 `BatchPolicy` 二次分块）与 `commitIntervalMs`（默认 200 ms，映射 Debezium `poll.interval.ms` 并在应用层按已耗时判断）控制。同一批内连续相同 SQL 的变更通过 `addBatch/executeBatch` 执行，但保持语句执行顺序（不同 SQL 切换时先执行前一组），整批在同一事务提交。幂等 SQL：
  - MySQL：`INSERT INTO ... VALUES (...) ON DUPLICATE KEY UPDATE 非主键列=VALUES(列)`（仅主键表 `主键=VALUES(主键)`）；删除 `DELETE FROM ... WHERE pk1=? AND pk2=?`；
  - PostgreSQL：`INSERT INTO ... VALUES (...) ON CONFLICT (pk) DO UPDATE SET 列=EXCLUDED.列`（仅主键表 `DO NOTHING`）；删除 `DELETE FROM ... WHERE pk1=? AND pk2=?`；
  - 支持单列与复合主键、源/目标表名映射；表名与列名严格校验标识符；目标列类型通过 JDBC `DatabaseMetaData` 读取后做类型化绑定（整数/长整型/布尔/Decimal/字符串/日期时间/二进制，PostgreSQL `timestamp` 绑定 `LocalDateTime`、`timestamptz` 绑定 `OffsetDateTime`，MySQL 绑定 `Timestamp`）。连接会话统一 UTC（MySQL `connectionTimeZone=UTC`；PostgreSQL `SET TIME ZONE 'UTC'`）。
  - 瞬时 SQL 错误（SQLState `40xxx`/`08xxx`、MySQL 1213/1205）回滚后重试最多 3 次；持久错误使任务失败退出。
- **偏移量与一致性**：使用 Debezium `FileOffsetBackingStore` 将偏移量持久化到 `offsetFile`（MySQL schema history 持久化到 `schemaHistoryFile`），`OffsetCommitPolicy.always()`，`offsetFlushIntervalMs` 默认 1000 ms；**目标事务提交成功后**才 `markProcessed` / `markBatchFinished` 提交偏移量。语义为**至少一次投递 + 主键幂等写入 → 最终一致**：进程在目标提交后、偏移量落盘前崩溃会重放该批，`upsert/delete` 幂等保证结果无差异；优雅停止（SIGTERM）会提交并刷盘，实测重启后不丢不重。PostgreSQL 使用持久化 logical slot（`slot.drop.on.stop=false`）与自动创建 publication（`publication.autocreate.mode=filtered`），MySQL 使用唯一 `serverId`。
- **状态与延迟上报**：通过 `status-port`（默认 `127.0.0.1:18080`）暴露 HTTP：`GET /health` 返回 `{"status":"UP"}`，`GET /status` 返回 JSON，包含 `lagSeconds`（当前时间 − 最近处理变更源端时间，秒）、`processedEvents`、`committedBatches`、`eventsByOp`、`ignoredDdlEvents/ignoredTruncateEvents`、`connectorStarted/streamingStarted`、延迟统计（`count/minMs/maxMs/meanMs/p50Ms/p95Ms/p99Ms`）与 `uptimeSeconds`，供迁移执行节点上报（T8-04）。每表可配置 `timestampColumn`（如写操作携带的毫秒时间戳列）：insert/update 以该列为源端提交时间，delete/read/缺省回退到 Debezium `source.ts_ms`；目标可见时间取目标事务 `commit()` 返回后的时刻。延迟以 1 ms 分桶直方图记录，退出时写入 `metricsFile` 并在重启后合并，支持跨重启累计分位数。
- **DDL/TRUNCATE 策略**：验证范围内**只支持同构 DML**（PRD 3.9 的结构迁移由 T8-02 负责）。配置 `include.schema.changes=true`，使 DDL 事件显式进入消费者以便分类与计数：默认 `ddlPolicy=ignore` 记录 WARN 并递增 `ignoredDdlEvents`/`ignoredTruncateEvents`、推进偏移量；`ddlPolicy=fail` 遇到 DDL/TRUNCATE 立即失败退出。TRUNCATE（op=t 或 DDL）不会传播到目标；结构变更需由任务编排暂停增量、执行结构同步并对齐数据后恢复。无主键表不进入增量任务（PRD 3.9.1）。
- **数据校验**：内置 `ChecksumVerifier`（`com.cma.dbsync.verify`）：流式读取源/目标表，按主键规范串的 CRC32C 分桶（默认 64 桶），逐桶统计行数并异或累计行内容的 FNV-1a 64 位与 CRC32C 32 位（96 位摘要），同时核对总行数与列清单；输出 JSON（`matched`、`sourceRows`、`targetRows`、`mismatchedBuckets`、`diff`、`mismatches`），差异为 0 退出码 0。可用于长跑结束校验与 CI 缩短版。
- **推荐参数**：`batchSize=500`、`commitIntervalMs=200`、`targetPoolSize=8`、`offsetFlushIntervalMs=1000`、`offsetFile`/`schemaHistoryFile`/`metricsFile` 放在节点持久化数据目录、`statusPort=18080`（绑定回环地址）、`snapshotMode=no_data`、`ddlPolicy=ignore`（任务需要强一致 schema 时用 `fail`）。运行说明见 `docs/ops/db-sync.md`。
- **实现位置**：`db-sync/src/main/java/com/cma/dbsync/`：`spec/`（任务规格/表映射/DDL 策略/URL 解析）、`core/`（事件解析、主键映射、幂等 SQL、类型转换、批量策略、延迟统计、指标）、`engine/`（Debezium 配置、HikariCP、元数据、JDBC 批量写入、消费者）、`status/`（HTTP 状态接口）、`verify/`（校验器与分桶哈希）、`tools/`（数据生成/加载/写入器）、`Main`。长跑脚本 `db-sync/scripts/t0-08-longrun.sh` + `docker-compose.yml`；验证结果在 `db-sync/results/` 与附件。

### 版本升级与漏洞覆盖（T0-08 评估）

将 `debezium.version` 由 `2.7.3.Final` 升级至 `3.7.1.Final`，并重新评估 `db-sync/pom.xml` 的依赖覆盖与 `.trivyignore`：

- **随升级移除的覆盖**：Kafka `3.9.2`（3.7.1 传递 Kafka `4.3.1`）、Guava（不再传递引入）、protobuf、org.lz4、jose4j、plexus-utils（3.7.1 自带版本已无告警）、Jetty `9.4.58`（9.4 线整体不再使用）。
- **仍保留的覆盖（均有 Trivy 检出与修复版本）**：
  - `at.yawk.lz4:lz4-java` 1.11.4：3.7.1 传递 1.10.2 检出 `CVE-2026-106451`（HIGH）；
  - `org.xerial.snappy:snappy-java` 1.1.10.9：传递 1.1.10.7 检出 `CVE-2026-108106`、`CVE-2026-93451`（HIGH）；
  - `org.eclipse.jetty:jetty-bom` 12.0.36：3.7.1 传递 Jetty 12.0.34 检出 `CVE-2026-10050`（HIGH，12.0.36 修复）；`CVE-2026-2332` 不适用于 Jetty 12；升级 Debezium 本身**不能**直接去掉 Jetty 豁免，还必须将 Jetty 12 覆盖到 12.0.36；
  - `com.fasterxml.jackson:jackson-bom` 2.21.7：传递 2.21.2 检出 8 个 HIGH（`CVE-2026-68494`、`CVE-2026-89407`、`CVE-2026-89425`、`CVE-2026-54512`、`CVE-2026-54513`、`CVE-2026-68497`、`CVE-2026-91776`、`CVE-2026-91777`）。
- **`.trivyignore` 变化**：删除 Jetty 9.4 的两条豁免 `CVE-2026-2332`、`CVE-2026-10050`，并更新文件头注释；其余 Spring Framework 6.2.x（3 条）与 MCP SDK（1 条）豁免保留。
- **验证**：`trivy v0.70.0 fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --skip-dirs web/node_modules .` 通过（`db-sync/pom.xml` 0 漏洞）；对构建产物 `db-sync-1.0.0-SNAPSHOT.jar` 扫描 0 漏洞；升级后 MySQL/PostgreSQL 集成测试与长跑全部通过。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| Debezium 3.7.1 嵌入式引擎 + 直连 JDBC 幂等写入（采纳） | 无 Kafka 集群，部署轻量；单进程即完成 CDC 与写入；事务顺序与偏移量可控；本次 1 小时长跑与校验通过 | 需要自行实现写入端、批处理、偏移量（文件）、延迟指标与运维；单任务表级扩展需多进程/多实例；DDL 未自动传播 |
| Debezium + Kafka Connect（门禁未通过时的备选） | 使用成熟的 Kafka Connect JDBC Sink 等生态；水平扩展与缓冲能力强；运维组件成熟 | 需要部署与运维 Kafka/Connect 集群，节点侧资源与复杂度显著增加；迭代 8 需增加约 5 人天；本机验证环境也更重 |
| 应用层时间戳/触发器轮询 | 实现简单，无需 binlog/WAL 权限 | 无法准确捕获删除、无法保证事务顺序与低延迟；对源库侵入大 |
| 自研 binlog / logical decoding 解析 | 完全可控 | 协议、类型与 DDL 解析复杂度高，长期维护成本大，Debezium 已覆盖 |

## 验证数据

验证日期 2026-12-15，本机 macOS 14 arm64、Docker Desktop 27.3.1、JDK 21.0.13.1、Maven 3.9.8。完整记录与复现步骤见 [ADR-11 验证附件](attachments/ADR-11-verification.md)；原始汇总与每引擎结果在 `db-sync/results/`，日志留在本地工作目录（`*.log` 不入库）。

### 1. 1 小时长跑（完成标准）：通过

环境：`db-sync/scripts/docker-compose.yml` 启动 MySQL 8.0 ×2（源/目标）与 PostgreSQL 14 ×2（源/目标）；种子数据 1000 万行/库，源与目标分别灌入相同数据；两个引擎各以 100 TPS 持续混合写入（20% insert / 50% update / 30% delete）3600 秒，中途在 1800 秒时优雅重启 db-sync 一次（模拟停机 2 秒）；结束后全表校验行数 + 64 桶按主键分段哈希。

| 引擎 | 写入变更数 | 实际 TPS | 行数（源 / 目标） | 校验差异（差异桶） | 延迟 P50 (ms) | 延迟 P95 (ms) | 延迟 P99 (ms) | 门禁 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| MySQL 8.0 → MySQL 8.0 | 360,001 | 100.00 | 9,963,365 / 9,963,365 | 0 | 187 | 985 | 1150 | 通过 |
| PostgreSQL 14 → PostgreSQL 14 | 360,001 | 100.00 | 9,963,365 / 9,963,365 | 0 | 230 | 383 | 471 | 通过 |

- **MySQL 8.0 → MySQL 8.0**：写入 360,001 条变更（实际 100.00 op/s），源/目标行数 9,963,365，差异 **0**；延迟 P50/P95/P99 = **187 / 985 / 1150 ms**（最小 15、最大 6029、均值 300.3）。
- **PostgreSQL 14 → PostgreSQL 14**：写入 360,001 条变更（实际 100.00 op/s），源/目标行数 9,963,365，差异 **0**；延迟 P50/P95/P99 = **230 / 383 / 471 ms**（最小 12、最大 4671、均值 235.7）。
- **重启影响**：重启过程（SIGTERM 优雅停止 + 停机 + 重启恢复流式）耗时 5484 ms；偏移量文件在重启前已落盘，重启后从偏移量续传（第二个进程仅处理剩余变更，未从头重放），最终校验差异 0。重启期间的秒级延迟毛刺被记录在分布中，不影响 P95 达标。
- **门禁判定**：两引擎校验差异均为 0，P95 均 ≤ 5000 ms，**通过**；无需改用 Debezium + Kafka Connect 备选方案。

### 2. CI 缩短版集成测试（`mvn package` 默认执行）：通过

Testcontainers 启动 `mysql:8.0`（源/目标）与 `postgres:14`（源/目标，`wal_level=logical`）；每引擎 10 万行种子 → 启动 db-sync → 探针确认流式就绪 → 100 TPS 混合写入 14 秒 → 中途约 4 秒时 SIGTERM 重启 db-sync（停机约 1.5 秒）→ 校验差异 0（并注入一行篡改验证校验器能报出差异）→ 进程内写入器探针验证 upsert/delete 幂等与类型绑定。两引擎用例均通过（MySQL 约 34 秒、PostgreSQL 约 22 秒）。覆盖：删除/更新/插入混合、偏移量跨重启、状态接口、延迟统计持久化合并、校验哈希不匹配检测。

### 3. 单元测试与覆盖率

`cd db-sync && mvn -B clean package`：54 个测试全部通过；JaCoCo 指令覆盖率：`com.cma.dbsync.core` **93.2%**（阈值 ≥80%），总体 **80.3%**（阈值 ≥60%），各包 `engine` 85.9%、`spec` 88.4%、`status` 92.4%、`tools` 72.4%、`verify` 69.3%。单元测试覆盖任务规格解析、主键映射与幂等 SQL、事件到 upsert/delete 转换、偏移量文件读写、延迟 P50/P95/P99 与合并、批量/提交策略、DDL 策略、校验分桶哈希、状态接口。

### 4. 版本与扫描

Debezium 3.7.1.Final 升级及依赖覆盖/豁免调整见上文“版本升级与漏洞覆盖”及附件；本地 Trivy v0.70.0 全仓扫描（HIGH/CRITICAL、忽略未修复）退出码 0，无新增漏洞。

## 影响

- **T8-04（db-sync 生产化）**：在本次实现基础上接入迁移执行节点的任务规格下发、凭据注入与进程管理、状态接口 `/status` 上报控制台（增量延迟、事件计数、错误）、多任务目录隔离（偏移量/状态文件位于节点持久化数据目录）、日志与告警；结合业务需要评估多表大并发时的多实例/按表拆分以及 DDL 策略（当前默认忽略，T8-04 需明确是否支持 DDL/TRUNCATE 同步或与割接流程配合）。
- **T8-03（全量迁移）**：增量以 `snapshotMode=no_data` 从当前位点开始，要求全量迁移与增量启动的位点衔接由任务编排保证（先停写或使用一致性位点对齐）；无主键表只做全量（PRD 3.9.1）。
- **T8-06（数据校验）**：可复用 `ChecksumVerifier` 的主键分桶行数+哈希校验与 JSON 差异输出；大数据量下可并行按桶范围校验。
- **T8-08（数据库迁移验收）**：本次门禁通过，不触发 Debezium + Kafka Connect 备选方案，迭代 8 不增加 5 人天；`db-sync` 产物仍由 CI `build-db-sync` 构建并打入迁移节点镜像。
- **依赖安全**：`db-sync/pom.xml` 精简为仅保留 4 组必要覆盖（Jackson、lz4-java、snappy-java、Jetty 12）；`.trivyignore` 删除 Jetty 两条豁免，后续升级 Debezium 时复核这 4 组覆盖是否可移除。
- **运维文档**：新增 `docs/ops/db-sync.md`（运行方式、任务规格字段、状态接口、偏移量/重启语义、校验与长跑脚本）。
