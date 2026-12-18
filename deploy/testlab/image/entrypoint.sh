#!/bin/sh
# 测试主机容器入口：安装注入的公钥（只读挂载），启动 sshd。
set -eu

KEY_SRC=/run/testlab/authorized_key
if [ ! -f "$KEY_SRC" ]; then
    echo "testlab: 缺少公钥文件 $KEY_SRC" >&2
    exit 1
fi

mkdir -p /home/cma/.ssh
cp "$KEY_SRC" /home/cma/.ssh/authorized_keys
chown -R cma:cma /home/cma/.ssh
chmod 700 /home/cma/.ssh
chmod 600 /home/cma/.ssh/authorized_keys

if [ ! -f /etc/ssh/ssh_host_ed25519_key ]; then
    ssh-keygen -q -t ed25519 -N '' -f /etc/ssh/ssh_host_ed25519_key
fi

exec /usr/sbin/sshd -D -e
