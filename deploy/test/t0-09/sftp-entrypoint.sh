#!/bin/bash
set -euo pipefail

mkdir -p /run/sshd /root/.ssh /sftp-root
chmod 700 /root/.ssh
if [ -f /keys/id_ed25519.pub ]; then
  cp /keys/id_ed25519.pub /root/.ssh/authorized_keys
  chmod 600 /root/.ssh/authorized_keys
fi
cat > /etc/ssh/sshd_config <<'EOF'
Port 22
PermitRootLogin yes
PubkeyAuthentication yes
PasswordAuthentication no
PermitEmptyPasswords no
UsePAM no
Subsystem sftp internal-sftp
EOF
ssh-keygen -A >/dev/null
mkdir -p /var/run/sshd
echo "T0-09 SFTP server ready"
exec /usr/sbin/sshd -D -e
