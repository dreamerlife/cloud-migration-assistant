#!/usr/bin/env bash
# 安装前环境检查 + 加载镜像 + 启动
set -euo pipefail
command -v docker >/dev/null || { echo '需要 Docker'; exit 1; }
[ "$(nproc)" -ge 8 ] || echo 'CPU 少于 8 核'
for f in images/*.tar; do docker load -i "$f"; done
[ -f .env ] || cp .env.example .env
# MinIO 镜像以非 root（UID 65532）运行，数据目录须归该用户（ADR-15）
mkdir -p data/minio && chown -R 65532:65532 data/minio
docker compose up -d
