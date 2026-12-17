#!/usr/bin/env bash
# 验证用户提供的真实 Windows 测试主机（T2-12）：检查 WinRM 端口与可选 SSH。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
LAB_DIR="$(cd "$DIR/.." && pwd)"
STATE="${TESTLAB_STATE_DIR:-$LAB_DIR/state}"
HOSTS="${TESTLAB_WINDOWS_HOSTS:-$STATE/windows-hosts.tsv}"

if [ ! -f "$HOSTS" ]; then
  echo "未找到 Windows 主机清单: $HOSTS"
  echo "请将 windows/hosts.example.tsv 复制为 $HOSTS 并填写 4 台真实主机（凭据不入库）。"
  exit 0
fi

exec python3 "$LAB_DIR/lib/verify_windows.py" --hosts "$HOSTS" "$@"
