#!/usr/bin/env bash
# 应用主机部署脚本（由 GitHub Actions 经 SSM 调用，也可手动执行）
# 用法：bash /opt/cma/deploy-app.sh <完整 commit SHA>
# 行为：更新 .env 的 CMA_VERSION -> 拉取 GHCR 镜像 -> 启动 -> 健康检查 -> 失败自动回滚上一版本
set -euo pipefail
APP_DIR=/opt/cma
TAG="${1:?usage: deploy-app.sh <image-tag>}"
LOG=/var/log/cma-deploy.log
exec > >(tee -a "$LOG") 2>&1

[[ "$TAG" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "invalid image tag: $TAG" >&2; exit 1; }
cd "$APP_DIR"
[ -f .env ] || { echo "missing .env in $APP_DIR" >&2; exit 1; }
[ -f docker-compose.app.yml ] || { echo "missing docker-compose.app.yml in $APP_DIR" >&2; exit 1; }
chmod 600 .env 2>/dev/null || true

dc() { docker compose -f "$APP_DIR/docker-compose.app.yml" "$@"; }
PREV_TAG=$(grep -E '^CMA_VERSION=' .env | tail -1 | cut -d= -f2- || true)
echo "[cma] deploy app start tag=${TAG} previous=${PREV_TAG:-none} at $(date -Is)"
cp .env .env.prev && chmod 600 .env.prev

set_tag() {
  if grep -q '^CMA_VERSION=' .env; then
    sed -i "s/^CMA_VERSION=.*/CMA_VERSION=${1}/" .env
  else
    printf '\nCMA_VERSION=%s\n' "$1" >> .env
  fi
}
env_get() {
  grep -E "^${1}=" .env | tail -1 | cut -d= -f2- || true
}
set_env() {
  local key="$1" value="$2"
  if grep -q "^${key}=" .env; then
    sed -i "s|^${key}=.*|${key}=${value}|" .env
  else
    printf '%s=%s\n' "$key" "$value" >> .env
  fi
}
imds() {
  local token
  token=$(curl -fsS --max-time 2 -X PUT -H 'X-aws-ec2-metadata-token-ttl-seconds: 60' \
    http://169.254.169.254/latest/api/token 2>/dev/null || true)
  if [ -n "$token" ]; then
    curl -fsS --max-time 2 -H "X-aws-ec2-metadata-token: $token" \
      "http://169.254.169.254/latest/meta-data/$1" 2>/dev/null || true
  else
    curl -fsS --max-time 2 "http://169.254.169.254/latest/meta-data/$1" 2>/dev/null || true
  fi
}

# 节点 gRPC 必须启用 mTLS（ADR-09）：用节点 CA 签发服务端证书并写入 certs/node-tls，
# SAN 覆盖 CMA_NODE_PUBLIC_GRPC_ADDR 与 EC2 公/私网地址，同时打开 GRPC_TLS_ENABLED。
ensure_node_tls() {
  local ca_crt="$APP_DIR/data/console/ca/ca.crt"
  local ca_key="$APP_DIR/data/console/ca/ca.key"
  local tls_dir="$APP_DIR/certs/node-tls"
  if [ ! -f "$ca_crt" ] || [ ! -f "$ca_key" ]; then
    echo "[cma] node CA missing ($ca_crt / $ca_key); cannot enable node mTLS" >&2
    exit 1
  fi
  command -v openssl >/dev/null 2>&1 || { echo "[cma] openssl is required for node mTLS" >&2; exit 1; }

  local grpc_addr public_dns public_ip local_ip
  grpc_addr=$(env_get CMA_NODE_PUBLIC_GRPC_ADDR)
  public_dns=$(imds public-hostname)
  public_ip=$(imds public-ipv4)
  local_ip=$(imds local-ipv4)

  local grpc_host=""
  if [ -n "$grpc_addr" ]; then
    if [[ "$grpc_addr" == \[* ]]; then
      grpc_host="${grpc_addr#\[}"
      grpc_host="${grpc_host%%\]*}"
    elif [[ "$grpc_addr" == *:* ]]; then
      grpc_host="${grpc_addr%:*}"
    else
      grpc_host="$grpc_addr"
    fi
  fi
  if [ -z "$grpc_addr" ] && [ -n "${public_ip:-${public_dns:-}}" ]; then
    grpc_addr="${public_ip:-$public_dns}:9090"
    set_env CMA_NODE_PUBLIC_GRPC_ADDR "$grpc_addr"
    echo "[cma] set CMA_NODE_PUBLIC_GRPC_ADDR=${grpc_addr}"
  fi

  local san_items="" cn=""
  add_san() {
    local value="${1:-}" entry
    [ -n "$value" ] || return 0
    case "$value" in
      *[!0-9.]*) entry="DNS:$value" ;;
      *) entry="IP:$value" ;;
    esac
    case "$value" in
      *:*) entry="IP:$value" ;;
    esac
    case ",$san_items," in
      *",$entry,"*) return 0 ;;
    esac
    if [ -z "$san_items" ]; then san_items="$entry"; else san_items="$san_items,$entry"; fi
    if [ -z "$cn" ]; then cn="$value"; fi
  }
  add_san "$grpc_host"
  add_san "$public_dns"
  add_san "$public_ip"
  add_san "$local_ip"
  add_san "localhost"
  add_san "127.0.0.1"
  [ -n "$san_items" ] || { echo "[cma] no SAN candidates for node TLS" >&2; exit 1; }

  local work
  work=$(mktemp -d)
  mkdir -p "$tls_dir"
  chmod 700 "$tls_dir"
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$work/tls.key" >/dev/null 2>&1
  chmod 600 "$work/tls.key"
  openssl req -new -key "$work/tls.key" -subj "/CN=${cn}" -out "$work/tls.csr" >/dev/null 2>&1
  {
    echo "subjectAltName=${san_items}"
    echo "extendedKeyUsage=serverAuth"
  } > "$work/tls.ext"
  openssl x509 -req -in "$work/tls.csr" -CA "$ca_crt" -CAkey "$ca_key" -CAcreateserial \
    -out "$work/tls.crt" -days 3650 -sha256 -extfile "$work/tls.ext" >/dev/null 2>&1
  cp "$work/tls.crt" "$tls_dir/tls.crt"
  cp "$work/tls.key" "$tls_dir/tls.key"
  cp "$ca_crt" "$tls_dir/ca.crt"
  chmod 644 "$tls_dir/tls.crt" "$tls_dir/ca.crt"
  chmod 600 "$tls_dir/tls.key"
  rm -rf "$work"

  set_env GRPC_TLS_ENABLED true
  set_env GRPC_TLS_CERT /etc/cma/node-tls/tls.crt
  set_env GRPC_TLS_KEY /etc/cma/node-tls/tls.key
  set_env GRPC_TLS_CA /etc/cma/node-tls/ca.crt
  echo "[cma] node mTLS enabled: grpc_addr=${grpc_addr:-none} sans=${san_items}"
}

# Agent 一键安装命令的默认控制台地址：未显式配置时按 EC2 公网域名（无则公网 IP）补齐，
# 目标主机访问控制台走 HTTPS 443（证书 SAN 已覆盖公网域名/IP）。
ensure_agent_defaults() {
  local console_url public_dns public_ip host
  console_url=$(env_get CMA_AGENT_DEFAULT_CONSOLE_URL)
  if [ -n "$console_url" ]; then
    return 0
  fi
  public_dns=$(imds public-hostname)
  public_ip=$(imds public-ipv4)
  host="${public_dns:-$public_ip}"
  [ -n "$host" ] || return 0
  console_url="https://${host}"
  set_env CMA_AGENT_DEFAULT_CONSOLE_URL "$console_url"
  echo "[cma] set CMA_AGENT_DEFAULT_CONSOLE_URL=${console_url}"
}

ensure_node_tls
ensure_agent_defaults
restore_previous() {
  if [ -n "${PREV_TAG:-}" ]; then
    set_tag "$PREV_TAG"
    dc up -d --remove-orphans || true
  fi
}

set_tag "$TAG"

if ! dc pull console web; then
  echo "[cma] pull images failed, restoring previous version"
  restore_previous
  exit 1
fi

if ! dc up -d --remove-orphans; then
  echo "[cma] compose up failed, restoring previous version"
  restore_previous
  exit 1
fi

ok=0
code=""
for _ in $(seq 1 90); do
  if dc logs --tail=300 console 2>/dev/null | grep -q "Started CmaApplication"; then
    code=$(curl -sk -o /dev/null -w '%{http_code}' https://localhost/ || true)
    if [ "$code" = "200" ] || [ "$code" = "304" ]; then
      ok=1
      break
    fi
  fi
  sleep 2
done

if [ "$ok" -ne 1 ]; then
  echo "[cma] health check failed (https=${code:-none}); console logs:"
  dc logs --tail=120 console || true
  restore_previous
  rm -f .env.prev
  exit 1
fi

rm -f .env.prev
docker image prune -f >/dev/null 2>&1 || true
echo "[cma] deploy app success tag=${TAG} https=${code} at $(date -Is)"
