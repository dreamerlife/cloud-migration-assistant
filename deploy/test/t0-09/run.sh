#!/usr/bin/env bash
# 启动 T0-09 验证环境并执行全部代表性组合，输出 JSON/矩阵到 node/test/results/。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../../.." && pwd)"
TOOLS="${RCLONE_TOOLS_DIR:-/tmp/t0-09-tools}"

if [ ! -x "$TOOLS/rclone-v1.76.1-linux-amd64/rclone" ]; then
  bash "$DIR/fetch-rclone.sh" "$TOOLS"
fi
if [ ! -f "$DIR/keys/id_ed25519" ]; then
  mkdir -p "$DIR/keys"
  ssh-keygen -t ed25519 -N '' -f "$DIR/keys/id_ed25519" -q
fi
mkdir -p "$REPO/node/test/results"

cd "$DIR"
docker compose -p cma-t009 -f docker-compose.yml up -d --build
docker compose -p cma-t009 -f docker-compose.yml exec -T runner python3 /harness/harness.py

echo "结果：$REPO/node/test/results/t0-09-results.json"
echo "矩阵：$REPO/node/test/results/t0-09-matrix.md"
