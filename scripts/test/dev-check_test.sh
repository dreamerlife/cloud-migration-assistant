#!/usr/bin/env bash
# scripts/dev-check.sh 的自动化测试（T0-01）：make test-scripts
# 用桩命令模拟各工具版本，只把桩目录与少量系统工具放进 PATH，验证判定与退出码。

# 桩脚本内的 ${VAR} 需原样写入文件，由桩运行时展开
# shellcheck disable=SC2016

set -u

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SCRIPT="$ROOT/scripts/dev-check.sh"
# 默认用 macOS 自带 bash 3.2 测兼容性；可用 BASH_BIN 覆盖
BASH_BIN=${BASH_BIN:-/bin/bash}
[ -x "$BASH_BIN" ] || BASH_BIN=$(command -v bash)
echo "使用 $("$BASH_BIN" -c 'echo bash $BASH_VERSION')"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

passed=0
failed=0

# 系统工具：dev-check.sh 只依赖这些
SYS="$WORK/sys"
mkdir -p "$SYS"
for t in grep head sed sh; do
  ln -s "$(command -v "$t")" "$SYS/$t"
done

stub() { # stub <dir> <name> <body>
  printf '#!/bin/sh\n%s\n' "$3" >"$1/$2"
  chmod +x "$1/$2"
}

# 生成一套“全部合格”的桩，版本可经环境变量覆盖
make_stubs() {
  local d=$1
  rm -rf "$d"; mkdir -p "$d/bin" "$d/jdk/bin"
  local java_body='echo "openjdk version \"${JAVA_V:-21.0.5}\" 2024-10-15" >&2'
  stub "$d/bin" java "$java_body"
  stub "$d/jdk/bin" java 'echo "openjdk version \"${JAVA_HOME_V:-21.0.5}\" 2024-10-15" >&2'
  stub "$d/bin" mvn 'echo "Apache Maven ${MVN_V:-3.9.9} (8e8579a9)"; echo "Maven home: /opt/maven"; echo "Java version: ${MVN_JAVA_V:-21.0.5}, vendor: Eclipse Adoptium, runtime: /jdk"'
  stub "$d/bin" go 'echo "go version go${GO_V:-1.26.4} darwin/arm64"'
  stub "$d/bin" node 'echo "v${NODE_V:-22.11.1}"'
  stub "$d/bin" npm 'if [ -n "${NPM_BROKEN:-}" ]; then echo "error" >&2; exit 1; fi; echo "10.2.4"'
  stub "$d/bin" docker 'if [ "$1" = "--version" ]; then echo "Docker version ${DOCKER_V:-27.3.1}, build ce12230"; else exit ${DOCKER_INFO_RC:-0}; fi'
  stub "$d/bin" protoc 'echo "libprotoc ${PROTOC_V:-29.3}"'
  stub "$d/bin" protoc-gen-go 'if [ -n "${PGG_BROKEN:-}" ]; then exit 1; fi; echo "protoc-gen-go v1.36.1"'
  stub "$d/bin" protoc-gen-go-grpc 'echo "protoc-gen-go-grpc 1.5.1"'
}

# 桩只生成一次，各用例用硬链接复用：macOS 对新建可执行文件的首次执行开销很大
BASE="$WORK/base"
make_stubs "$BASE"

# run_case <名称> <期望退出码> <期望输出中包含的文本> [删除的桩] -- [环境变量...]
run_case() {
  local name=$1 want_rc=$2 want_text=$3 remove=$4
  shift 4
  local d="$WORK/case"
  rm -rf "$d"; mkdir -p "$d/bin"
  ln "$BASE"/bin/* "$d/bin/"
  ln -s "$BASE/jdk" "$d/jdk"
  if [ -n "$remove" ]; then rm -f "$d/bin/$remove"; fi
  local out rc
  out=$(env -i PATH="$d/bin:$SYS" HOME="$WORK" NO_COLOR=1 JAVA_HOME="$d/jdk" ${@+"$@"} "$BASH_BIN" "$SCRIPT" 2>&1)
  rc=$?
  if [ "$rc" = "$want_rc" ] && printf '%s' "$out" | grep -qF -- "$want_text"; then
    passed=$((passed + 1)); echo "PASS  $name"
  else
    failed=$((failed + 1)); echo "FAIL  ${name}（退出码 ${rc}，期望 ${want_rc}；期望包含：${want_text}）"
    printf '%s\n' "$out" | sed 's/^/      | /'
  fi
}

run_case "全部合格"                0 "全部通过"                          ""
run_case "JDK 22 不通过"           1 "[FAIL] java"                       "" JAVA_V=22.0.1
run_case "JDK 1.8 不通过"          1 "[FAIL] java"                       "" JAVA_V=1.8.0_391
run_case "JAVA_HOME 指向 JDK 22"   1 "[FAIL] JAVA_HOME"                  "" JAVA_HOME_V=22.0.1
run_case "JAVA_HOME 未设置仅警告"  0 "[WARN] JAVA_HOME"                  "" JAVA_HOME=
run_case "Maven 使用 JDK 22"       1 "[FAIL] maven -> java"              "" MVN_JAVA_V=22.0.1
run_case "Maven 3.8 不通过"        1 "[FAIL] maven"                      "" MVN_V=3.8.8
run_case "Go 1.22 不通过"          1 "[FAIL] go"                         "" GO_V=1.22.9
run_case "Go 1.26 通过"            0 "[ OK ] go"                         "" GO_V=1.26.0
run_case "Node 18 不通过"          1 "[FAIL] node"                       "" NODE_V=18.19.0
run_case "Node 20 不通过"          1 "[FAIL] node"                       "" NODE_V=20.11.1
run_case "未安装 Node"             1 "[FAIL] node"                       node
run_case "Docker 未安装"           1 "[FAIL] docker"                     docker
run_case "Docker 守护进程未运行"   0 "[WARN] docker daemon"              "" DOCKER_INFO_RC=1
run_case "protoc 3.21 通过"        0 "[ OK ] protoc"                     "" PROTOC_V=3.21.12
run_case "protoc 3.20 不通过"      1 "[FAIL] protoc"                     "" PROTOC_V=3.20.3
run_case "缺 protoc-gen-go"        1 "[FAIL] protoc-gen-go "             protoc-gen-go
run_case "缺 protoc-gen-go-grpc"   1 "[FAIL] protoc-gen-go-grpc"         protoc-gen-go-grpc
run_case "Docker 23 不通过"        1 "[FAIL] docker "                    "" DOCKER_V=23.0.6
run_case "JAVA_HOME 路径不存在"    1 "[FAIL] JAVA_HOME"                  "" JAVA_HOME=/nonexistent
run_case "npm 无法运行"            1 "[FAIL] npm"                        "" NPM_BROKEN=1
run_case "protoc-gen-go 无法运行"  1 "存在但无法运行"                    "" PGG_BROKEN=1

echo
echo "dev-check 测试：$passed 通过，$failed 失败"
[ "$failed" -eq 0 ]
