#!/usr/bin/env bash
# 私有化离线包：导出镜像 + compose + 安装脚本 + 规格目录更新包
set -euo pipefail
VER=${1:?version}
OUT=dist/cma-offline-$VER
mkdir -p $OUT/images
for i in console web node-collect node-migrate; do docker save cma/$i:$VER -o $OUT/images/$i.tar; done
docker save postgres:15 redis:7 minio/minio -o $OUT/images/infra.tar
cp ../compose/docker-compose.yml ../compose/.env.example install.sh $OUT/
tar -czf $OUT.tar.gz -C dist $(basename $OUT)
