#!/bin/bash
set -euo pipefail

EXPORT_DIR="${EXPORT_DIR:-/export}"
# NFSv4 伪根使用 fsid=0；同时允许 NFSv3 挂载同一目录。
# no_root_squash：验证 UID/GID 保留；另提供 squash 模式说明见 README。
ROOT_OPT="${NFS_ROOT_SQUASH:-no_root_squash}"
mkdir -p "$EXPORT_DIR"
cat > /etc/exports <<EOF
${EXPORT_DIR} *(rw,sync,no_subtree_check,${ROOT_OPT},insecure,fsid=0)
EOF

mkdir -p /run/rpcbind /run/sendsigs.rembug /var/lib/nfs/v4recovery /var/lib/nfs/rpc_pipefs
mountpoint -q /proc/fs/nfsd || mount -t nfsd nfsd /proc/fs/nfsd 2>/dev/null || true
mountpoint -q /var/lib/nfs/rpc_pipefs || mount -t rpc_pipefs sunrpc /var/lib/nfs/rpc_pipefs 2>/dev/null || true

rpcbind -w || true
exportfs -ra
rpc.nfsd 8
rpc.mountd --no-nfs-version 3 || rpc.mountd || true
# 等待服务就绪
sleep 1
echo "T0-09 NFS server ready: ${EXPORT_DIR} (${ROOT_OPT})"
exec tail -f /dev/null
