#!/usr/bin/env bash
# 私有化离线包：导出镜像 + compose + 安装脚本 + 规格目录更新包
set -euo pipefail
VER=${1:?version}
OUT=dist/cma-offline-$VER
mkdir -p "$OUT/images"
for i in console web node-collect node-migrate; do docker save "cma/$i:$VER" -o "$OUT/images/$i.tar"; done
# MinIO 为自建镜像（ADR-15），版本以 deploy/images/minio/VERSION 为准
MINIO_IMAGE="ghcr.io/dreamerlife/minio:$(tr -d '[:space:]' < ../images/minio/VERSION)"
docker pull "$MINIO_IMAGE"
docker save postgres:15 redis:7 "$MINIO_IMAGE" -o "$OUT/images/infra.tar"
cp ../compose/docker-compose.yml ../compose/.env.example install.sh "$OUT/"
cp -R ../compose/initdb "$OUT/"
tar -czf "$OUT.tar.gz" -C dist "$(basename "$OUT")"
