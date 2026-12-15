#!/usr/bin/env bash
# 启动 T0-06 验证环境并等待控制台 gRPC 可用。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../../.." && pwd)"
cd "$DIR"

bash ./gen-certs.sh

if ! ls "$REPO"/server/cma-app/target/cma-app-*.jar >/dev/null 2>&1; then
  (cd "$REPO/server" && mvn -B -q -pl cma-app -am package -DskipTests)
fi
if ! docker image inspect cma-t006-console:local >/dev/null 2>&1 || [ "${REBUILD_CONSOLE:-0}" = "1" ]; then
  docker build -f "$REPO/server/Dockerfile" -t cma-t006-console:local "$REPO/server"
fi

docker compose -p cma-t006 -f docker-compose.yml up -d

(cd "$REPO/node" && go run ./test/sessionverify -mode probe \
  -target console.cma.test:443 -proxy http://127.0.0.1:18888 \
  -cert "$DIR/certs/client.crt" -key "$DIR/certs/client.key" -ca "$DIR/certs/ca.crt" \
  -timeout 120s)
