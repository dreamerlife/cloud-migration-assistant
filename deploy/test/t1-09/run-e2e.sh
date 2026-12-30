#!/usr/bin/env bash
# T1-09 端到端联调：注册 → 握手 → 在线 → 控制台重启后自动恢复。
# 完成标准：与 T1-08 联调通过；控制台重启后节点 60 秒内自动恢复连接。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../../.." && pwd)"
cd "$DIR"

HTTP="http://127.0.0.1:18080"
GRPC="127.0.0.1:19090"
PASSWORD="correct-horse-battery"
EMAIL="e2e-$(date +%s)@example.com"
WORK="$DIR/node-data"
RESULT="$DIR/e2e-result.json"

log() { printf '\n=== %s ===\n' "$*"; }

# psql 执行 INSERT ... RETURNING 时会额外输出命令标签，这里只取第一行 UUID。
psql_query() {
  docker compose -p cma-t109 exec -T postgres psql -U cma -d cma -tAc "$1" \
    | tr -d '[:space:]' | grep -Eo '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}' | head -1
}

psql_scalar() {
  docker compose -p cma-t109 exec -T postgres psql -U cma -d cma -tAc "$1" | tr -d '[:space:]' | head -1
}

cleanup() {
  [ -n "${NODE_PID:-}" ] && kill "$NODE_PID" 2>/dev/null || true
  docker compose -p cma-t109 down -v >/dev/null 2>&1 || true
}
trap cleanup EXIT

log "1. 准备证书与镜像"
bash ./gen-certs.sh
if [ ! -f "$REPO/server/cma-app/target/cma-app-1.0.0-SNAPSHOT.jar" ] && ! ls "$REPO"/server/cma-app/target/cma-app-*.jar >/dev/null 2>&1; then
  (cd "$REPO/server" && mvn -B -q -pl cma-app -am package -DskipTests)
fi
if ! docker image inspect cma-t109-console:local >/dev/null 2>&1 || [ "${REBUILD_CONSOLE:-0}" = "1" ]; then
  docker build -f "$REPO/server/Dockerfile" -t cma-t109-console:local "$REPO/server"
fi

log "2. 启动依赖与控制台"
docker compose -p cma-t109 up -d
for i in $(seq 1 120); do
  if curl -fsS "$HTTP/actuator/health" >/dev/null 2>&1; then break; fi
  [ "$i" = "120" ] && { echo "控制台未就绪"; docker compose -p cma-t109 logs console | tail -40; exit 1; }
  sleep 1
done
echo "控制台就绪"

log "3. 造租户与交付工程师账号"
HASH="$(htpasswd -nbB user "$PASSWORD" | cut -d: -f2)"
TENANT_ID="$(psql_query "insert into tenant (id, name) values (gen_random_uuid(), 'T1-09 联调租户') returning id")"
USER_ID="$(psql_query "insert into app_user (id, tenant_id, email, name, password_hash) values (gen_random_uuid(), '$TENANT_ID', '$EMAIL', '交付工程师', '$HASH') returning id")"
echo "tenant=$TENANT_ID user=$USER_ID"

log "4. 登录并创建项目"
TOKEN="$(curl -fsS -X POST "$HTTP/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])')"
AUTH=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')

PROJECT_ID="$(curl -fsS -X POST "$HTTP/api/v1/projects" "${AUTH[@]}" \
  -d '{"name":"T1-09 联调项目","customer":"联调客户","clouds":["aliyun"],"startDate":"2026-01-01","endDate":"2026-12-31"}' \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["id"])')"
echo "project=$PROJECT_ID"

log "5. 加入交付工程师并生成注册令牌"
# 项目创建人是项目经理；生成注册令牌需要 TASK 权限，仅交付工程师具备。
ENGINEER_EMAIL="engineer-$(date +%s)@example.com"
ENGINEER_ID="$(psql_query "insert into app_user (id, tenant_id, email, name, password_hash) values (gen_random_uuid(), '$TENANT_ID', '$ENGINEER_EMAIL', '交付工程师', '$HASH') returning id")"
curl -fsS -X POST "$HTTP/api/v1/projects/$PROJECT_ID/members" "${AUTH[@]}" \
  -d "{\"email\":\"$ENGINEER_EMAIL\",\"roles\":[\"ENGINEER\"]}" >/dev/null
echo "engineer=$ENGINEER_ID 已加入项目"

ENG_TOKEN="$(curl -fsS -X POST "$HTTP/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$ENGINEER_EMAIL\",\"password\":\"$PASSWORD\"}" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["accessToken"])')"
ENG_AUTH=(-H "Authorization: Bearer $ENG_TOKEN" -H 'Content-Type: application/json')

REG_TOKEN="$(curl -fsS -X POST "$HTTP/api/v1/projects/$PROJECT_ID/nodes/registration-tokens" "${ENG_AUTH[@]}" \
  -d '{"mode":"collect"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["token"])')"
echo "注册令牌已生成（${#REG_TOKEN} 字符）"

log "6. 节点注册（令牌换证书，私钥不离开节点）"
rm -rf "$WORK" && mkdir -p "$WORK"
(cd "$REPO/node" && go run ./cmd/cma-node register \
  -token "$REG_TOKEN" -console "$HTTP" -grpc-addr "$GRPC" \
  -name "e2e-node-01" -config "$WORK/node.yaml" -data-dir "$WORK")
echo "--- 生成的 node.yaml ---"; cat "$WORK/node.yaml"
echo "--- 私钥权限 ---"; ls -l "$WORK/node.key"

log "7. 启动节点并等待上线"
(cd "$REPO/node" && go run ./cmd/cma-node -mode collect -config "$WORK/node.yaml" >"$WORK/node.log" 2>&1) &
NODE_PID=$!

ONLINE_AT=""
for i in $(seq 1 60); do
  ONLINE="$(curl -fsS "$HTTP/api/v1/projects/$PROJECT_ID/nodes" -H "Authorization: Bearer $TOKEN" \
    | python3 -c 'import json,sys; d=json.load(sys.stdin)["data"]; print("true" if d and d[0]["online"] else "false")' 2>/dev/null || echo false)"
  if [ "$ONLINE" = "true" ]; then ONLINE_AT=$i; break; fi
  sleep 1
done
[ -n "$ONLINE_AT" ] || { echo "节点未上线"; cat "$WORK/node.log"; exit 1; }
echo "节点已上线（${ONLINE_AT}s）"
curl -fsS "$HTTP/api/v1/projects/$PROJECT_ID/nodes" -H "Authorization: Bearer $TOKEN" | python3 -m json.tool

log "8. 重启控制台，测量节点恢复耗时（完成标准：≤ 60 秒）"
# 在线状态由控制台按 last_seen（90 秒窗口）派生，控制台重启期间仍为 true，
# 因此恢复耗时以节点侧「重新完成 Hello/Welcome 握手」的日志为准。
BEFORE="$(grep -c 'session: connected to' "$WORK/node.log" || true)"
docker compose -p cma-t109 restart console >/dev/null
START=$(date +%s)
RECOVERED=""
for i in $(seq 1 120); do
  NOW="$(grep -c 'session: connected to' "$WORK/node.log" || true)"
  if [ "${NOW:-0}" -gt "${BEFORE:-0}" ]; then RECOVERED=$(( $(date +%s) - START )); break; fi
  sleep 1
done
[ -n "$RECOVERED" ] || { echo "节点未在 120 秒内重新握手"; cat "$WORK/node.log"; docker compose -p cma-t109 logs console | tail -40; exit 1; }
echo "控制台重启后节点恢复耗时：${RECOVERED}s"
echo "--- 节点日志 ---"; cat "$WORK/node.log"
# 控制台恢复后节点必须仍被判定为在线
ONLINE="$(curl -fsS "$HTTP/api/v1/projects/$PROJECT_ID/nodes" -H "Authorization: Bearer $TOKEN" \
  | python3 -c 'import json,sys; d=json.load(sys.stdin)["data"]; print("true" if d and d[0]["online"] else "false")')"
[ "$ONLINE" = "true" ] || { echo "节点重新握手后控制台未判定为在线"; exit 1; }
echo "控制台已判定节点在线"

log "9. 断言"
NODE_ID="$(curl -fsS "$HTTP/api/v1/projects/$PROJECT_ID/nodes" -H "Authorization: Bearer $TOKEN" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"][0]["id"])')"
LAST_SEQ="$(psql_scalar "select last_seq from node where id = '$NODE_ID'")"
LEDGER="$(psql_scalar "select count(*) from node_upload where node_id = '$NODE_ID'")"
echo "last_seq=$LAST_SEQ node_upload 账本行数=$LEDGER"
# 心跳不带序号：账本不应出现 HEARTBEAT 记录。
HEARTBEAT_ROWS="$(psql_scalar "select count(*) from node_upload where node_id = '$NODE_ID' and kind = 'HEARTBEAT'")"
echo "HEARTBEAT 账本行数=${HEARTBEAT_ROWS}（应为 0）"
[ "$HEARTBEAT_ROWS" = "0" ] || { echo "心跳不应进入上报账本"; exit 1; }

cat > "$RESULT" <<EOF
{
  "task": "T1-09",
  "registerSeconds": ${ONLINE_AT},
  "consoleRestartRecoverySeconds": ${RECOVERED},
  "nodeId": "$NODE_ID",
  "heartbeatLedgerRows": $HEARTBEAT_ROWS,
  "passed": $( [ "$RECOVERED" -le 60 ] && echo true || echo false )
}
EOF
cat "$RESULT"

if [ "$RECOVERED" -gt 60 ]; then
  echo "未满足完成标准：恢复耗时 ${RECOVERED}s > 60s"
  exit 1
fi
echo
echo "T1-09 端到端联调通过：控制台重启后 ${RECOVERED}s 恢复（标准 ≤ 60s）"

log "10. T2-07 迭代 1 退出标准补验：节点收到测试任务并回报"
curl -fsS -X POST "$HTTP/api/v1/projects/$PROJECT_ID/credentials" "${ENG_AUTH[@]}" \
  -d "{\"alias\":\"e2e-ssh\",\"nodeId\":\"$NODE_ID\",\"type\":\"ssh_password\",\"username\":\"readonly\",\"secret\":\"wrong-password-for-e2e\",\"autoDelete\":false}" >/dev/null
TASK_ID="$(curl -fsS -X POST "$HTTP/api/v1/projects/$PROJECT_ID/collect-tasks" "${ENG_AUTH[@]}" \
  -d "{\"name\":\"迭代1补验任务\",\"nodeId\":\"$NODE_ID\",\"method\":\"ssh\",\"targets\":[\"127.0.0.1\"],\"credentialAlias\":\"e2e-ssh\"}" \
  | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["code"]==0, d; print(d["data"]["id"])')"
echo "采集任务已创建并下发 taskId=$TASK_ID"

TASK_RESULT=""
for i in $(seq 1 60); do
  TASK_RESULT="$(curl -fsS "$HTTP/api/v1/projects/$PROJECT_ID/collect-tasks/$TASK_ID" \
    -H "Authorization: Bearer $ENG_TOKEN")"
  TASK_STATUS="$(printf '%s' "$TASK_RESULT" | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["status"])')"
  case "$TASK_STATUS" in failed|completed|cancelled) break;; esac
  sleep 1
done
TASK_SUMMARY="$(printf '%s' "$TASK_RESULT" | python3 -c '
import json,sys
d=json.load(sys.stdin)["data"]
assert d["status"] in ("failed","completed"), d
assert d["percent"] == 100, d
assert len(d["failures"]) == 1 and d["failures"][0]["target"] == "127.0.0.1", d
reason=d["failures"][0]["reason"]
assert reason in ("credential_invalid","network_unreachable","connect_timeout","permission_denied","winrm_disabled","os_unsupported","unknown"), reason
assert d["failures"][0]["detail"], d
assert d["startedAt"] and d["finishedAt"], d
print(d["status"] + " " + reason)
')"
TASK_STATUS="${TASK_SUMMARY%% *}"
TASK_REASON="${TASK_SUMMARY##* }"
echo "控制台任务状态与节点回报一致：status=$TASK_STATUS percent=100 reason=$TASK_REASON"
python3 - "$RESULT" "$TASK_ID" "$TASK_STATUS" "$TASK_REASON" <<'PY'
import json, sys
path, task_id, status, reason = sys.argv[1:5]
data = json.load(open(path))
data.update({"t207TaskId": task_id, "t207TaskStatus": status, "t207TaskReason": reason})
open(path, "w").write(json.dumps(data, ensure_ascii=False, indent=2) + "\n")
PY
echo
echo "T2-07 迭代 1 退出标准补验通过：节点在线收到 CollectTask 并回报（状态/进度/失败明细一致）"
