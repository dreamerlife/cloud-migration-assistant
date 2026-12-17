#!/usr/bin/env bash
# T2-12 测试环境一键启动：构建镜像、生成密钥与清单、创建网络、启动 Linux 池/跳板机并启动连接夹具。
# 不进入生产 compose；默认 60 台直连 + 10 台经二级跳板机（共 70 台 Linux 容器）。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
STATE="${TESTLAB_STATE_DIR:-$DIR/state}"
IMAGE="${TESTLAB_IMAGE:-cma-testlab-linux:local}"
DIRECT="${TESTLAB_DIRECT_HOSTS:-60}"
JUMP="${TESTLAB_JUMP_HOSTS:-10}"
EDGE_NET="${TESTLAB_EDGE_NETWORK:-cma-testlab-edge}"
INNER_NET="${TESTLAB_INNER_NETWORK:-cma-testlab-inner}"
EDGE_SUBNET="${TESTLAB_EDGE_SUBNET:-172.30.0.0/24}"
INNER_SUBNET="${TESTLAB_INNER_SUBNET:-172.31.0.0/24}"

if ! command -v docker >/dev/null 2>&1; then
  echo "未找到 docker" >&2
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "Docker 守护进程未运行" >&2
  exit 1
fi
if [ -n "$(docker ps -aq --filter label=cma.testlab=1)" ]; then
  echo "测试环境已有容器在运行；请先执行 down.sh，或用 rebuild.sh 一键重建" >&2
  exit 1
fi
if docker network inspect "$EDGE_NET" >/dev/null 2>&1 || docker network inspect "$INNER_NET" >/dev/null 2>&1; then
  echo "测试网络已存在（$EDGE_NET / $INNER_NET）；请先执行 down.sh" >&2
  exit 1
fi

mkdir -p "$STATE/keys"
for key in host jump1 jump2; do
  if [ ! -f "$STATE/keys/$key.key" ]; then
    ssh-keygen -q -t ed25519 -N '' -C "cma-testlab-$key" -f "$STATE/keys/$key.key"
    chmod 600 "$STATE/keys/$key.key"
  fi
done

echo "构建测试主机镜像 $IMAGE ..."
docker build --quiet --tag "$IMAGE" --file "$DIR/image/Dockerfile" "$DIR/image" >/dev/null

docker network create --driver bridge --subnet "$EDGE_SUBNET" --label cma.testlab=1 "$EDGE_NET" >/dev/null
docker network create --driver bridge --internal --subnet "$INNER_SUBNET" --label cma.testlab=1 "$INNER_NET" >/dev/null

python3 "$DIR/lib/plan.py" generate \
  --state-dir "$STATE" \
  --direct "$DIRECT" \
  --jump "$JUMP" \
  --edge-subnet "$EDGE_SUBNET" \
  --inner-subnet "$INNER_SUBNET" \
  --edge-network "$EDGE_NET" \
  --inner-network "$INNER_NET" \
  --image "$IMAGE"

start_container() {
  local name=$1 role=$2 key=$3 network=$4 ip=$5 host_port=$6
  local args=(
    --detach
    --name "$name"
    --hostname "$name"
    --label cma.testlab=1
    --label "cma.testlab.role=$role"
    --memory 64m
    --cpus 0.2
    --volume "$STATE/keys/$key.key.pub:/run/testlab/authorized_key:ro"
  )
  if [ "$host_port" != "-" ]; then
    args+=(--publish "127.0.0.1:${host_port}:22")
  fi
  docker run "${args[@]}" --network "$network" --ip "$ip" "$IMAGE" >/dev/null
}

total=0
while IFS=$'\t' read -r name role key edge_ip inner_ip host_port ip; do
  if [ "$name" = "name" ]; then
    continue
  fi
  total=$((total + 1))
  case "$role" in
    jump1)
      start_container "$name" "$role" "$key" "$EDGE_NET" "$edge_ip" "$host_port"
      docker network connect --ip "$inner_ip" "$INNER_NET" "$name"
      ;;
    jump2)
      start_container "$name" "$role" "$key" "$INNER_NET" "$inner_ip" "-"
      ;;
    direct)
      start_container "$name" "$role" "$key" "$EDGE_NET" "$edge_ip" "$host_port"
      ;;
    jump-target)
      start_container "$name" "$role" "$key" "$INNER_NET" "$inner_ip" "-"
      ;;
    *)
      echo "未知容器角色: $role" >&2
      exit 1
      ;;
  esac
done < "$STATE/containers.tsv"

echo "等待 $total 个容器就绪..."
for i in $(seq 1 90); do
  healthy=$(docker ps --filter label=cma.testlab=1 --filter health=healthy -q | wc -l | tr -d ' ')
  if [ "$healthy" = "$total" ]; then
    break
  fi
  if [ "$i" = "90" ]; then
    echo "容器未全部就绪: $healthy/$total；可执行 down.sh 清理后重试" >&2
    exit 1
  fi
  sleep 1
done

python3 "$DIR/lib/start_fixtures.py" --state-dir "$STATE"

echo "测试环境已启动：$total 个容器（Linux $((DIRECT + JUMP)) 台 = 直连 $DIRECT + 经二级跳板 $JUMP）"
echo "清单：$STATE/inventory.json（容器内 SSH 配置：$STATE/ssh_config；宿主机手动调试：$STATE/ssh_config.host）"
echo "验证：bash $DIR/verify.sh"
