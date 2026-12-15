#!/bin/sh
# 在目标 Linux 容器内执行的 T0-07 验证流程（POSIX sh）：
#   1) 能力探测（eBPF 可用性/回退）
#   2) 捕获率测试：eBPF 模式与轮询模式（短连接寿命 100~800ms < 1s）
#   3) 稳态资源测试：默认 300s（可配置，1 小时长跑使用 3600s）
# 运行所需文件位于 /stage（只读挂载），输出写入 /out（可写挂载）。
set -eu

STAGE=${STAGE:-/stage}
OUT=${OUT:-/out}
PORT=${TARGET_PORT:-19000}
LABEL=${LABEL:-unknown}
CAPTURE_DURATION=${CAPTURE_DURATION:-10}
CAPTURE_CPS=${CAPTURE_CPS:-30}
STEADY_DURATION=${STEADY_DURATION:-300}
STEADY_CPS=${STEADY_CPS:-20}
SKIP_CAPTURE=${SKIP_CAPTURE:-0}
SKIP_STEADY=${SKIP_STEADY:-0}
CONN_MIN=${CONN_MIN:-100ms}
CONN_MAX=${CONN_MAX:-800ms}

log() { printf '[%s] %s\n' "$LABEL" "$*" >&2; }

wait_file() {
  f=$1
  n=0
  while [ ! -s "$f" ]; do
    n=$((n + 1))
    if [ "$n" -gt 200 ]; then
      echo "timeout waiting for $f" >&2
      exit 1
    fi
    sleep 0.1
  done
}

need_bin() {
  if [ ! -x "$STAGE/$1" ]; then
    echo "missing executable $STAGE/$1" >&2
    exit 1
  fi
}

need_bin cma-agent
need_bin agentverify
[ -f "$STAGE/sample-resources.sh" ] || { echo "missing $STAGE/sample-resources.sh" >&2; exit 1; }

log "start uname=$(uname -r) arch=$(uname -m)"
if [ -f /etc/os-release ]; then
  # 记录发行版信息到 stderr（由宿主日志留存），避免依赖 grep/sed。
  while IFS= read -r line; do
    case "$line" in
      PRETTY_NAME=*|VERSION_ID=*|NAME=*) printf '  %s\n' "$line" >&2 ;;
    esac
  done < /etc/os-release
fi

run_capture() {
  mode=$1
  shift
  rm -f "/tmp/srv_${mode}.ready" "/tmp/events_${mode}.jsonl" "/tmp/agent_${mode}.json" "/tmp/gen_${mode}.json"
  rm -f "$OUT/cap_${mode}.json" "$OUT/res_${mode}.json" "$OUT/gen_${mode}.json" "$OUT/agent_${mode}.json"
  "$STAGE/agentverify" server -addr "127.0.0.1:${PORT}" -ready-file "/tmp/srv_${mode}.ready" > "/tmp/srv_${mode}.log" 2>&1 &
  srv=$!
  wait_file "/tmp/srv_${mode}.ready"
  "$STAGE/cma-agent" --collector 127.0.0.1:8443 \
    --events-out "/tmp/events_${mode}.jsonl" \
    --summary-out "/tmp/agent_${mode}.json" \
    --duration "$((CAPTURE_DURATION + 4))s" "$@" > "/tmp/agent_${mode}.log" 2>&1 &
  ag=$!
  sleep 1
  sh "$STAGE/sample-resources.sh" --pid "$ag" --interval 1 --duration "$((CAPTURE_DURATION + 1))" \
    --out "$OUT/res_${mode}.json" --label "${LABEL}-${mode}" &
  smp=$!
  "$STAGE/agentverify" gen -target "127.0.0.1:${PORT}" -network tcp4 \
    -cps "$CAPTURE_CPS" -duration "${CAPTURE_DURATION}s" \
    -conn-min "$CONN_MIN" -conn-max "$CONN_MAX" \
    -out "/tmp/gen_${mode}.json" > "/tmp/gen_${mode}.log" 2>&1
  wait "$smp"
  wait "$ag" || true
  kill "$srv" 2>/dev/null || true
  wait "$srv" 2>/dev/null || true
  "$STAGE/agentverify" compare -gen "/tmp/gen_${mode}.json" -events "/tmp/events_${mode}.jsonl" \
    -out "$OUT/cap_${mode}.json" >/dev/null
  cp "/tmp/agent_${mode}.json" "$OUT/agent_${mode}.json"
  cp "/tmp/gen_${mode}.json" "$OUT/gen_${mode}.json"
  log "capture ${mode} done"
}

run_steady() {
  mode=steady
  rm -f "/tmp/srv_${mode}.ready" "/tmp/gen_${mode}.log"
  rm -f "$OUT/res_${mode}.json" "$OUT/agent_${mode}.json" "$OUT/res_${mode}_poll.json" "$OUT/agent_${mode}_poll.json"
  "$STAGE/agentverify" server -addr "127.0.0.1:${PORT}" -ready-file "/tmp/srv_${mode}.ready" > "/tmp/srv_${mode}.log" 2>&1 &
  srv=$!
  wait_file "/tmp/srv_${mode}.ready"
  # 同一稳态负载下同时运行 eBPF 模式与轮询模式两个独立 Agent 进程，分别采样资源。
  "$STAGE/cma-agent" --collector 127.0.0.1:8443 \
    --summary-out "$OUT/agent_${mode}.json" \
    --duration "$((STEADY_DURATION + 5))s" > "/tmp/agent_${mode}.log" 2>&1 &
  ag=$!
  "$STAGE/cma-agent" --collector 127.0.0.1:8443 --enable-ebpf=false \
    --summary-out "$OUT/agent_${mode}_poll.json" \
    --duration "$((STEADY_DURATION + 5))s" > "/tmp/agent_${mode}_poll.log" 2>&1 &
  ag_poll=$!
  sleep 1
  sh "$STAGE/sample-resources.sh" --pid "$ag" --interval 1 --duration "$STEADY_DURATION" \
    --out "$OUT/res_${mode}.json" --label "${LABEL}-${mode}-ebpf" &
  smp=$!
  sh "$STAGE/sample-resources.sh" --pid "$ag_poll" --interval 1 --duration "$STEADY_DURATION" \
    --out "$OUT/res_${mode}_poll.json" --label "${LABEL}-${mode}-poll" &
  smp_poll=$!
  "$STAGE/agentverify" gen -target "127.0.0.1:${PORT}" -network tcp4 \
    -cps "$STEADY_CPS" -duration "${STEADY_DURATION}s" \
    -conn-min "$CONN_MIN" -conn-max "$CONN_MAX" > "/tmp/gen_${mode}.log" 2>&1 &
  gen=$!
  wait "$smp"
  wait "$smp_poll"
  wait "$gen" || true
  wait "$ag" || true
  wait "$ag_poll" || true
  kill "$srv" 2>/dev/null || true
  wait "$srv" 2>/dev/null || true
  cp "/tmp/gen_${mode}.log" "$OUT/gen_${mode}.log"
  log "steady done"
}

if [ "$SKIP_CAPTURE" != "1" ]; then
  # 能力探测（输出到文件）
  "$STAGE/cma-agent" --capabilities > "$OUT/capabilities.json" 2>"$OUT/capabilities.err" || true
  run_capture ebpf
  run_capture poll --enable-ebpf=false
  "$STAGE/cma-agent" --capabilities --enable-ebpf=false > "$OUT/capabilities_poll.json" 2>/dev/null || true
fi

if [ "$SKIP_STEADY" != "1" ]; then
  run_steady
fi
log "all done"
