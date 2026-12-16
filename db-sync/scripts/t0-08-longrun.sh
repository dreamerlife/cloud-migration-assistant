#!/usr/bin/env bash
# T0-08 1 小时长跑验证：MySQL 8.0 -> MySQL 8.0、PostgreSQL 14 -> PostgreSQL 14
# 1) 生成并灌入 SEED_ROWS（默认 1000 万）行；2) 以稳定 TPS 混合 insert/update/delete 持续 DURATION_SECONDS；
# 3) 中途重启 db-sync 一次；4) 结束后校验行数 + 按主键分段哈希差异为 0，并输出延迟 P50/P95/P99。
# 用法：bash db-sync/scripts/t0-08-longrun.sh
# 环境变量：DURATION_SECONDS(3600) SEED_ROWS(10000000) TPS(100) RESTART_AT_SECONDS(1800)
#           WORKDIR(/tmp/cma-t008-longrun) RESULTS_DIR(<repo>/db-sync/results) KEEP_CONTAINERS(0) SKIP_BUILD(0)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
COMPOSE_FILE="$SCRIPT_DIR/docker-compose.yml"
JAR="$REPO_ROOT/db-sync/target/db-sync-1.0.0-SNAPSHOT.jar"

SEED_ROWS="${SEED_ROWS:-10000000}"
DURATION_SECONDS="${DURATION_SECONDS:-3600}"
TPS="${TPS:-100}"
RESTART_AT_SECONDS="${RESTART_AT_SECONDS:-1800}"
RESTART_OUTAGE_SECONDS="${RESTART_OUTAGE_SECONDS:-2}"
BUCKETS="${BUCKETS:-64}"
WORKDIR="${WORKDIR:-/tmp/cma-t008-longrun}"
RESULTS_DIR="${RESULTS_DIR:-$REPO_ROOT/db-sync/results}"
KEEP_CONTAINERS="${KEEP_CONTAINERS:-0}"
SKIP_BUILD="${SKIP_BUILD:-0}"
PROJECT="${COMPOSE_PROJECT_NAME:-cma-t008}"

export MYSQL_SOURCE_PORT="${MYSQL_SOURCE_PORT:-13306}"
export MYSQL_TARGET_PORT="${MYSQL_TARGET_PORT:-13307}"
export PG_SOURCE_PORT="${PG_SOURCE_PORT:-15432}"
export PG_TARGET_PORT="${PG_TARGET_PORT:-15433}"
MYSQL_STATUS_PORT="${MYSQL_STATUS_PORT:-18081}"
PG_STATUS_PORT="${PG_STATUS_PORT:-18082}"

if [ "$RESTART_AT_SECONDS" -ge $((DURATION_SECONDS - 3)) ]; then
  echo "RESTART_AT_SECONDS must be less than DURATION_SECONDS - 3" >&2
  exit 2
fi

COMPOSE=(docker compose -p "$PROJECT" -f "$COMPOSE_FILE")
MYSQL_SOURCE_URL="jdbc:mysql://127.0.0.1:${MYSQL_SOURCE_PORT}/t008?useSSL=false&allowPublicKeyRetrieval=true"
MYSQL_TARGET_URL="jdbc:mysql://127.0.0.1:${MYSQL_TARGET_PORT}/t008?useSSL=false&allowPublicKeyRetrieval=true"
PG_SOURCE_URL="jdbc:postgresql://127.0.0.1:${PG_SOURCE_PORT}/t008"
PG_TARGET_URL="jdbc:postgresql://127.0.0.1:${PG_TARGET_PORT}/t008"
MYSQL_STATUS_URL="http://127.0.0.1:${MYSQL_STATUS_PORT}/status"
PG_STATUS_URL="http://127.0.0.1:${PG_STATUS_PORT}/status"

log() { printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }

cleanup() {
  if [ "${KEEP_CONTAINERS}" = "1" ]; then
    log "KEEP_CONTAINERS=1，保留容器（项目 ${PROJECT}）"
    return
  fi
  log "停止并清理容器..."
  "${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
}
trap cleanup EXIT

mkdir -p "$WORKDIR" "$RESULTS_DIR"
STARTED_AT_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
log "长跑开始：SEED_ROWS=${SEED_ROWS} DURATION_SECONDS=${DURATION_SECONDS} TPS=${TPS} RESTART_AT=${RESTART_AT_SECONDS}s WORKDIR=${WORKDIR}"

if [ "$SKIP_BUILD" != "1" ]; then
  log "构建 db-sync 可执行 jar（跳过测试）..."
  mvn -B -q -f "$REPO_ROOT/db-sync/pom.xml" -DskipTests -Djacoco.skip=true package
fi
if [ ! -f "$JAR" ]; then
  echo "missing jar: $JAR" >&2
  exit 1
fi

log "启动容器（MySQL 8.0 x2、PostgreSQL 14 x2）..."
"${COMPOSE[@]}" up -d --wait --wait-timeout 180

MYSQL_DDL="CREATE TABLE orders (id BIGINT NOT NULL, customer_id INT NOT NULL, status INT NOT NULL, \
amount DECIMAL(12,2) NOT NULL, note VARCHAR(64) NOT NULL, src_ts_ms BIGINT NOT NULL, \
updated_at TIMESTAMP(3) NOT NULL, PRIMARY KEY (id)) ENGINE=InnoDB"
PG_DDL="CREATE TABLE orders (id BIGINT PRIMARY KEY, customer_id INTEGER NOT NULL, status INTEGER NOT NULL, \
amount NUMERIC(12,2) NOT NULL, note VARCHAR(64) NOT NULL, src_ts_ms BIGINT NOT NULL, \
updated_at TIMESTAMP(3) NOT NULL)"
log "建表..."
"${COMPOSE[@]}" exec -T mysql-source mysql -uroot -prootpass t008 -e "$MYSQL_DDL"
"${COMPOSE[@]}" exec -T mysql-target mysql -uroot -prootpass t008 -e "$MYSQL_DDL"
"${COMPOSE[@]}" exec -T postgres-source psql -U postgres -d t008 -v ON_ERROR_STOP=1 -c "$PG_DDL" >/dev/null
"${COMPOSE[@]}" exec -T postgres-target psql -U postgres -d t008 -v ON_ERROR_STOP=1 -c "$PG_DDL" >/dev/null

SEED_CSV="$WORKDIR/seed.csv"
SEED_START="$(date +%s)"
log "生成 ${SEED_ROWS} 行种子 CSV..."
java -Xmx512m -cp "$JAR" com.cma.dbsync.tools.DataGenerator generate \
  --rows "$SEED_ROWS" --csv "$SEED_CSV" --force true > "$WORKDIR/generate.log" 2>&1
log "CSV 生成完成（$(( $(date +%s) - SEED_START )) 秒），并行灌入 4 个库..."

load_db() {
  local name="$1"; shift
  if java -Xmx256m -cp "$JAR" com.cma.dbsync.tools.DataGenerator load "$@" > "$WORKDIR/load-$name.log" 2>&1; then
    echo 0 > "$WORKDIR/load-$name.exit"
  else
    echo $? > "$WORKDIR/load-$name.exit"
  fi
}
rm -f "$WORKDIR"/load-*.exit
SEED_LOAD_START="$(date +%s)"
load_db mysql-source --type mysql --jdbc-url "$MYSQL_SOURCE_URL" --user root --password rootpass --table orders --csv "$SEED_CSV" &
pid_ms=$!
load_db mysql-target --type mysql --jdbc-url "$MYSQL_TARGET_URL" --user root --password rootpass --table orders --csv "$SEED_CSV" &
pid_mt=$!
load_db pg-source --type postgresql --jdbc-url "$PG_SOURCE_URL" --user postgres --password postgrespass --table orders --csv "$SEED_CSV" &
pid_ps=$!
load_db pg-target --type postgresql --jdbc-url "$PG_TARGET_URL" --user postgres --password postgrespass --table orders --csv "$SEED_CSV" &
pid_pt=$!
for pid in "$pid_ms" "$pid_mt" "$pid_ps" "$pid_pt"; do
  wait "$pid" || true
done
for name in mysql-source mysql-target pg-source pg-target; do
  if [ "$(cat "$WORKDIR/load-$name.exit" 2>/dev/null || echo 1)" != "0" ]; then
    log "灌入 $name 失败，日志："
    tail -30 "$WORKDIR/load-$name.log" >&2 || true
    exit 1
  fi
done
log "种子数据灌入完成（$(( $(date +%s) - SEED_LOAD_START )) 秒）"

# 清理 MySQL 源端灌数据产生的 binlog，避免占满磁盘（Debezium 尚未启动）
"${COMPOSE[@]}" exec -T mysql-source mysql -uroot -prootpass -e "RESET MASTER;" >/dev/null 2>&1 || true
"${COMPOSE[@]}" exec -T postgres-source psql -U postgres -d t008 -c "CHECKPOINT;" >/dev/null 2>&1 || true

for db in mysql-target pg-target; do
  if [ "$db" = "mysql-target" ]; then
    cnt="$("${COMPOSE[@]}" exec -T mysql-target mysql -N -B -uroot -prootpass t008 -e "SELECT COUNT(*) FROM orders" | tr -d '\r')"
  else
    cnt="$("${COMPOSE[@]}" exec -T postgres-target psql -U postgres -d t008 -tAc "SELECT COUNT(*) FROM orders" | tr -d '\r')"
  fi
  if [ "$cnt" != "$SEED_ROWS" ]; then
    echo "target seed count mismatch on $db: got $cnt expected $SEED_ROWS" >&2
    exit 1
  fi
done
log "种子行数校验通过（target 各库 ${SEED_ROWS} 行）"

cat > "$WORKDIR/mysql-spec.json" <<JSON
{
  "source": {"type": "mysql", "jdbcUrl": "${MYSQL_SOURCE_URL}", "user": "root", "password": "rootpass", "database": "t008"},
  "target": {"type": "mysql", "jdbcUrl": "${MYSQL_TARGET_URL}", "user": "root", "password": "rootpass", "database": "t008"},
  "tables": [{"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}],
  "offsetFile": "${WORKDIR}/mysql-offsets.dat",
  "schemaHistoryFile": "${WORKDIR}/mysql-schema-history.dat",
  "metricsFile": "${WORKDIR}/mysql-dbsync-metrics.json",
  "statusHost": "127.0.0.1",
  "statusPort": ${MYSQL_STATUS_PORT},
  "batchSize": 500,
  "commitIntervalMs": 200,
  "targetPoolSize": 8,
  "snapshotMode": "no_data",
  "topicPrefix": "cma_t008_mysql",
  "serverId": 184054,
  "ddlPolicy": "ignore",
  "offsetFlushIntervalMs": 1000
}
JSON

cat > "$WORKDIR/pg-spec.json" <<JSON
{
  "source": {"type": "postgresql", "jdbcUrl": "${PG_SOURCE_URL}", "user": "postgres", "password": "postgrespass", "database": "t008", "schema": "public"},
  "target": {"type": "postgresql", "jdbcUrl": "${PG_TARGET_URL}", "user": "postgres", "password": "postgrespass", "database": "t008", "schema": "public"},
  "tables": [{"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}],
  "offsetFile": "${WORKDIR}/pg-offsets.dat",
  "schemaHistoryFile": "${WORKDIR}/pg-schema-history.dat",
  "metricsFile": "${WORKDIR}/pg-dbsync-metrics.json",
  "statusHost": "127.0.0.1",
  "statusPort": ${PG_STATUS_PORT},
  "batchSize": 500,
  "commitIntervalMs": 200,
  "targetPoolSize": 8,
  "snapshotMode": "no_data",
  "topicPrefix": "cma_t008_pg",
  "slotName": "cma_t008_pg",
  "publicationName": "cma_t008_pg_pub",
  "ddlPolicy": "ignore",
  "offsetFlushIntervalMs": 1000
}
JSON

STARTED_PID=""
start_sync() {
  local spec="$1" logfile="$2"
  java -Xmx512m -jar "$JAR" --spec "$spec" > "$logfile" 2>&1 &
  STARTED_PID=$!
}

wait_streaming() {
  local name="$1" logfile="$2" pid="$3" timeout="${4:-120}"
  local deadline=$(( $(date +%s) + timeout ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if grep -q "Starting streaming" "$logfile" 2>/dev/null; then
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "db-sync ${name} exited before streaming; log tail:" >&2
      tail -40 "$logfile" >&2 || true
      return 1
    fi
    sleep 0.2
  done
  echo "timeout waiting ${name} streaming" >&2
  tail -40 "$logfile" >&2 || true
  return 1
}

status_field() {
  local url="$1" field="$2"
  curl -sS --max-time 3 "$url" 2>/dev/null | python3 -c \
    "import sys,json; d=json.load(sys.stdin); print(d.get('${field}', ''))" 2>/dev/null || true
}

wait_processed() {
  local name="$1" url="$2" timeout="${3:-60}"
  local deadline=$(( $(date +%s) + timeout ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    local v
    v="$(status_field "$url" processedEvents)"
    if [ -n "$v" ] && [ "$v" -ge 1 ] 2>/dev/null; then
      return 0
    fi
    sleep 0.2
  done
  echo "timeout waiting ${name} processedEvents >= 1" >&2
  return 1
}

wait_quiescent() {
  local name="$1" url="$2" timeout="${3:-180}"
  local deadline=$(( $(date +%s) + timeout ))
  local stable=0 last=""
  while [ "$(date +%s)" -lt "$deadline" ]; do
    local processed
    processed="$(status_field "$url" processedEvents)"
    if [ -n "$processed" ]; then
      if [ "$processed" = "$last" ]; then
        stable=$((stable + 1))
        if [ "$stable" -ge 3 ]; then
          return 0
        fi
      else
        stable=0
        last="$processed"
      fi
    fi
    sleep 1
  done
  echo "timeout waiting ${name} quiescent" >&2
  return 1
}

log "启动 db-sync（MySQL、PostgreSQL）..."
start_sync "$WORKDIR/mysql-spec.json" "$WORKDIR/dbsync-mysql-run1.log"
MYSQL_SYNC_PID="$STARTED_PID"
start_sync "$WORKDIR/pg-spec.json" "$WORKDIR/dbsync-pg-run1.log"
PG_SYNC_PID="$STARTED_PID"
wait_streaming mysql "$WORKDIR/dbsync-mysql-run1.log" "$MYSQL_SYNC_PID" 180
wait_streaming pg "$WORKDIR/dbsync-pg-run1.log" "$PG_SYNC_PID" 180

PROBE_ID=$((SEED_ROWS + 1000000))
log "写入探针行（确认流式复制已就绪）id=${PROBE_ID}..."
"${COMPOSE[@]}" exec -T mysql-source mysql -uroot -prootpass t008 -e \
  "INSERT INTO orders (id, customer_id, status, amount, note, src_ts_ms, updated_at) VALUES (${PROBE_ID}, 1, 1, 1.23, 'probe', FLOOR(UNIX_TIMESTAMP(NOW(3))*1000), CURRENT_TIMESTAMP(3));"
"${COMPOSE[@]}" exec -T postgres-source psql -U postgres -d t008 -v ON_ERROR_STOP=1 -c \
  "INSERT INTO orders (id, customer_id, status, amount, note, src_ts_ms, updated_at) VALUES (${PROBE_ID}, 1, 1, 1.23, 'probe', (EXTRACT(EPOCH FROM clock_timestamp())*1000)::bigint, CURRENT_TIMESTAMP(3));" >/dev/null
wait_processed mysql "$MYSQL_STATUS_URL" 60
wait_processed pg "$PG_STATUS_URL" 60

log "启动稳定 TPS 写入生成器（各 ${TPS} TPS，混合 insert/update/delete，持续 ${DURATION_SECONDS}s）..."
WRITER_START_AT_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
java -Xmx384m -cp "$JAR" com.cma.dbsync.tools.DataGenerator write \
  --type mysql --jdbc-url "$MYSQL_SOURCE_URL" --user root --password rootpass --table orders \
  --initial-rows "$SEED_ROWS" --tps "$TPS" --duration-seconds "$DURATION_SECONDS" --seed 42 \
  --stats-file "$WORKDIR/mysql-writer.json" > "$WORKDIR/writer-mysql.log" 2>&1 &
MYSQL_WRITER_PID=$!
java -Xmx384m -cp "$JAR" com.cma.dbsync.tools.DataGenerator write \
  --type postgresql --jdbc-url "$PG_SOURCE_URL" --user postgres --password postgrespass --table orders \
  --initial-rows "$SEED_ROWS" --tps "$TPS" --duration-seconds "$DURATION_SECONDS" --seed 42 \
  --stats-file "$WORKDIR/pg-writer.json" > "$WORKDIR/writer-pg.log" 2>&1 &
PG_WRITER_PID=$!

log "等待 ${RESTART_AT_SECONDS}s 后重启 db-sync..."
sleep "$RESTART_AT_SECONDS"
curl -sS --max-time 3 "$MYSQL_STATUS_URL" > "$WORKDIR/mysql-status-before-restart.json" 2>/dev/null || true
curl -sS --max-time 3 "$PG_STATUS_URL" > "$WORKDIR/pg-status-before-restart.json" 2>/dev/null || true
RESTART_BEGIN_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
log "优雅停止 db-sync（SIGTERM；写入生成器继续运行）..."
kill -TERM "$MYSQL_SYNC_PID" "$PG_SYNC_PID" 2>/dev/null || true
for pid in "$MYSQL_SYNC_PID" "$PG_SYNC_PID"; do
  local_deadline=$(( $(date +%s) + 30 ))
  while kill -0 "$pid" 2>/dev/null; do
    if [ "$(date +%s)" -ge "$local_deadline" ]; then
      echo "db-sync pid $pid did not stop within 30s" >&2
      kill -KILL "$pid" 2>/dev/null || true
      break
    fi
    sleep 0.2
  done
  wait "$pid" 2>/dev/null || true
done
test -s "$WORKDIR/mysql-offsets.dat" || { echo "mysql offset file missing after stop" >&2; exit 1; }
test -s "$WORKDIR/pg-offsets.dat" || { echo "pg offset file missing after stop" >&2; exit 1; }
log "db-sync 已停止，偏移量文件存在；模拟停机 ${RESTART_OUTAGE_SECONDS}s 后重启..."
sleep "$RESTART_OUTAGE_SECONDS"
start_sync "$WORKDIR/mysql-spec.json" "$WORKDIR/dbsync-mysql-run2.log"
MYSQL_SYNC_PID="$STARTED_PID"
start_sync "$WORKDIR/pg-spec.json" "$WORKDIR/dbsync-pg-run2.log"
PG_SYNC_PID="$STARTED_PID"
wait_streaming mysql "$WORKDIR/dbsync-mysql-run2.log" "$MYSQL_SYNC_PID" 180
wait_streaming pg "$WORKDIR/dbsync-pg-run2.log" "$PG_SYNC_PID" 180
wait_processed mysql "$MYSQL_STATUS_URL" 120
wait_processed pg "$PG_STATUS_URL" 120
RESTART_END_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
log "db-sync 重启完成（停机 $(python3 -c "print(round((${RESTART_END_MS}-${RESTART_BEGIN_MS})/1000.0, 2))")s）"

log "等待写入生成器完成（剩余时长由生成器定时控制）..."
MYSQL_WRITER_EXIT=0
PG_WRITER_EXIT=0
wait "$MYSQL_WRITER_PID" || MYSQL_WRITER_EXIT=$?
wait "$PG_WRITER_PID" || PG_WRITER_EXIT=$?
if [ "$MYSQL_WRITER_EXIT" != "0" ] || [ "$PG_WRITER_EXIT" != "0" ]; then
  log "写入生成器异常退出：mysql=$MYSQL_WRITER_EXIT pg=$PG_WRITER_EXIT"
  tail -20 "$WORKDIR/writer-mysql.log" >&2 || true
  tail -20 "$WORKDIR/writer-pg.log" >&2 || true
  exit 1
fi
WRITER_END_AT_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
log "写入生成器完成"

log "等待 db-sync 追赶至增量延迟平稳..."
wait_quiescent mysql "$MYSQL_STATUS_URL" 300
wait_quiescent pg "$PG_STATUS_URL" 300
curl -sS --max-time 3 "$MYSQL_STATUS_URL" > "$WORKDIR/mysql-status-final.json" 2>/dev/null || true
curl -sS --max-time 3 "$PG_STATUS_URL" > "$WORKDIR/pg-status-final.json" 2>/dev/null || true

log "停止 db-sync 并保存延迟统计..."
kill -TERM "$MYSQL_SYNC_PID" "$PG_SYNC_PID" 2>/dev/null || true
for pid in "$MYSQL_SYNC_PID" "$PG_SYNC_PID"; do
  local_deadline=$(( $(date +%s) + 30 ))
  while kill -0 "$pid" 2>/dev/null; do
    if [ "$(date +%s)" -ge "$local_deadline" ]; then
      kill -KILL "$pid" 2>/dev/null || true
      break
    fi
    sleep 0.2
  done
  wait "$pid" 2>/dev/null || true
done

log "执行全表校验（行数 + 按主键分段哈希，${BUCKETS} 桶）..."
java -Xmx512m -cp "$JAR" com.cma.dbsync.verify.ChecksumVerifier \
  --source-type mysql --source-jdbc "$MYSQL_SOURCE_URL" --source-user root --source-password rootpass --source-table orders \
  --target-type mysql --target-jdbc "$MYSQL_TARGET_URL" --target-user root --target-password rootpass --target-table orders \
  --primary-key id --buckets "$BUCKETS" --output "$WORKDIR/mysql-verify.json" > "$WORKDIR/verify-mysql.log" 2>&1 &
MYSQL_VERIFY_PID=$!
java -Xmx512m -cp "$JAR" com.cma.dbsync.verify.ChecksumVerifier \
  --source-type postgresql --source-jdbc "$PG_SOURCE_URL" --source-user postgres --source-password postgrespass --source-table orders \
  --target-type postgresql --target-jdbc "$PG_TARGET_URL" --target-user postgres --target-password postgrespass --target-table orders \
  --primary-key id --buckets "$BUCKETS" --output "$WORKDIR/pg-verify.json" > "$WORKDIR/verify-pg.log" 2>&1 &
PG_VERIFY_PID=$!
MYSQL_VERIFY_EXIT=0
PG_VERIFY_EXIT=0
wait "$MYSQL_VERIFY_PID" || MYSQL_VERIFY_EXIT=$?
wait "$PG_VERIFY_PID" || PG_VERIFY_EXIT=$?
if [ "$MYSQL_VERIFY_EXIT" != "0" ] || [ "$PG_VERIFY_EXIT" != "0" ]; then
  log "校验失败：mysql=$MYSQL_VERIFY_EXIT pg=$PG_VERIFY_EXIT"
  tail -20 "$WORKDIR/verify-mysql.log" >&2 || true
  tail -20 "$WORKDIR/verify-pg.log" >&2 || true
fi

ENDED_AT_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
mkdir -p "$RESULTS_DIR"
cp "$WORKDIR/mysql-writer.json" "$RESULTS_DIR/t0-08-longrun-mysql-writer.json"
cp "$WORKDIR/pg-writer.json" "$RESULTS_DIR/t0-08-longrun-pg-writer.json"
cp "$WORKDIR/mysql-dbsync-metrics.json" "$RESULTS_DIR/t0-08-longrun-mysql-latency.json"
cp "$WORKDIR/pg-dbsync-metrics.json" "$RESULTS_DIR/t0-08-longrun-pg-latency.json"
cp "$WORKDIR/mysql-verify.json" "$RESULTS_DIR/t0-08-longrun-mysql-verify.json"
cp "$WORKDIR/pg-verify.json" "$RESULTS_DIR/t0-08-longrun-pg-verify.json"
cp "$WORKDIR/mysql-status-final.json" "$RESULTS_DIR/t0-08-longrun-mysql-status-final.json"
cp "$WORKDIR/pg-status-final.json" "$RESULTS_DIR/t0-08-longrun-pg-status-final.json"

python3 - "$WORKDIR" "$RESULTS_DIR" "$SEED_ROWS" "$DURATION_SECONDS" "$TPS" "$RESTART_AT_SECONDS" \
  "$RESTART_BEGIN_MS" "$RESTART_END_MS" "$WRITER_START_AT_MS" "$WRITER_END_AT_MS" "$STARTED_AT_MS" "$ENDED_AT_MS" <<'PY'
import json, sys, os, platform, subprocess
workdir, results, seed_rows, duration, tps, restart_at = sys.argv[1:7]
restart_begin, restart_end, writer_start, writer_end, started_at, ended_at = map(int, sys.argv[7:13])
def load(name):
    p = os.path.join(workdir, name)
    with open(p, encoding='utf-8') as f:
        return json.load(f)
def engine_summary(prefix, writer_file, metrics_file, verify_file):
    w = load(writer_file); m = load(metrics_file); v = load(verify_file)
    return {
        "writer": w,
        "latency": {k: m.get(k) for k in ("count","minMs","maxMs","meanMs","p50Ms","p95Ms","p99Ms")},
        "verify": v,
        "pass": bool(v.get("matched")) and m.get("p95Ms", 10**9) <= 5000,
    }
mysql = engine_summary("mysql", "mysql-writer.json", "mysql-dbsync-metrics.json", "mysql-verify.json")
pg = engine_summary("pg", "pg-writer.json", "pg-dbsync-metrics.json", "pg-verify.json")
summary = {
    "task": "T0-08",
    "generatedAt": int(__import__('time').time()*1000),
    "environment": {
        "os": platform.platform(),
        "jdk": subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT).decode().splitlines()[0],
        "docker": subprocess.check_output(["docker", "version", "--format", "{{.Server.Version}}"]).decode().strip(),
        "mysqlImage": "mysql:8.0",
        "postgresImage": "postgres:14",
    },
    "parameters": {
        "seedRows": int(seed_rows), "durationSeconds": int(duration), "tpsPerEngine": int(tps),
        "restartAtSeconds": int(restart_at), "batchSize": 500, "commitIntervalMs": 200,
        "targetPoolSize": 8, "offsetFlushIntervalMs": 1000,
    },
    "timing": {
        "startedAtMs": started_at, "endedAtMs": ended_at, "totalWallMs": ended_at - started_at,
        "writerStartedAtMs": writer_start, "writerEndedAtMs": writer_end,
        "restartBeginMs": restart_begin, "restartEndMs": restart_end,
        "restartDurationMs": restart_end - restart_begin,
    },
    "mysql": mysql,
    "postgresql": pg,
    "passed": mysql["pass"] and pg["pass"],
}
out = os.path.join(results, "t0-08-longrun-summary.json")
with open(out, "w", encoding="utf-8") as f:
    json.dump(summary, f, ensure_ascii=False, indent=2)
    f.write("\n")
print("=== T0-08 长跑汇总 ===")
for name, e in (("MySQL 8.0 -> MySQL 8.0", mysql), ("PostgreSQL 14 -> PostgreSQL 14", pg)):
    lat = e["latency"]; v = e["verify"]; w = e["writer"]
    print(f"{name}: ops={w['totalOps']} ({w['actualOpsPerSecond']:.1f} op/s) "
          f"latency P50/P95/P99={lat['p50Ms']}/{lat['p95Ms']}/{lat['p99Ms']} ms "
          f"rows={v['sourceRows']}/{v['targetRows']} diff={v['diff']} matched={v['matched']} pass={e['pass']}")
PY

# 重新读取汇总结果判断是否通过
if python3 -c "import json,sys; sys.exit(0 if json.load(open('$RESULTS_DIR/t0-08-longrun-summary.json'))['passed'] else 1)"; then
  log "长跑验证通过（校验差异 0 且 P95 <= 5000 ms）"
else
  log "长跑验证未通过，详见 $RESULTS_DIR/t0-08-longrun-summary.json"
  exit 1
fi
log "总耗时 $(( (ENDED_AT_MS - STARTED_AT_MS) / 1000 )) 秒；结果已写入 $RESULTS_DIR"
