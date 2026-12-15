#!/usr/bin/env bash
# T0-07 容器实测矩阵：在 Docker 中逐个（可并行批次）运行 PRD 3.2.2 Linux 发行版镜像，
# 容器内执行 eBPF/轮询捕获率测试与稳态资源测试，输出结果 JSON 到 node/test/results/t0-07/。
# 依赖：Docker、Go、Python3。Linux 容器均以 --privileged --cpus=1 --memory=256m 运行。
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
RUN_ROOT=${T007_RUN_ROOT:-/tmp/cma-t007-runs}
RESULT_DIR=${T007_RESULT_DIR:-"$ROOT/node/test/results/t0-07"}

PARALLEL=3
ONLY=""
EXCLUDE=""
PLATFORM="all"
CAPTURE_DURATION=10
CAPTURE_CPS=30
STEADY_DURATION=300
STEADY_CPS=20
SKIP_CAPTURE=0
SKIP_STEADY=0
FORCE=0

usage() {
  cat <<'USAGE'
usage: run-matrix.sh [options]
  --only "key1 key2 ..."   只运行指定系统 key
  --exclude "key1 key2 ..." 排除指定系统 key
  --platform arm64|amd64|all  过滤容器平台（默认 all）
  --parallel N             并行容器数（默认 3）
  --capture SEC            捕获率测试时长（默认 10）
  --capture-cps N          捕获率测试每秒连接数（默认 50）
  --steady SEC             稳态资源测试时长（默认 300；1 小时长跑用 3600）
  --steady-cps N           稳态测试每秒连接数（默认 20）
  --skip-capture / --skip-steady
  --force                  覆盖已存在的结果文件
USAGE
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --only) ONLY=$2; shift 2 ;;
    --exclude) EXCLUDE=$2; shift 2 ;;
    --platform) PLATFORM=$2; shift 2 ;;
    --parallel) PARALLEL=$2; shift 2 ;;
    --capture) CAPTURE_DURATION=$2; shift 2 ;;
    --capture-cps) CAPTURE_CPS=$2; shift 2 ;;
    --steady) STEADY_DURATION=$2; shift 2 ;;
    --steady-cps) STEADY_CPS=$2; shift 2 ;;
    --skip-capture) SKIP_CAPTURE=1; shift ;;
    --skip-steady) SKIP_STEADY=1; shift ;;
    --force) FORCE=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown option: $1" >&2; usage >&2; exit 2 ;;
  esac
done

# key|image|platform|label|notes
SYSTEMS=(
  "ubuntu2404|ubuntu:24.04|linux/arm64|Ubuntu 24.04|ARM64 原生"
  "ubuntu2204|ubuntu:22.04|linux/arm64|Ubuntu 22.04|ARM64 原生"
  "ubuntu2004|ubuntu:20.04|linux/arm64|Ubuntu 20.04|ARM64 原生"
  "ubuntu1804|ubuntu:18.04|linux/arm64|Ubuntu 18.04|ARM64 原生"
  "debian12|debian:12|linux/arm64|Debian 12|ARM64 原生"
  "debian11|debian:11|linux/arm64|Debian 11|ARM64 原生"
  "debian10|debian:10|linux/arm64|Debian 10|ARM64 原生"
  "rocky9|rockylinux:9|linux/arm64|Rocky Linux 9|ARM64 原生"
  "rocky8|rockylinux:8|linux/arm64|Rocky Linux 8|ARM64 原生"
  "alma9|almalinux:9|linux/arm64|AlmaLinux 9|ARM64 原生"
  "alma8|almalinux:8|linux/arm64|AlmaLinux 8|ARM64 原生"
  "openeuler2203|openeuler/openeuler:22.03-lts|linux/arm64|openEuler 22.03 LTS|ARM64 原生"
  "openeuler2003|openeuler/openeuler:20.03-lts|linux/arm64|openEuler 20.03 LTS|ARM64 原生"
  "centos7|centos:7|linux/arm64|CentOS 7|ARM64 原生（官方多架构镜像）"
  "centos7-amd64|centos:7|linux/amd64|CentOS 7|x86_64 模拟（Rosetta）"
  "ubuntu2404-amd64|ubuntu:24.04|linux/amd64|Ubuntu 24.04|x86_64 模拟（Rosetta）"
  "ubuntu2004-amd64|ubuntu:20.04|linux/amd64|Ubuntu 20.04|x86_64 模拟（Rosetta）"
  "debian12-amd64|debian:12|linux/amd64|Debian 12|x86_64 模拟（Rosetta）"
  "rocky8-amd64|rockylinux:8|linux/amd64|Rocky Linux 8|x86_64 模拟（Rosetta）"
)

SELECTED=()
index=0
for entry in "${SYSTEMS[@]}"; do
  IFS='|' read -r key image platform label notes <<< "$entry"
  port=$((19000 + index))
  index=$((index + 1))
  if [ "$PLATFORM" = "arm64" ] && [ "$platform" != "linux/arm64" ]; then continue; fi
  if [ "$PLATFORM" = "amd64" ] && [ "$platform" != "linux/amd64" ]; then continue; fi
  if [ -n "$ONLY" ]; then
    found=0
    for want in $ONLY; do
      [ "$want" = "$key" ] && found=1
    done
    [ "$found" -eq 1 ] || continue
  fi
  if [ -n "$EXCLUDE" ]; then
    skip=0
    for ex in $EXCLUDE; do
      [ "$ex" = "$key" ] && skip=1
    done
    [ "$skip" -eq 0 ] || continue
  fi
  if [ "$FORCE" -eq 0 ] && [ -f "$RESULT_DIR/$key.json" ]; then
    echo "skip $key (result exists; use --force to rerun)"
    continue
  fi
  SELECTED+=("$key|$image|$platform|$label|$notes|$port")
done

if [ "${#SELECTED[@]}" -eq 0 ]; then
  echo "no systems selected"
  exit 0
fi

arch_for_platform() {
  case "$1" in
    linux/arm64) echo arm64 ;;
    linux/amd64) echo amd64 ;;
    *) echo "unsupported platform $1" >&2; return 1 ;;
  esac
}

ensure_stage() {
  local arch=$1
  local stage="$RUN_ROOT/stage-$arch"
  if [ ! -x "$stage/cma-agent" ] || [ ! -x "$stage/agentverify" ] || [ "$FORCE" -eq 1 ]; then
    bash "$HERE/build-artifacts.sh" "$stage" "$arch"
  fi
}

run_system() {
  local entry=$1
  IFS='|' read -r key image platform label notes port <<< "$entry"
  local arch
  arch=$(arch_for_platform "$platform")
  ensure_stage "$arch"
  local stage="$RUN_ROOT/stage-$arch"
  local run_dir="$RUN_ROOT/runs/$key"
  rm -rf "$run_dir"
  mkdir -p "$run_dir/out"
  local started
  started=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  echo "=== START $key ($image $platform $label) port=$port ==="
  echo "    notes: $notes; capture=${CAPTURE_DURATION}s@${CAPTURE_CPS}cps steady=${STEADY_DURATION}s@${STEADY_CPS}cps skip_capture=$SKIP_CAPTURE skip_steady=$SKIP_STEADY"
  local rc=0
  if ! docker run --rm --platform "$platform" --privileged --cpus=1 --memory=256m \
    -v "$stage:/stage:ro" -v "$run_dir/out:/out" \
    -e TARGET_PORT="$port" -e LABEL="$key" \
    -e CAPTURE_DURATION="$CAPTURE_DURATION" -e CAPTURE_CPS="$CAPTURE_CPS" \
    -e STEADY_DURATION="$STEADY_DURATION" -e STEADY_CPS="$STEADY_CPS" \
    -e SKIP_CAPTURE="$SKIP_CAPTURE" -e SKIP_STEADY="$SKIP_STEADY" \
    "$image" /bin/sh /stage/run-in-container.sh > "$run_dir/container.log" 2>&1; then
    rc=1
  fi
  if [ "$rc" -ne 0 ]; then
    echo "=== FAIL $key (container exit $rc) ==="
    tail -30 "$run_dir/container.log" || true
    return 1
  fi
  python3 "$HERE/aggregate.py" "$key" "$label" "$image" "$platform" "$run_dir/out" "$RESULT_DIR/$key.json" "$started"
  echo "=== DONE $key ==="
}

run_batch() {
  local pids=()
  local entry
  for entry in "$@"; do
    run_system "$entry" &
    pids+=("$!")
  done
  local failed=0
  local pid
  for pid in "${pids[@]}"; do
    if ! wait "$pid"; then
      failed=1
    fi
  done
  return "$failed"
}

batch=()
failures=0
for entry in "${SELECTED[@]}"; do
  batch+=("$entry")
  if [ "${#batch[@]}" -ge "$PARALLEL" ]; then
    if ! run_batch "${batch[@]}"; then failures=$((failures + 1)); fi
    batch=()
  fi
done
if [ "${#batch[@]}" -gt 0 ]; then
  if ! run_batch "${batch[@]}"; then failures=$((failures + 1)); fi
fi

echo "matrix finished; failed batches=$failures; results in $RESULT_DIR"
if [ "$failures" -ne 0 ]; then
  exit 1
fi
