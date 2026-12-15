# T0-09 rclone 属性保留验证环境

仅用于 T0-09 / ADR-12 的技术验证，不属于生产部署（生产 compose 见 `deploy/compose/`）。

## 拓扑

```
runner（Ubuntu 22.04，privileged：挂载 NFS，Python 3 运行 harness.py，使用 /tools 下固定版本 rclone）
  ├─ local 源 / 目标：容器内命名卷（Linux 本地文件系统；可设 UID/GID/权限位/mtime）
  ├─ sftp（OpenSSH internal-sftp）：模拟 Linux 主机目录 SSH/SFTP 源
  ├─ smb（dperson/samba，SMB 2.1+，rclone 原生 smb 后端）：模拟 SMB 共享 / Windows SMB 源
  ├─ nfs-src / nfs-dst（Ubuntu nfs-kernel-server，NFSv4，export no_root_squash）
  │    ├─ nfs-src：只读挂载作为 NFS 源
  │    └─ nfs-dst：模拟各云文件存储（NFS）
  ├─ minio-src（ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z，ADR-15）
  └─ minio-dst（同上，独立实例；模拟四家云对象存储的 S3 兼容端点）
```

验证流程：写源（固定数据集：多级目录、空目录、中文/特殊字符文件名、105 MiB 大文件、多种权限位与 UID/GID、符号链接含悬空链接、硬链接、对象自定义元数据与 Content-Type/Encoding/Cache-Control/Disposition）→ rclone v1.76.1 同步 → 读目标逐属性比对 → 写出 JSON 与 Markdown 矩阵。

实际执行的 11 个代表性组合：

| 组合 | 源 | 目标 |
|---|---|---|
| `local-local` | 本地目录 | 本地目录 |
| `local-nfs` | 本地目录 | NFSv4 |
| `nfs-nfs` | NFSv4（只读挂载） | NFSv4 |
| `smb-nfs` | SMB 共享 | NFSv4 |
| `smb-local` | SMB 共享 | 本地目录 |
| `sftp-nfs` | SFTP（Linux 主机目录） | NFSv4 |
| `local-s3` | 本地目录 | MinIO S3 |
| `nfs-s3` | NFSv4（只读挂载） | MinIO S3 |
| `smb-s3` | SMB 共享 | MinIO S3 |
| `sftp-s3` | SFTP | MinIO S3 |
| `s3-s3` | MinIO S3 | MinIO S3（独立实例） |

另外，若 runner 内核支持 NFSv3，脚本会自动探测并追加 `nfs3-nfs`（Docker Desktop macOS 的 linuxkit 内核不支持 NFSv3 客户端，本机探测失败并记录在结果 JSON）。

## 复现

前置：Docker Desktop（建议 ≥ 16 GB 内存与足够磁盘；首次构建需拉取 Ubuntu 软件包）、`curl`、`unzip`、`ssh-keygen`。依赖下载慢时可临时设置 `https_proxy`/`http_proxy`。

```bash
# 1. 下载并 SHA256 校验固定版本 rclone v1.76.1 到 /tmp/t0-09-tools（不提交二进制）
bash deploy/test/t0-09/fetch-rclone.sh

# 2. 启动 compose（首次会构建 nfs/sftp/runner 镜像并拉取 MinIO 与 Samba 镜像）并执行全部组合
bash deploy/test/t0-09/run.sh

# 3. 查看结果（JSON 入库；matrix.md 复制到 docs/adr/attachments/ADR-12-支持矩阵.md）
ls node/test/results/t0-09-results.json node/test/results/t0-09-matrix.md

# 4. 清理（含命名卷）
bash deploy/test/t0-09/down.sh
```

`run.sh` 首次运行会在 `deploy/test/t0-09/keys/` 生成 SFTP 验证密钥（已列入 `.gitignore`，不入库）。

## 文件

| 文件 | 说明 |
|---|---|
| `fetch-rclone.sh` | 下载 rclone v1.76.1 预编译包并校验 `SHA256SUMS`（不提交二进制） |
| `docker-compose.yml` | 验证环境：两套 MinIO、NFSv4 源/目标、Samba、OpenSSH SFTP、runner |
| `Dockerfile.runner` / `Dockerfile.nfs` / `Dockerfile.sftp` | runner（Ubuntu 22.04 + nfs-common + python3）、NFS 内核服务、OpenSSH SFTP 镜像 |
| `nfs-entrypoint.sh` / `sftp-entrypoint.sh` | NFS export 与 sshd 启动脚本 |
| `harness.py` | 测试数据集生成、写源、rclone 同步、目标逐属性校验、S3 SigV4 客户端、矩阵生成 |
| `run.sh` / `down.sh` | 一键执行 / 清理 |
| `node/test/results/t0-09-results.json` | 原始结果（含每个组合每条属性的状态、依据与命令） |
| `node/test/results/t0-09-matrix.md` | 自动生成的矩阵（提交副本：`docs/adr/attachments/ADR-12-支持矩阵.md`） |
| `docs/adr/ADR-12-rclone属性保留补齐方案.md` | 结论、补齐方案与影响 |
| `docs/ops/rclone.md` | 迁移节点 rclone 版本、参数与配置说明 |

## 本机环境限制（如实记录）

- **NFSv3**：Docker Desktop macOS 虚拟内核缺少 NFSv3 客户端支持，`mount -t nfs -o vers=3` 返回 `Protocol not supported`；NFSv4 源只读挂载与目标挂载实测通过。脚本在 Linux 宿主会自动探测并执行 NFSv3 组合。
- **NFS root squash**：验证环境 export 使用 `no_root_squash` 以保留 UID/GID；真实云 NAS 的 squash 配置需在 T7-10 联调时复核。
- **SMB**：Docker Desktop 内核不支持 CIFS 挂载（`mount.cifs` 失败），验证使用 rclone 原生 `smb` 后端（go-smb2，SMB2/3）连接 Samba；Samba 容器通过 `force user = smbuser`（UID 100 / GID 101）访问共享，harness 据此设置源文件属主。SMB 协议不暴露 POSIX 权限/属主/符号链接，结果矩阵如实记录为不支持并给出补齐方案。
- **MinIO 存储类**：MinIO `RELEASE.2025-10-15T17-29-55Z` 拒绝 `STANDARD_IA`（400 `InvalidStorageClass`），HEAD 不返回默认 `STANDARD` 头；标准对象按默认 STANDARD 处理，低频访问存储类待四家云真实账号复核。
- **SFTP**：OpenSSH `internal-sftp` 以 root 密钥登录模拟 Linux 主机目录；rclone v1.76.1 sftp 后端不保留 POSIX 权限/属主且跟随符号链接（悬空链接导致该文件失败），矩阵记录为不支持并给出补齐方案。
- **四家云**：无 OSS/OBS/COS/ZOS 及云 NAS 测试账号，以 MinIO S3 兼容端点与本地 NFSv4 服务代表验证，矩阵中 64 条 PRD 组合逐一标注“待真实环境复核”及所需账号资源。
- **runner 环境**：`privileged: true` 仅用于在容器内执行 NFS 挂载，便于与迁移执行节点一致的 Linux 权限模型。
