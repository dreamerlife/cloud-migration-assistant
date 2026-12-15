#!/usr/bin/env bash
# 重新编译 T0-07 eBPF CO-RE 程序：node/internal/collectors/agent/agent_sock.bpf.c -> agent_sock.o。
# 需要 Docker；使用临时 clang 镜像（Debian clang 19）执行 clang -target bpf。
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
SRC="$ROOT/node/internal/collectors/agent/agent_sock.bpf.c"
OUT="$ROOT/node/internal/collectors/agent/agent_sock.o"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

cp "$SRC" "$TMP/agent_sock.bpf.c"
cat > "$TMP/Dockerfile" <<'DOCKERFILE'
FROM golang:1.26
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends clang && rm -rf /var/lib/apt/lists/*
DOCKERFILE

docker build -q -t cma-t007-bpf-builder "$TMP" >/dev/null
docker run --rm -v "$TMP:/src" cma-t007-bpf-builder sh -c \
  'clang -O2 -g -target bpf -Wall -Werror -c /src/agent_sock.bpf.c -o /src/agent_sock.o'
cp "$TMP/agent_sock.o" "$OUT"
echo "built $OUT ($(wc -c < "$OUT") bytes)"
