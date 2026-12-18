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
