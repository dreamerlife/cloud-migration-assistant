#!/usr/bin/env bash
# T2-12 测试环境验证：容器数量/健康、SSH 连通性、二级跳板链路、连接夹具与 Windows 主机。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
STATE="${TESTLAB_STATE_DIR:-$DIR/state}"

exec python3 "$DIR/lib/verify_lab.py" --dir "$DIR" --state-dir "$STATE"
