#!/usr/bin/env bash
# 生成 T1-09 联调用的 CA 与服务端证书。
# CA 同时用作控制台内置节点 CA（签发节点客户端证书）与 gRPC 服务端证书的签发者，
# 这样节点用注册响应中的 caCertificatePem 即可验证服务端证书（与生产建议一致）。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
CERTS="$DIR/certs"

if [ -f "$CERTS/ca.crt" ] && [ -f "$CERTS/server.crt" ]; then
  echo "证书已存在，跳过生成（删除 $CERTS 可重新生成）"
  exit 0
fi

mkdir -p "$CERTS"

# 与 deploy/offline/install.sh 相同的 CA 参数：EC P-256 自签、10 年、pathlen:0
openssl ecparam -name prime256v1 -genkey -noout -out "$CERTS/ca.key"
openssl req -new -x509 -key "$CERTS/ca.key" -out "$CERTS/ca.crt" -days 3650 \
  -subj "/CN=CMA Node CA/O=Cloud Migration Assistant" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign,cRLSign"
chmod 600 "$CERTS/ca.key"

# 服务端证书：节点从宿主机经端口映射连入，ServerName 取 127.0.0.1
openssl ecparam -name prime256v1 -genkey -noout -out "$CERTS/server.key"
openssl req -new -key "$CERTS/server.key" -out "$CERTS/server.csr" -subj "/CN=localhost"
cat > "$CERTS/server.ext" <<'EOF'
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:localhost,IP:127.0.0.1
EOF
openssl x509 -req -in "$CERTS/server.csr" -CA "$CERTS/ca.crt" -CAkey "$CERTS/ca.key" \
  -CAcreateserial -out "$CERTS/server.crt" -days 825 -extfile "$CERTS/server.ext"
chmod 600 "$CERTS/server.key"
rm -f "$CERTS/server.csr" "$CERTS/server.ext"

echo "已生成 CA 与服务端证书：$CERTS"
