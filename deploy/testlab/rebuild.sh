#!/usr/bin/env bash
# T2-12 测试环境一键重建：清理 → 启动 → 验证。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"

if [ "${1:-}" = "--purge" ]; then
  bash "$DIR/down.sh" --purge
else
  bash "$DIR/down.sh"
fi
bash "$DIR/up.sh"
bash "$DIR/verify.sh"
