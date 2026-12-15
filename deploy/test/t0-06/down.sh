#!/usr/bin/env bash
# 停止并清理 T0-06 验证环境（含数据卷）。
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
docker compose -p cma-t006 -f docker-compose.yml --profile experiments down -v --remove-orphans
