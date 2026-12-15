#!/usr/bin/env bash
# 生成 T0-06 验证环境使用的自签 CA、服务端证书、节点客户端证书与 LB 客户端证书（仅限验证环境）。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)/certs"
mkdir -p "$DIR"
cd "$DIR"

if [ -f ca.crt ] && [ -f server.crt ] && [ -f client.crt ] && [ -f lb-client.crt ]; then
  echo "certs already exist in $DIR"
  exit 0
fi

openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out ca.key 2>/dev/null
openssl req -x509 -new -key ca.key -sha256 -days 3650 -subj "/CN=cma-t006-ca" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" -out ca.crt

issue() {
  local name="$1" cn="$2" ext="$3"
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "${name}.key" 2>/dev/null
  openssl req -new -key "${name}.key" -subj "/CN=${cn}" -out "${name}.csr"
  printf '%s\n' \
    "basicConstraints=CA:FALSE" \
    "keyUsage=critical,digitalSignature" \
    "extendedKeyUsage=${ext}" > "${name}.ext"
  if [ "$name" = "server" ]; then
    printf '%s\n' "subjectAltName=DNS:localhost,DNS:console.cma.test,DNS:console-term.cma.test,DNS:console-idle.cma.test,DNS:console,IP:127.0.0.1" >> server.ext
  fi
  openssl x509 -req -in "${name}.csr" -CA ca.crt -CAkey ca.key -CAcreateserial \
    -days 3650 -sha256 -extfile "${name}.ext" -out "${name}.crt"
  rm -f "${name}.csr" "${name}.ext"
}

issue server localhost serverAuth
issue client test-node clientAuth
issue lb-client lb-client clientAuth
echo "generated certs in $DIR"
