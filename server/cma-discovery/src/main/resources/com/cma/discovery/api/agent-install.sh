#!/usr/bin/env bash
# Agent 一键安装脚本：由控制台 GET /api/v1/public/agents/install.sh 下发。
# 从当前控制台下载同版本的 cma-agent，校验 SHA-256 后安装到 /usr/local/bin，保存安装令牌并配置 systemd 服务。
set -euo pipefail

usage() {
  echo "用法：install.sh --token <安装令牌> --server <采集节点地址 host:8443> --console <控制台地址> [--host-ip <主机 IP>] [--work-dir <目录>] [--config-dir <目录>] [--proxy <代理>] [--insecure]" >&2
}

require_value() {
  if [ "$#" -lt 2 ]; then
    echo "缺少参数值：$1" >&2
    usage
    exit 2
  fi
}

TOKEN=""
SERVER=""
CONSOLE=""
HOST_IP=""
WORK_DIR="/var/lib/cma-agent"
CONFIG_DIR="/etc/cma-agent"
PROXY=""
INSECURE=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    --token)
      require_value "$@"
      TOKEN="$2"
      shift 2
      ;;
    --server)
      require_value "$@"
      SERVER="$2"
      shift 2
      ;;
    --console)
      require_value "$@"
      CONSOLE="$2"
      shift 2
      ;;
    --host-ip)
      require_value "$@"
      HOST_IP="$2"
      shift 2
      ;;
    --work-dir)
      require_value "$@"
      WORK_DIR="$2"
      shift 2
      ;;
    --config-dir)
      require_value "$@"
      CONFIG_DIR="$2"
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
[ -n "$SERVER" ] || { echo "缺少 --server" >&2; usage; exit 2; }
[ -n "$CONSOLE" ] || { echo "缺少 --console" >&2; usage; exit 2; }
case "$TOKEN" in
  *[!A-Za-z0-9._-]*) echo "--token 格式无效" >&2; exit 2 ;;
esac
case "$SERVER" in
  *[!A-Za-z0-9.:_-]*) echo "--server 格式无效" >&2; exit 2 ;;
esac

case "$CONSOLE" in
  http://*|https://*) ;;
  *) CONSOLE="https://$CONSOLE" ;;
esac

if [ "$(uname -s)" != "Linux" ]; then
  echo "仅支持 Linux（当前系统：$(uname -s)）" >&2
  exit 1
fi
case "$(uname -m)" in
  x86_64|amd64) ARCH="amd64" ;;
  aarch64|arm64) ARCH="arm64" ;;
  *) echo "不支持的处理器架构：$(uname -m)" >&2; exit 1 ;;
esac

if [ -z "$HOST_IP" ]; then
  HOST_IP="$(hostname -I 2>/dev/null | awk '{print $1}')" || HOST_IP=""
fi
if [ -z "$HOST_IP" ] && command -v ip >/dev/null 2>&1; then
  HOST_IP="$(ip -4 -o addr show scope global 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -n1)"
fi
if [ -z "$HOST_IP" ]; then
  echo "无法自动探测本机 IP，请使用 --host-ip 指定主机的可达 IP" >&2
  exit 2
fi
case "$HOST_IP" in
  *[!0-9A-Fa-f:.]*) echo "--host-ip 格式无效" >&2; exit 2 ;;
esac

command -v curl >/dev/null 2>&1 || { echo "需要 curl" >&2; exit 1; }
if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
  echo "需要 sha256sum 或 shasum" >&2
  exit 1
fi
if [ "$INSECURE" -eq 1 ]; then
  echo "警告：已跳过控制台与 Agent 程序下载的证书校验，仅用于自签证书的私有化部署" >&2
fi

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

BASE="${CONSOLE%/}/api/v1/public/agents"
BIN_URL="$BASE/bin/cma-agent-linux-$ARCH"
CA_URL="$BASE/ca.crt"
CURL_OPTS=(-fsSL)
if [ "$INSECURE" -eq 1 ]; then
  CURL_OPTS+=(-k)
fi
if [ -n "$PROXY" ]; then
  CURL_OPTS+=(-x "$PROXY")
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

if ! curl "${CURL_OPTS[@]}" "$BIN_URL" -o "$TMP_DIR/cma-agent"; then
  echo "下载 Agent 程序失败：$BIN_URL" >&2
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
ACTUAL="$(sha256_of "$TMP_DIR/cma-agent")"
if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "Agent 程序校验失败（SHA-256 不匹配）" >&2
  exit 1
fi
if ! curl "${CURL_OPTS[@]}" "$CA_URL" -o "$TMP_DIR/ca.crt"; then
  echo "下载控制台 CA 证书失败：$CA_URL" >&2
  exit 1
fi
if ! grep -q "BEGIN CERTIFICATE" "$TMP_DIR/ca.crt"; then
  echo "CA 证书格式无效" >&2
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

INSTALL_DIR="${CMA_AGENT_INSTALL_DIR:-/usr/local/bin}"
# 自定义目录只能是新建或由本安装器管理的专属目录。
prepare_agent_dir() {
  local dir="$1" kind="$2" standard="$3"
  if [[ "$dir" != /* || "$dir" == / || "$dir" == */ || "$dir" == *//* || "/$dir/" == */../* || "/$dir/" == */./* ]] || as_root test -L "$dir"; then
    echo "Agent 目录无效" >&2
    exit 2
  fi
  if as_root test -d "$dir" && [ "$dir" != "$standard" ]; then
    if ! as_root test -f "$dir/.cma-agent" || [ "$(as_root cat "$dir/.cma-agent")" != "$kind" ]; then
      echo "请指定 Agent 专属目录" >&2
      exit 2
    fi
  fi
  as_root mkdir -p "$dir"
  printf '%s\n' "$kind" > "$TMP_DIR/marker"
  as_root install -m 0600 "$TMP_DIR/marker" "$dir/.cma-agent"
}
[ "$CONFIG_DIR" != "$WORK_DIR" ] || { echo "配置目录与工作目录不能相同" >&2; exit 2; }
prepare_agent_dir "$CONFIG_DIR" config /etc/cma-agent
prepare_agent_dir "$WORK_DIR" work /var/lib/cma-agent
as_root mkdir -p "$INSTALL_DIR"
as_root install -m 0755 "$TMP_DIR/cma-agent" "$INSTALL_DIR/cma-agent"
as_root chmod 0700 "$CONFIG_DIR"
TOKEN_FILE="$CONFIG_DIR/token"
umask 077
printf '%s\n' "$TOKEN" > "$TMP_DIR/token"
as_root install -m 0600 "$TMP_DIR/token" "$TOKEN_FILE"
CA_FILE="$CONFIG_DIR/ca.crt"
as_root install -m 0644 "$TMP_DIR/ca.crt" "$CA_FILE"

AGENT_BIN="$INSTALL_DIR/cma-agent"
AGENT_TLS_ARGS="--tls --tls-ca $CA_FILE --tls-cert $CONFIG_DIR/agent.crt --tls-key $CONFIG_DIR/agent.key"
if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then
  UNIT_FILE="$TMP_DIR/cma-agent.service"
  cat > "$UNIT_FILE" <<EOF
[Unit]
Description=Cloud Migration Assistant Agent
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=$AGENT_BIN --collector $SERVER $AGENT_TLS_ARGS --host-ip $HOST_IP --token-file $TOKEN_FILE --work-dir $WORK_DIR --config-dir $CONFIG_DIR --service-unit /etc/systemd/system/cma-agent.service
Restart=on-failure
RestartSec=5
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF
  as_root install -m 0644 "$UNIT_FILE" /etc/systemd/system/cma-agent.service
  as_root systemctl daemon-reload
  as_root systemctl enable cma-agent.service >/dev/null
  as_root systemctl restart cma-agent.service
  echo "已安装并启动 systemd 服务 cma-agent.service（日志：journalctl -u cma-agent -f）"
else
  echo "未检测到 systemd，请手动启动 Agent：$AGENT_BIN --collector $SERVER $AGENT_TLS_ARGS --host-ip $HOST_IP --token-file $TOKEN_FILE --work-dir $WORK_DIR --config-dir $CONFIG_DIR"
fi
