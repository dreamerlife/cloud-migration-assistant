#!/usr/bin/env bash
# T2-12 测试环境清理：删除测试容器与网络；--purge 同时删除 state（密钥、清单、Windows 配置）。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
STATE="${TESTLAB_STATE_DIR:-$DIR/state}"
EDGE_NET="${TESTLAB_EDGE_NETWORK:-cma-testlab-edge}"
INNER_NET="${TESTLAB_INNER_NETWORK:-cma-testlab-inner}"
PURGE=0
if [ "${1:-}" = "--purge" ]; then
  PURGE=1
fi

ids=$(docker ps -aq --filter label=cma.testlab=1 || true)
if [ -n "$ids" ]; then
  while IFS= read -r id; do
    [ -n "$id" ] && docker rm -f "$id" >/dev/null
  done <<< "$ids"
fi

for net in "$EDGE_NET" "$INNER_NET"; do
  if docker network inspect "$net" >/dev/null 2>&1; then
    docker network rm "$net" >/dev/null 2>&1 || true
  fi
done

if [ "$PURGE" = "1" ]; then
  rm -rf "$STATE"
  echo "已清理测试容器、网络与 state 目录"
else
  echo "已清理测试容器与网络（保留 state 密钥与清单，--purge 一并删除）"
fi
