#!/usr/bin/env bash
# 下载并校验固定版本的 rclone 预编译包（不提交二进制）。
# 用法：bash deploy/test/t0-09/fetch-rclone.sh [输出目录，默认 /tmp/t0-09-tools]
set -euo pipefail

RCLONE_VERSION="${RCLONE_VERSION:-1.76.1}"
DIR="${1:-/tmp/t0-09-tools}"
BASE="https://github.com/rclone/rclone/releases/download/v${RCLONE_VERSION}"

mkdir -p "$DIR"
cd "$DIR"

if [ ! -f "SHA256SUMS-v${RCLONE_VERSION}" ]; then
  curl --http1.1 -fsSL --retry 3 --max-time 120 -o "SHA256SUMS-v${RCLONE_VERSION}" "${BASE}/SHA256SUMS"
fi

fetch_zip() {
  local name="$1"
  local url="${BASE}/${name}"
  local expected
  expected="$(grep -E "  ${name}\$" "SHA256SUMS-v${RCLONE_VERSION}" | awk '{print $1}')"
  if [ -z "$expected" ]; then
    echo "未在 SHA256SUMS 中找到 ${name}" >&2
    exit 1
  fi
  if [ -f "$name" ] && printf '%s  %s\n' "$expected" "$name" | sha256sum -c - >/dev/null 2>&1; then
    echo "已存在且校验通过：$name"
    return
  fi
  echo "下载 ${url}"
  curl --http1.1 -fsSL --retry 3 --max-time 300 -o "$name" "$url"
  if command -v sha256sum >/dev/null 2>&1; then
    printf '%s  %s\n' "$expected" "$name" | sha256sum -c -
  else
    local actual
    actual="$(shasum -a 256 "$name" | awk '{print $1}')"
    if [ "$actual" != "$expected" ]; then
      echo "SHA256 校验失败：${name} 期望 ${expected}，实际 ${actual}" >&2
      exit 1
    fi
  fi
  rm -rf "${name%.zip}" 2>/dev/null || true
  unzip -o -q "$name"
}

# Linux 版本用于容器内运行（amd64，与迁移执行节点一致）
fetch_zip "rclone-v${RCLONE_VERSION}-linux-amd64.zip"
# 宿主（macOS arm64 / Linux amd64）版本用于本机实验，可选
if [ "$(uname -s)" = "Darwin" ]; then
  fetch_zip "rclone-v${RCLONE_VERSION}-osx-arm64.zip" || true
elif [ "$(uname -s)" = "Linux" ] && [ "$(uname -m)" = "x86_64" ]; then
  :
fi

echo "rclone v${RCLONE_VERSION} 已就绪：${DIR}"
