#!/usr/bin/env bash
# 交叉编译 T0-07 验证用 Linux 静态二进制并准备容器内脚本目录。
# 用法: build-artifacts.sh <outdir> <arch>   （arch: arm64 或 amd64）
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 <outdir> <arm64|amd64>" >&2
  exit 2
fi
OUTDIR=$1
ARCH=$2
case "$ARCH" in
  arm64|amd64) ;;
  *) echo "unsupported arch: $ARCH" >&2; exit 2 ;;
esac

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUTDIR"

( cd "$ROOT/node"
  CGO_ENABLED=0 GOOS=linux GOARCH="$ARCH" go build -trimpath -o "$OUTDIR/cma-agent" ./cmd/cma-agent
  CGO_ENABLED=0 GOOS=linux GOARCH="$ARCH" go build -trimpath -o "$OUTDIR/agentverify" ./test/agentverify
)
cp "$HERE/sample-resources.sh" "$HERE/run-in-container.sh" "$OUTDIR/"
chmod +x "$OUTDIR/cma-agent" "$OUTDIR/agentverify" "$OUTDIR/sample-resources.sh" "$OUTDIR/run-in-container.sh"
echo "artifacts for $ARCH ready in $OUTDIR"
