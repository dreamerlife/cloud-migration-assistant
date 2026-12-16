#!/usr/bin/env bash
# 安装前环境检查 + 加载镜像 + 启动
set -euo pipefail
command -v docker >/dev/null || { echo '需要 Docker'; exit 1; }
[ "$(nproc)" -ge 8 ] || echo 'CPU 少于 8 核'
for f in images/*.tar; do docker load -i "$f"; done
[ -f .env ] || cp .env.example .env
# MinIO 镜像以非 root（UID 65532）运行，数据目录须归该用户（ADR-15）
mkdir -p data/minio && chown -R 65532:65532 data/minio

# 数据库应用账号（任务 #14 收尾）：应用使用非超级用户表属主（默认 cma_app），
# 超级用户 cma 只用于初始化、运维与备份恢复。先启动 PostgreSQL 并执行幂等脚本：
# 新库由入口脚本创建角色与 schema；既有数据卷升级时把既有对象所有权转给应用账号。
docker compose up -d postgres
ready=0
for _ in $(seq 1 60); do
  if docker compose exec -T postgres pg_isready -U cma -d cma >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
if [ "$ready" -ne 1 ]; then
  echo 'PostgreSQL 未就绪' >&2
  exit 1
fi
docker compose exec -T postgres sh /docker-entrypoint-initdb.d/01-app-role.sh

# 节点 CA（T1-08）：生产环境禁用自动生成（application-prod.yml），首次安装时生成并落盘。
# CA 私钥丢失后已注册节点无法续签、只能全部注销重新注册，必须纳入备份。
CA_DIR=data/console/ca
if [ ! -f "$CA_DIR/ca.crt" ] || [ ! -f "$CA_DIR/ca.key" ]; then
  command -v openssl >/dev/null || {
    echo "需要 openssl 生成节点 CA；或手动放置 $CA_DIR/ca.crt 与 $CA_DIR/ca.key 后重试" >&2
    exit 1
  }
  mkdir -p "$CA_DIR"
  openssl ecparam -name prime256v1 -genkey -noout -out "$CA_DIR/ca.key"
  openssl req -new -x509 -key "$CA_DIR/ca.key" -out "$CA_DIR/ca.crt" -days 3650 \
    -subj "/CN=CMA Node CA/O=Cloud Migration Assistant" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
    -addext "keyUsage=critical,keyCertSign,cRLSign"
  chmod 600 "$CA_DIR/ca.key"
  echo "已生成节点 CA：$CA_DIR/ca.crt"
  echo "请立即备份 $CA_DIR/ca.key —— 丢失后已注册节点无法续签，只能全部注销重新注册"
else
  echo "沿用已有节点 CA：$CA_DIR/ca.crt"
fi

docker compose up -d
