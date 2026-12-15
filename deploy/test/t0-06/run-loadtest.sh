#!/usr/bin/env bash
# 运行 T0-06 1000 次断线重连压测：10 个并发节点 × 100 轮故障注入。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../../.." && pwd)"
OUT="${1:-$REPO/node/test/results/t0-06-loadtest.json}"
mkdir -p "$(dirname "$OUT")"

bash "$DIR/up.sh"

cd "$REPO/node"
go run ./test/sessionverify -mode load \
  -nodes 10 -cycles 10 \
  -target console.cma.test:443 -proxy http://127.0.0.1:18888 \
  -cert "$DIR/certs/client.crt" -key "$DIR/certs/client.key" -ca "$DIR/certs/ca.crt" \
  -compose-dir "$DIR" -project cma-t006 \
  -toxiproxy-api http://127.0.0.1:8474 -toxiproxy-port 18888 -proxy-upstream proxy:8888 \
  -out "$OUT" 2>&1 | tee "${OUT%.json}.log"
