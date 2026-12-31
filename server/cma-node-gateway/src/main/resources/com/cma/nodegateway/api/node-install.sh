#!/usr/bin/env bash
# 节点安装与注册脚本：由控制台 GET /api/v1/public/nodes/install.sh 下发。
# 从当前控制台下载同版本的 cma-node，校验 SHA-256 后安装到 /usr/local/bin 并执行注册。
set -euo pipefail

usage() {
  echo "用法：install.sh --token <令牌> --console <控制台地址> --name <节点名称> --mode <collect|migrate> [--grpc-addr <host:port>] [--agent-advertise-addr <host:port>] [--agent-install-insecure] [--config <路径>] [--data-dir <目录>] [--proxy <代理>] [--insecure]" >&2
}

require_value() {
  if [ "$#" -lt 2 ]; then
    echo "缺少参数值：$1" >&2
    usage
    exit 2
  fi
}

TOKEN=""
CONSOLE=""
GRPC_ADDR=""
AGENT_ADVERTISE_ADDR=""
AGENT_INSTALL_INSECURE=0
NAME=""
MODE="collect"
CONFIG="/etc/cma/node.yaml"
DATA_DIR="/var/lib/cma"
PROXY=""
INSECURE=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    --token)
      require_value "$@"
      TOKEN="$2"
      shift 2
      ;;
    --console)
      require_value "$@"
      CONSOLE="$2"
      shift 2
      ;;
    --grpc-addr)
      require_value "$@"
      GRPC_ADDR="$2"
      shift 2
      ;;
    --agent-advertise-addr)
      require_value "$@"
      AGENT_ADVERTISE_ADDR="$2"
      shift 2
      ;;
    --agent-install-insecure)
      AGENT_INSTALL_INSECURE=1
      shift
      ;;
    --name)
      require_value "$@"
      NAME="$2"
      shift 2
      ;;
    --mode)
      require_value "$@"
      MODE="$2"
      shift 2
      ;;
    --config)
      require_value "$@"
      CONFIG="$2"
      shift 2
      ;;
    --data-dir)
      require_value "$@"
      DATA_DIR="$2"
      shift 2
      ;;
    --proxy)
      require_value "$@"
      PROXY="$2"
      shift 2
      ;;
    --insecure)
      INSECURE=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "未知参数：$1" >&2
      usage
      exit 2
      ;;
  esac
done

[ -n "$TOKEN" ] || { echo "缺少 --token" >&2; usage; exit 2; }
[ -n "$CONSOLE" ] || { echo "缺少 --console" >&2; usage; exit 2; }
[ -n "$NAME" ] || { echo "缺少 --name" >&2; usage; exit 2; }
case "$MODE" in
  collect|migrate) ;;
  *) echo "--mode 取值为 collect 或 migrate" >&2; usage; exit 2 ;;
esac

case "$CONSOLE" in
  http://*|https://*) ;;
  *) CONSOLE="https://$CONSOLE" ;;
esac

if [ "$(uname -s)" != "Linux" ]; then
  echo "仅支持 Linux 节点（当前系统：$(uname -s)）" >&2
  exit 1
fi
case "$(uname -m)" in
  x86_64|amd64) ARCH="amd64" ;;
  aarch64|arm64) ARCH="arm64" ;;
  *) echo "不支持的处理器架构：$(uname -m)" >&2; exit 1 ;;
esac

command -v curl >/dev/null 2>&1 || { echo "需要 curl" >&2; exit 1; }
if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
  echo "需要 sha256sum 或 shasum" >&2
  exit 1
fi
if [ "$INSECURE" -eq 1 ]; then
  echo "警告：已跳过控制台与节点程序下载的证书校验，仅用于自签证书的私有化部署" >&2
fi

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

BASE="${CONSOLE%/}/api/v1/public/nodes"
BIN_URL="$BASE/bin/cma-node-linux-$ARCH"
CURL_OPTS=(-fsSL)
if [ "$INSECURE" -eq 1 ]; then
  CURL_OPTS+=(-k)
fi
if [ -n "$PROXY" ]; then
  CURL_OPTS+=(-x "$PROXY")
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

if ! curl "${CURL_OPTS[@]}" "$BIN_URL" -o "$TMP_DIR/cma-node"; then
  echo "下载节点程序失败：$BIN_URL" >&2
  exit 1
fi
if ! EXPECTED="$(curl "${CURL_OPTS[@]}" "$BIN_URL.sha256")"; then
  echo "下载校验和失败：$BIN_URL.sha256" >&2
  exit 1
fi
EXPECTED="$(printf '%s\n' "$EXPECTED" | awk '{print $1}')"
if ! [[ "$EXPECTED" =~ ^[0-9a-f]{64}$ ]]; then
  echo "校验和格式无效" >&2
  exit 1
fi
ACTUAL="$(sha256_of "$TMP_DIR/cma-node")"
if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "节点程序校验失败（SHA-256 不匹配）" >&2
  exit 1
fi

as_root() {
  if [ "$(id -u)" -eq 0 ]; then
    "$@"
  else
    sudo "$@"
  fi
}

if [ "$(id -u)" -ne 0 ] && ! command -v sudo >/dev/null 2>&1; then
  echo "需要 root 权限或 sudo" >&2
  exit 1
fi

INSTALL_DIR="${CMA_NODE_INSTALL_DIR:-/usr/local/bin}"
if [ ! -d "$INSTALL_DIR" ]; then
  as_root mkdir -p "$INSTALL_DIR"
fi
as_root install -m 0755 "$TMP_DIR/cma-node" "$INSTALL_DIR/cma-node"

REGISTER_ARGS=(register --mode "$MODE" --token "$TOKEN" --console "$CONSOLE" --name "$NAME" --config "$CONFIG" --data-dir "$DATA_DIR")
if [ -n "$GRPC_ADDR" ]; then
  REGISTER_ARGS+=(--grpc-addr "$GRPC_ADDR")
fi
if [ "$MODE" = collect ] && [ "$AGENT_INSTALL_INSECURE" -eq 1 ]; then
  REGISTER_ARGS+=(--agent-install-insecure)
fi
if [ "$MODE" = collect ] && [ -n "$AGENT_ADVERTISE_ADDR" ]; then
  REGISTER_ARGS+=(--agent-advertise-addr "$AGENT_ADVERTISE_ADDR")
fi
if [ -n "$PROXY" ]; then
  REGISTER_ARGS+=(--proxy "$PROXY")
fi
if [ "$INSECURE" -eq 1 ]; then
  REGISTER_ARGS+=(--insecure)
fi
as_root "$INSTALL_DIR/cma-node" "${REGISTER_ARGS[@]}"

NODE_BIN="$INSTALL_DIR/cma-node"
if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  UNIT_FILE="$TMP_DIR/cma-node.service"
  cat > "$UNIT_FILE" <<EOF
[Unit]
Description=Cloud Migration Assistant Node
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=$NODE_BIN --mode $MODE --config $CONFIG
Restart=always
RestartSec=5
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF
  as_root install -m 0644 "$UNIT_FILE" /etc/systemd/system/cma-node.service
  as_root systemctl daemon-reload
  as_root systemctl enable cma-node.service >/dev/null
  as_root systemctl restart cma-node.service
  echo "已安装并启动 systemd 服务 cma-node.service（日志：journalctl -u cma-node -f）"
else
  echo "未检测到 systemd，请手动启动节点：$NODE_BIN --mode $MODE --config $CONFIG"
fi
