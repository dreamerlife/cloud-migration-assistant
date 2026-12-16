#!/usr/bin/env bash
# 开发环境检查（T0-01）：make dev-check
# 检查 JDK 21、Maven、Go、Node.js、Docker、protoc 及 Go 插件版本。
# 任一项不满足时退出码为 1；警告项不影响退出码。
# 兼容 macOS 自带 bash 3.2。

set -u

REQ_JAVA_MAJOR=21
MIN_MAVEN=3.9.0
MIN_GO=1.26.0
MIN_NODE=22.0.0
MIN_PROTOC=21.0     # protoc 3.21.x 记为 21，22 起版本号不再带 "3." 前缀
MIN_DOCKER=24.0.0

fails=0
warns=0

if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
  C_OK=$'\033[32m'; C_BAD=$'\033[31m'; C_WARN=$'\033[33m'; C_END=$'\033[0m'
else
  C_OK=''; C_BAD=''; C_WARN=''; C_END=''
fi

ok()   { printf '%s[ OK ]%s %-20s %s\n' "$C_OK" "$C_END" "$1" "$2"; }
bad()  { printf '%s[FAIL]%s %-20s %s\n' "$C_BAD" "$C_END" "$1" "$2"; fails=$((fails + 1)); }
warn() { printf '%s[WARN]%s %-20s %s\n' "$C_WARN" "$C_END" "$1" "$2"; warns=$((warns + 1)); }
hint() { printf '       %s\n' "$1"; }

has() { command -v "$1" >/dev/null 2>&1; }

# with_timeout <秒> <命令...>：防止命令卡住；macOS 没有 timeout，借用 perl 的 alarm，无 perl 时直接执行
with_timeout() {
  local secs=$1
  shift
  if has perl; then
    perl -e 'alarm shift; exec @ARGV' "$secs" "$@"
  else
    "$@"
  fi
}

# 从输入中取第一个形如 1.2.3 的版本号
extract() { grep -Eo '[0-9]+(\.[0-9]+)*' | head -n 1; }

# ver_ge A B：A >= B 时返回 0（按点分数字比较，最多三段）
ver_ge() {
  local a b i x y
  IFS=. read -r -a a <<<"$1"
  IFS=. read -r -a b <<<"$2"
  for i in 0 1 2; do
    x=${a[$i]:-0}; y=${b[$i]:-0}
    x=${x%%[!0-9]*}; y=${y%%[!0-9]*}
    x=${x:-0}; y=${y:-0}
    if [ "$x" -gt "$y" ]; then return 0; fi
    if [ "$x" -lt "$y" ]; then return 1; fi
  done
  return 0
}

# Java 主版本：1.8.0 -> 8，21.0.5 -> 21
java_major() {
  local v=$1 major
  major=${v%%.*}
  if [ "$major" = "1" ]; then
    v=${v#1.}
    major=${v%%.*}
  fi
  printf '%s' "$major"
}

JAVA_HINT='安装 Temurin 21 并按 README「环境配置」设置 JAVA_HOME 与 PATH'

check_java() {
  local v m
  if ! has java; then
    bad java "未找到"; hint "$JAVA_HINT"; return
  fi
  v=$(java -version 2>&1 | head -n 1 | extract)
  m=$(java_major "${v:-0}")
  if [ "$m" = "$REQ_JAVA_MAJOR" ]; then
    ok java "$v"
  else
    bad java "${v:-无法识别}（需要 JDK ${REQ_JAVA_MAJOR}）"; hint "$JAVA_HINT"
  fi

  if [ -z "${JAVA_HOME:-}" ]; then
    warn JAVA_HOME "未设置（Maven 与 IDE 可能选错 JDK）"; hint "$JAVA_HINT"
  elif [ ! -x "$JAVA_HOME/bin/java" ]; then
    bad JAVA_HOME "$JAVA_HOME/bin/java 不存在"; hint "$JAVA_HINT"
  else
    v=$("$JAVA_HOME/bin/java" -version 2>&1 | head -n 1 | extract)
    m=$(java_major "${v:-0}")
    if [ "$m" = "$REQ_JAVA_MAJOR" ]; then
      ok JAVA_HOME "$JAVA_HOME"
    else
      bad JAVA_HOME "指向 JDK ${v:-无法识别}（需要 ${REQ_JAVA_MAJOR}）"; hint "$JAVA_HINT"
    fi
  fi
}

check_maven() {
  local out v jv m
  if ! has mvn; then
    bad maven "未找到"; hint "macOS：brew install maven；需要 >= $MIN_MAVEN"; return
  fi
  out=$(mvn -v 2>&1)
  v=$(printf '%s\n' "$out" | grep -i 'Apache Maven' | head -n 1 | extract)
  if [ -n "$v" ] && ver_ge "$v" "$MIN_MAVEN"; then
    ok maven "$v"
  else
    bad maven "${v:-无法识别}（需要 >= ${MIN_MAVEN}）"
  fi
  jv=$(printf '%s\n' "$out" | grep -i 'Java version' | head -n 1 | extract)
  m=$(java_major "${jv:-0}")
  if [ "$m" = "$REQ_JAVA_MAJOR" ]; then
    ok "maven -> java" "$jv"
  else
    bad "maven -> java" "Maven 使用 JDK ${jv:-无法识别}（需要 ${REQ_JAVA_MAJOR}）"; hint "$JAVA_HINT"
  fi
}

check_go() {
  local v
  if ! has go; then
    bad go "未找到"; hint "macOS：brew install go；需要 >= $MIN_GO"; return
  fi
  v=$(go version 2>&1 | head -n 1 | sed 's/^go version go//' | extract)
  if [ -n "$v" ] && ver_ge "$v" "$MIN_GO"; then
    ok go "$v"
  else
    bad go "${v:-无法识别}（需要 >= ${MIN_GO}）"
  fi
}

check_node() {
  local v
  if ! has node; then
    bad node "未找到"; hint "macOS：brew install node@20；需要 >= $MIN_NODE"; return
  fi
  v=$(node -v 2>&1 | head -n 1 | extract)
  if [ -n "$v" ] && ver_ge "$v" "$MIN_NODE"; then
    ok node "$v"
  else
    bad node "${v:-无法识别}（需要 >= ${MIN_NODE}）"
  fi
  if has npm; then
    v=$(npm -v 2>&1 | head -n 1 | extract)
    if [ -n "$v" ]; then ok npm "$v"; else bad npm "存在但无法运行"; fi
  else
    bad npm "未找到"
  fi
}

check_docker() {
  local v
  if ! has docker; then
    bad docker "未找到"; hint "安装 Docker Desktop（或 colima）；依赖服务与集成测试需要"; return
  fi
  v=$(docker --version 2>&1 | head -n 1 | extract)
  if [ -n "$v" ] && ver_ge "$v" "$MIN_DOCKER"; then
    ok docker "$v"
  else
    bad docker "${v:-无法识别}（需要 >= ${MIN_DOCKER}）"
  fi
  if with_timeout 10 docker info >/dev/null 2>&1; then
    ok "docker daemon" "运行中"
  else
    warn "docker daemon" "未运行（make infra 与 Testcontainers 集成测试需要）"
  fi
}

check_protoc() {
  local v eff major rest
  if ! has protoc; then
    bad protoc "未找到"; hint "macOS：brew install protobuf；需要 >= 3.21"
  else
    v=$(protoc --version 2>&1 | head -n 1 | extract)
    # protoc 3.21.x 之后版本号改为 21、22……；若出现 3 以外的旧式主版本，按原样比较
    eff=${v:-0}
    major=${eff%%.*}
    if [ "$major" = "3" ]; then
      rest=${eff#3.}
      eff=$rest
    fi
    if [ -n "$v" ] && ver_ge "$eff" "$MIN_PROTOC"; then
      ok protoc "$v"
    else
      bad protoc "${v:-无法识别}（需要 >= 3.21）"
    fi
  fi

  check_plugin protoc-gen-go google.golang.org/protobuf/cmd/protoc-gen-go
  check_plugin protoc-gen-go-grpc google.golang.org/grpc/cmd/protoc-gen-go-grpc
}

# check_plugin <命令> <go install 包路径>
check_plugin() {
  local name=$1 pkg=$2 v
  local plugin_hint="go install $pkg@latest，并把 \$HOME/go/bin 加入 PATH"
  if ! has "$name"; then
    bad "$name" "未找到"; hint "$plugin_hint"; return
  fi
  v=$("$name" --version 2>&1 | head -n 1 | extract)
  if [ -n "$v" ]; then
    ok "$name" "$v"
  else
    bad "$name" "存在但无法运行"; hint "$plugin_hint"
  fi
}

echo "开发环境检查"
check_java
check_maven
check_go
check_node
check_docker
check_protoc

echo
if [ "$fails" -gt 0 ]; then
  echo "结果：$fails 项未通过，$warns 项警告。按上方提示处理后重新运行 make dev-check。"
  exit 1
fi
echo "结果：全部通过，$warns 项警告。"
exit 0
