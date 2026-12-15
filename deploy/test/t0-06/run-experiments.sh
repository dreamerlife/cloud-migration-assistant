#!/usr/bin/env bash
# 运行 T0-06 补充实验：TLS 直通 vs 终止后重连后端、负载均衡空闲超时与心跳间隔。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../../.." && pwd)"
RESULTS="$REPO/node/test/results"
mkdir -p "$RESULTS"

bash "$DIR/up.sh"

cd "$DIR"
docker compose -p cma-t006 -f docker-compose.yml --profile experiments up -d console-fast lb-terminate lb-idle

cd "$REPO/node"
COMMON=(-proxy http://127.0.0.1:18888 -cert "$DIR/certs/client.crt" -key "$DIR/certs/client.key" -ca "$DIR/certs/ca.crt")

# 等实验用控制台（心跳 5 秒）与 TLS 终止负载均衡就绪
go run ./test/sessionverify -mode probe -target console-term.cma.test:443 "${COMMON[@]}" -timeout 120s
go run ./test/sessionverify -mode probe -target console-idle.cma.test:8443 "${COMMON[@]}" -timeout 120s

# TLS 终止（LB 终止客户端 mTLS，再以 lb-client 证书重连后端控制台）
go run ./test/sessionverify -mode termination -term-target console-term.cma.test:443 "${COMMON[@]}" \
  -timeout 30s -out "$RESULTS/t0-06-termination.json" 2>&1 | tee "$RESULTS/t0-06-termination.log"

# 负载均衡空闲超时（nginx proxy_timeout 10s）对心跳 30s / 5s 长连接的影响
go run ./test/sessionverify -mode idle -idle-seconds 35s \
  -idle-target console-idle.cma.test:443 -idle-fast-target console-idle.cma.test:8443 \
  "${COMMON[@]}" -timeout 120s -out "$RESULTS/t0-06-idle.json" 2>&1 | tee "$RESULTS/t0-06-idle.log"
