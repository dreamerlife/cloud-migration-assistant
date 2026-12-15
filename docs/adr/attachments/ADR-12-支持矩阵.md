# ADR-12 附件：T0-09 rclone 属性保留支持矩阵

> 由 `deploy/test/t0-09/harness.py` 自动生成，每次运行覆盖。
> 原始结果：`node/test/results/t0-09-results.json`（日志 `*.log` 不入库）。

- 生成时间（UTC）：2026-12-15T07:26:18Z
- rclone 版本：rclone v1.76.1（脚本固定并校验 v1.76.1；校验通过=True）
- 环境：Docker Desktop macOS arm64 容器（Ubuntu 22.04）；MinIO `ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z`；NFSv4 内核服务；Samba；OpenSSH SFTP
- 平台：`Linux ec9e826fe173 6.10.11-linuxkit #1 SMP Thu Oct  3 10:17:28 UTC 2024 aarch64 aarch64 aarch64 GNU/Linux`
- 状态图例：**支持** = 实测与源一致；**部分** = 需附加参数或表示形式有损/环境限制；**不支持** = 实测丢失/失败；**不适用** = 该属性对组合不适用

## 1. 结论摘要

- 实际执行代表性组合：**11** 个（写源 → rclone 同步 → 读目标比对）。
- 代表性组合中未达到 ST-06 的（部分/不支持）共 **14** 项，详见第 4 节与 ADR-12 补齐方案。
- 所有对象云间组合与四家云目标均以 MinIO S3 兼容端点代表验证，真实四家云账号待复核。

## 2. 组合 × 属性支持矩阵（总览）

### 2.1 文件 → 文件（本地/NFS/SFTP/SMB → 本地/NFS）

| 组合 | 修改时间 (mtime) | 空目录 | POSIX 权限位 | 属主/属组 (UID/GID) | 符号链接（按链接本身） | 硬链接（按独立文件） | 特殊字符与中文文件名 | 多级目录/前缀 | 大文件 (>100MB 分片) | Content-Type | Content-Encoding | Cache-Control | Content-Disposition | 用户自定义元数据 (x-amz-meta-*) | 存储类型 STANDARD / STANDARD_IA |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| local-local 本地目录 → 本地目录（文件系统代表） | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| local-nfs 本地目录 → NFSv4（云文件存储代表） | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| nfs-nfs NFSv4（只读源）→ NFSv4 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| smb-nfs SMB 共享 → NFSv4（云文件存储代表） | 支持 | 支持 | 不支持 | 不支持 | 不支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| smb-local SMB 共享 → 本地目录 | 支持 | 支持 | 不支持 | 不支持 | 不支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| sftp-nfs SFTP（Linux 主机目录 SSH/SFTP 源）→ NFSv4 | 支持 | 支持 | 不支持 | 不支持 | 不支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |

### 2.2 文件 → 对象存储（MinIO S3 兼容目标）

| 组合 | 修改时间 (mtime) | 空目录 | POSIX 权限位 | 属主/属组 (UID/GID) | 符号链接（按链接本身） | 硬链接（按独立文件） | 特殊字符与中文文件名 | 多级目录/前缀 | 大文件 (>100MB 分片) | Content-Type | Content-Encoding | Cache-Control | Content-Disposition | 用户自定义元数据 (x-amz-meta-*) | 存储类型 STANDARD / STANDARD_IA |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| local-s3 本地目录 → S3（MinIO，文件→云对象存储代表） | 支持 | 支持 | 不适用 | 不适用 | 部分 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| nfs-s3 NFSv4（只读源）→ S3（MinIO） | 支持 | 支持 | 不适用 | 不适用 | 部分 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| smb-s3 SMB 共享 → S3（MinIO） | 支持 | 支持 | 不适用 | 不适用 | 不支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |
| sftp-s3 SFTP → S3（MinIO） | 支持 | 支持 | 不适用 | 不适用 | 不支持 | 支持 | 支持 | 支持 | 支持 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 |

### 2.3 对象存储 → 对象存储（MinIO → MinIO 独立实例）

| 组合 | 修改时间 (mtime) | 空目录 | POSIX 权限位 | 属主/属组 (UID/GID) | 符号链接（按链接本身） | 硬链接（按独立文件） | 特殊字符与中文文件名 | 多级目录/前缀 | 大文件 (>100MB 分片) | Content-Type | Content-Encoding | Cache-Control | Content-Disposition | 用户自定义元数据 (x-amz-meta-*) | 存储类型 STANDARD / STANDARD_IA |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| s3-s3 MinIO S3 源 → MinIO S3 目标（对象云间代表） | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 不适用 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 支持 | 部分 |

## 3. 各组合逐属性说明

### local-local：本地目录 → 本地目录（文件系统代表）

- 源：`/data/local-src`；目标：`/data/local-dst/local-local`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy /data/local-src /data/local-dst/local-local --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 支持 | 全部 17 个文件/目录权限位与源一致；参数 --metadata |
| 属主/属组 (UID/GID) | 支持 | 全部 17 个文件/目录 UID/GID 与源一致；参数 --metadata |
| 符号链接（按链接本身） | 支持 | link_a 与 broken_link 均按符号链接本身复制（目标 link_a, broken_link）；参数 --links |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782667≠2782803，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### local-nfs：本地目录 → NFSv4（云文件存储代表）

- 源：`/data/local-src`；目标：`/mnt/nfs-dst/local-nfs`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy /data/local-src /mnt/nfs-dst/local-nfs --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 支持 | 全部 17 个文件/目录权限位与源一致；参数 --metadata |
| 属主/属组 (UID/GID) | 支持 | 全部 17 个文件/目录 UID/GID 与源一致；参数 --metadata |
| 符号链接（按链接本身） | 支持 | link_a 与 broken_link 均按符号链接本身复制（目标 link_a, broken_link）；参数 --links |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782852≠2782857，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### nfs-nfs：NFSv4（只读源）→ NFSv4

- 源：`/mnt/nfs-src`；目标：`/mnt/nfs-dst/nfs-nfs`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy /mnt/nfs-src /mnt/nfs-dst/nfs-nfs --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 支持 | 全部 17 个文件/目录权限位与源一致；参数 --metadata |
| 属主/属组 (UID/GID) | 支持 | 全部 17 个文件/目录 UID/GID 与源一致；参数 --metadata |
| 符号链接（按链接本身） | 支持 | link_a 与 broken_link 均按符号链接本身复制（目标 link_a, broken_link）；参数 --links |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782871≠2782875，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### smb-nfs：SMB 共享 → NFSv4（云文件存储代表）

- 源：`smb:share/source`；目标：`/mnt/nfs-dst/smb-nfs`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy smb:share/source /mnt/nfs-dst/smb-nfs --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 不支持 | 不支持：rclone smb 后端不读取/写入 POSIX mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；SMB 协议不传输 POSIX 权限，需任务策略或源端清单补齐 |
| 属主/属组 (UID/GID) | 不支持 | 不支持：rclone smb 后端不暴露/写入 POSIX UID/GID（不一致 17/17，如 a.txt(0:0≠100:101); docs/2026/report.txt(0:0≠100:101); 中文 文件.txt(0:0≠100:101)）；SMB 协议不携带 POSIX 属主，需任务策略指定目标属主或源端清单补齐 |
| 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露 POSIX 符号链接（Samba 跟随 link_a 为普通文件，broken_link 不可见：link_a 为普通/目录而非链接; broken_link 缺失）；需源端清单或改用 SFTP/SSH 源补齐 |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782892≠2782894，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### smb-local：SMB 共享 → 本地目录

- 源：`smb:share/source`；目标：`/data/local-dst/smb-local`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy smb:share/source /data/local-dst/smb-local --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 不支持 | 不支持：rclone smb 后端不读取/写入 POSIX mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；SMB 协议不传输 POSIX 权限，需任务策略或源端清单补齐 |
| 属主/属组 (UID/GID) | 不支持 | 不支持：rclone smb 后端不暴露/写入 POSIX UID/GID（不一致 17/17，如 a.txt(0:0≠100:101); docs/2026/report.txt(0:0≠100:101); 中文 文件.txt(0:0≠100:101)）；SMB 协议不携带 POSIX 属主，需任务策略指定目标属主或源端清单补齐 |
| 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露 POSIX 符号链接（Samba 跟随 link_a 为普通文件，broken_link 不可见：link_a 为普通/目录而非链接; broken_link 缺失）；需源端清单或改用 SFTP/SSH 源补齐 |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782905≠2782906，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### sftp-nfs：SFTP（Linux 主机目录 SSH/SFTP 源）→ NFSv4

- 源：`sftp:/data/source`；目标：`/mnt/nfs-dst/sftp-nfs`；rclone 退出码：1
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy sftp:/data/source /mnt/nfs-dst/sftp-nfs --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`
- 错误/警告：`2026/12/15 07:26:29 ERROR : broken_link: Failed to copy: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:31 ERROR : Attempt 1/3 failed with 1 errors and: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:31 ERROR : broken_link: Failed to copy: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:31 ERROR : Attempt 2/3 failed with 1 errors and: failed to open source object: Open failed: file does not exist`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 17 个文件/目录 mtime 与源一致（±1s）；参数 --metadata |
| 空目录 | 支持 | empty_dir 存在且为空；参数 --create-empty-src-dirs |
| POSIX 权限位 | 不支持 | 不支持：rclone sftp 后端 --metadata 不写入 mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；目标为默认 0644/0755，需属性同步步骤经 SFTP stat 读取后 chmod |
| 属主/属组 (UID/GID) | 不支持 | 不支持：rclone sftp 后端 --metadata 不写入 UID/GID（不一致 15/17，如 a.txt(0:0≠1001:1002); docs/2026/report.txt(0:0≠1001:1002); 中文 文件.txt(0:0≠1001:1002)）；需属性同步步骤经 SFTP stat 读取后 chown（目标 NFS 需 no_root_squash 或以 root 运行） |
| 符号链接（按链接本身） | 不支持 | 不支持：rclone sftp 后端默认跟随符号链接，link_a 复制为普通文件且 broken_link 失败（link_a 为普通/目录而非链接; broken_link 缺失）；--links 不生效，需属性同步步骤按 SFTP stat 重建符号链接 |
| 硬链接（按独立文件） | 支持 | hard_b.txt 与 a.txt 内容一致且为独立文件（inode 2782917≠2782915，nlink=1） |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 文件与受限目录文件均存在且内容一致 |
| 多级目录/前缀 | 支持 | docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 文件大小与 SHA256 一致（7c9d5ff10188954b…）；文件→文件不使用分片协议 |
| Content-Type | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Encoding | 不适用 | 文件→文件迁移无对象元数据 |
| Cache-Control | 不适用 | 文件→文件迁移无对象元数据 |
| Content-Disposition | 不适用 | 文件→文件迁移无对象元数据 |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 文件→文件迁移无对象元数据 |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 文件→文件迁移无对象元数据 |

### local-s3：本地目录 → S3（MinIO，文件→云对象存储代表）

- 源：`/data/local-src`；目标：`miniodst:t009-local-s3`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy /data/local-src miniodst:t009-local-s3 --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8 --s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 8 个文件对象 x-amz-meta-mtime 与源 mtime 一致（±1s）；参数 --metadata |
| 空目录 | 支持 | 通过 --create-empty-src-dirs --s3-directory-markers 生成 0 字节目录标记对象 empty_dir/（size=0）；rclone 为所有目录生成 9 个目录标记对象（含空目录），ST-09 对象计数/ETag 校验需忽略以 / 结尾的目录标记；对象存储无原生目录语义 |
| POSIX 权限位 | 不适用 | 目标为对象存储，ST-06 不要求 POSIX 权限位；rclone --metadata 额外写入 {'x-amz-meta-mode': '100640'} |
| 属主/属组 (UID/GID) | 不适用 | 目标为对象存储，ST-06 不要求 UID/GID；rclone --metadata 额外写入 {'x-amz-meta-uid': '1001', 'x-amz-meta-gid': '1002'} |
| 符号链接（按链接本身） | 部分 | 按链接本身保存为 .rclonelink 对象（link_a.rclonelink, broken_link.rclonelink，内容为链接目标）；对象存储无原生符号链接，需 rclone --links 约定恢复，非透明符号链接；参数 --links |
| 硬链接（按独立文件） | 支持 | a.txt 与 hard_b.txt 复制为两个独立对象且内容一致 |
| 特殊字符与中文文件名 | 支持 | 包含中文与空格/#$ 的对象键均存在且内容一致 |
| 多级目录/前缀 | 支持 | 目录结构转换为 docs/2026/report.txt、nested/l1/l2/l3/deep.txt 多级前缀 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 对象大小与 SHA256 一致，ETag=30261ed87dd88d344b46bae9b46f4841-7（含 '-' 为分片上传：True）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M |
| Content-Type | 不适用 | 源为文件系统无对象元数据；rclone 按扩展名推断（a.txt Content-Type=text/plain; charset=utf-8） |
| Content-Encoding | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Cache-Control | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Content-Disposition | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 源为文件系统；目标 MinIO 默认 STANDARD（HEAD 不返回 x-amz-storage-class），真实云存储类型映射待复核 |

### nfs-s3：NFSv4（只读源）→ S3（MinIO）

- 源：`/mnt/nfs-src`；目标：`miniodst:t009-nfs-s3`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy /mnt/nfs-src miniodst:t009-nfs-s3 --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8 --s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 8 个文件对象 x-amz-meta-mtime 与源 mtime 一致（±1s）；参数 --metadata |
| 空目录 | 支持 | 通过 --create-empty-src-dirs --s3-directory-markers 生成 0 字节目录标记对象 empty_dir/（size=0）；rclone 为所有目录生成 9 个目录标记对象（含空目录），ST-09 对象计数/ETag 校验需忽略以 / 结尾的目录标记；对象存储无原生目录语义 |
| POSIX 权限位 | 不适用 | 目标为对象存储，ST-06 不要求 POSIX 权限位；rclone --metadata 额外写入 {'x-amz-meta-mode': '100640'} |
| 属主/属组 (UID/GID) | 不适用 | 目标为对象存储，ST-06 不要求 UID/GID；rclone --metadata 额外写入 {'x-amz-meta-uid': '1001', 'x-amz-meta-gid': '1002'} |
| 符号链接（按链接本身） | 部分 | 按链接本身保存为 .rclonelink 对象（link_a.rclonelink, broken_link.rclonelink，内容为链接目标）；对象存储无原生符号链接，需 rclone --links 约定恢复，非透明符号链接；参数 --links |
| 硬链接（按独立文件） | 支持 | a.txt 与 hard_b.txt 复制为两个独立对象且内容一致 |
| 特殊字符与中文文件名 | 支持 | 包含中文与空格/#$ 的对象键均存在且内容一致 |
| 多级目录/前缀 | 支持 | 目录结构转换为 docs/2026/report.txt、nested/l1/l2/l3/deep.txt 多级前缀 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 对象大小与 SHA256 一致，ETag=30261ed87dd88d344b46bae9b46f4841-7（含 '-' 为分片上传：True）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M |
| Content-Type | 不适用 | 源为文件系统无对象元数据；rclone 按扩展名推断（a.txt Content-Type=text/plain; charset=utf-8） |
| Content-Encoding | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Cache-Control | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Content-Disposition | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 源为文件系统；目标 MinIO 默认 STANDARD（HEAD 不返回 x-amz-storage-class），真实云存储类型映射待复核 |

### smb-s3：SMB 共享 → S3（MinIO）

- 源：`smb:share/source`；目标：`miniodst:t009-smb-s3`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy smb:share/source miniodst:t009-smb-s3 --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8 --s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 8 个文件对象 x-amz-meta-mtime 与源 mtime 一致（±1s）；参数 --metadata |
| 空目录 | 支持 | 通过 --create-empty-src-dirs --s3-directory-markers 生成 0 字节目录标记对象 empty_dir/（size=0）；rclone 为所有目录生成 9 个目录标记对象（含空目录），ST-09 对象计数/ETag 校验需忽略以 / 结尾的目录标记；对象存储无原生目录语义 |
| POSIX 权限位 | 不适用 | 目标为对象存储，ST-06 不要求 POSIX 权限位；rclone --metadata 额外写入 无 |
| 属主/属组 (UID/GID) | 不适用 | 目标为对象存储，ST-06 不要求 UID/GID；rclone --metadata 额外写入 无 |
| 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露符号链接（Samba 跟随 link_a 为普通对象，broken_link 缺失）；需源端清单或改用 SFTP/SSH 补齐 |
| 硬链接（按独立文件） | 支持 | a.txt 与 hard_b.txt 复制为两个独立对象且内容一致 |
| 特殊字符与中文文件名 | 支持 | 包含中文与空格/#$ 的对象键均存在且内容一致 |
| 多级目录/前缀 | 支持 | 目录结构转换为 docs/2026/report.txt、nested/l1/l2/l3/deep.txt 多级前缀 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 对象大小与 SHA256 一致，ETag=30261ed87dd88d344b46bae9b46f4841-7（含 '-' 为分片上传：True）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M |
| Content-Type | 不适用 | 源为文件系统无对象元数据；rclone 按扩展名推断（a.txt Content-Type=text/plain; charset=utf-8） |
| Content-Encoding | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Cache-Control | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Content-Disposition | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 源为文件系统；目标 MinIO 默认 STANDARD（HEAD 不返回 x-amz-storage-class），真实云存储类型映射待复核 |

### sftp-s3：SFTP → S3（MinIO）

- 源：`sftp:/data/source`；目标：`miniodst:t009-sftp-s3`；rclone 退出码：1
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy sftp:/data/source miniodst:t009-sftp-s3 --metadata --links --create-empty-src-dirs --transfers 16 --checkers 8 --s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`
- 错误/警告：`2026/12/15 07:26:38 ERROR : broken_link: Failed to copy: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:39 ERROR : Attempt 1/3 failed with 1 errors and: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:39 ERROR : broken_link: Failed to copy: failed to open source object: Open failed: file does not exist \|\| 2026/12/15 07:26:39 ERROR : Attempt 2/3 failed with 1 errors and: failed to open source object: Open failed: file does not exist`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 支持 | 全部 8 个文件对象 x-amz-meta-mtime 与源 mtime 一致（±1s）；参数 --metadata |
| 空目录 | 支持 | 通过 --create-empty-src-dirs --s3-directory-markers 生成 0 字节目录标记对象 empty_dir/（size=0）；rclone 为所有目录生成 9 个目录标记对象（含空目录），ST-09 对象计数/ETag 校验需忽略以 / 结尾的目录标记；对象存储无原生目录语义 |
| POSIX 权限位 | 不适用 | 目标为对象存储，ST-06 不要求 POSIX 权限位；rclone --metadata 额外写入 无 |
| 属主/属组 (UID/GID) | 不适用 | 目标为对象存储，ST-06 不要求 UID/GID；rclone --metadata 额外写入 无 |
| 符号链接（按链接本身） | 不支持 | 不支持：rclone sftp 后端跟随符号链接复制为普通文件（link_a），broken_link 失败；--links 不生效，需属性同步步骤补齐 |
| 硬链接（按独立文件） | 支持 | a.txt 与 hard_b.txt 复制为两个独立对象且内容一致 |
| 特殊字符与中文文件名 | 支持 | 包含中文与空格/#$ 的对象键均存在且内容一致 |
| 多级目录/前缀 | 支持 | 目录结构转换为 docs/2026/report.txt、nested/l1/l2/l3/deep.txt 多级前缀 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 对象大小与 SHA256 一致，ETag=30261ed87dd88d344b46bae9b46f4841-7（含 '-' 为分片上传：True）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M |
| Content-Type | 不适用 | 源为文件系统无对象元数据；rclone 按扩展名推断（a.txt Content-Type=text/plain; charset=utf-8） |
| Content-Encoding | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Cache-Control | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| Content-Disposition | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 用户自定义元数据 (x-amz-meta-*) | 不适用 | 源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留） |
| 存储类型 STANDARD / STANDARD_IA | 不适用 | 源为文件系统；目标 MinIO 默认 STANDARD（HEAD 不返回 x-amz-storage-class），真实云存储类型映射待复核 |

### s3-s3：MinIO S3 源 → MinIO S3 目标（对象云间代表）

- 源：`miniosrc:src (MinIO)`；目标：`miniodst:t009-s3-s3 (MinIO)`；rclone 退出码：0
- 命令：`/tools/rclone-v1.76.1-linux-amd64/rclone --config /tmp/t0-09-rclone.conf copy miniosrc:src miniodst:t009-s3-s3 --metadata --s3-upload-cutoff 100M --s3-chunk-size 16M --transfers 16 --checkers 8`

| 属性 | 结果 | 说明 |
|---|---|---|
| 修改时间 (mtime) | 不适用 | ST-06 对对象迁移不要求 mtime；rclone --metadata 在目标写入 x-amz-meta-mtime=1797319582.194，Last-Modified 为复制时间 |
| 空目录 | 不适用 | 对象存储无目录概念，对象迁移无空目录属性 |
| POSIX 权限位 | 不适用 | 对象→对象迁移不涉及文件系统属性 |
| 属主/属组 (UID/GID) | 不适用 | 对象→对象迁移不涉及文件系统属性 |
| 符号链接（按链接本身） | 不适用 | 对象→对象迁移不涉及文件系统属性 |
| 硬链接（按独立文件） | 不适用 | 对象→对象迁移不涉及文件系统属性 |
| 特殊字符与中文文件名 | 支持 | 中文/空格/#$ 对象键保留且内容一致：中文 文件.txt, a b#c$d.txt |
| 多级目录/前缀 | 支持 | 多级前缀 nested/dir1/dir2/deep.txt 保留且内容一致 |
| 大文件 (>100MB 分片) | 支持 | 105 MiB 对象大小/SHA256 一致；源 ETag=30261ed87dd88d344b46bae9b46f4841-7（分片=True），目标 ETag=30261ed87dd88d344b46bae9b46f4841-7（相同=True，ST-09 逐对象比对 ETag 时需注意分片复制可能改变 ETag）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M |
| Content-Type | 支持 | 全部 4 个对象 Content-Type 与源一致（如 text/plain; charset=utf-8）；参数 --metadata |
| Content-Encoding | 支持 | Content-Encoding 保留：源='gzip'，目标='gzip'；参数 --metadata |
| Cache-Control | 支持 | Cache-Control 保留：源='max-age=3600, public'，目标='max-age=3600, public'；参数 --metadata |
| Content-Disposition | 支持 | Content-Disposition 保留：源='attachment; filename="report.txt"'，目标='attachment; filename="report.txt"'；参数 --metadata |
| 用户自定义元数据 (x-amz-meta-*) | 支持 | 保留 x-amz-meta-author/project/custom-key：{'x-amz-meta-author': 'alice', 'x-amz-meta-custom-key': 'custom-value', 'x-amz-meta-project': 't0-09'}；rclone 额外写入系统元数据 ['x-amz-meta-btime', 'x-amz-meta-mtime']；参数 --metadata |
| 存储类型 STANDARD / STANDARD_IA | 部分 | rclone 支持 --s3-storage-class STANDARD_IA（以同名存储类发送），但 MinIO 拒绝：2026/12/15 07:26:42 ERROR : special 名称.txt: Failed to copy: operation error S3: PutObject, https response error StatusCode: 400, RequestID: 18F15CA7D088295E, HostID: dd9025bab4ad464b049177c95eb6ebf374d3b3fd1af9251148b658df7ac2e3e8, api error InvalidStorageClass: Invalid storage class. \| 2026/12/15 07:26:42 ERROR : Attempt 1/3 failed with 1 errors and: operation error S3: PutObject, https response ；标准对象默认 STANDARD（MinIO HEAD 不返回该头）；真实四云（OSS/OBS/COS/ZOS）待复核 |

## 4. 不满足 ST-06 的组合与补齐方案摘要

| 组合 | 属性 | 结果 | 现象与根因 | 补齐方向 |
|---|---|---|---|---|
| smb-nfs | POSIX 权限位 | 不支持 | 不支持：rclone smb 后端不读取/写入 POSIX mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；SMB 协议不传输 POSIX 权限，需任务策略或源端清单补齐 | SMB 协议不携带 POSIX mode；目标属主/权限按任务策略（--chown/--chmod 语义）或 Linux 主机 SSH 侧 manifest 补齐 |
| smb-nfs | 属主/属组 (UID/GID) | 不支持 | 不支持：rclone smb 后端不暴露/写入 POSIX UID/GID（不一致 17/17，如 a.txt(0:0≠100:101); docs/2026/report.txt(0:0≠100:101); 中文 文件.txt(0:0≠100:101)）；SMB 协议不携带 POSIX 属主，需任务策略指定目标属主或源端清单补齐 | SMB 协议无 POSIX UID/GID；按迁移任务配置的目标 UID/GID 统一设置，或源为 Linux Samba 时经 SSH 侧采集 manifest |
| smb-nfs | 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露 POSIX 符号链接（Samba 跟随 link_a 为普通文件，broken_link 不可见：link_a 为普通/目录而非链接; broken_link 缺失）；需源端清单或改用 SFTP/SSH 源补齐 | 源端清单（SMB 不可见）或改用 SSH/SFTP 源；源侧无法读取时扫描阶段提示“符号链接不可保留”并列出（ST-07 风格清单） |
| smb-local | POSIX 权限位 | 不支持 | 不支持：rclone smb 后端不读取/写入 POSIX mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；SMB 协议不传输 POSIX 权限，需任务策略或源端清单补齐 | SMB 协议不携带 POSIX mode；目标属主/权限按任务策略（--chown/--chmod 语义）或 Linux 主机 SSH 侧 manifest 补齐 |
| smb-local | 属主/属组 (UID/GID) | 不支持 | 不支持：rclone smb 后端不暴露/写入 POSIX UID/GID（不一致 17/17，如 a.txt(0:0≠100:101); docs/2026/report.txt(0:0≠100:101); 中文 文件.txt(0:0≠100:101)）；SMB 协议不携带 POSIX 属主，需任务策略指定目标属主或源端清单补齐 | SMB 协议无 POSIX UID/GID；按迁移任务配置的目标 UID/GID 统一设置，或源为 Linux Samba 时经 SSH 侧采集 manifest |
| smb-local | 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露 POSIX 符号链接（Samba 跟随 link_a 为普通文件，broken_link 不可见：link_a 为普通/目录而非链接; broken_link 缺失）；需源端清单或改用 SFTP/SSH 源补齐 | 源端清单（SMB 不可见）或改用 SSH/SFTP 源；源侧无法读取时扫描阶段提示“符号链接不可保留”并列出（ST-07 风格清单） |
| sftp-nfs | POSIX 权限位 | 不支持 | 不支持：rclone sftp 后端 --metadata 不写入 mode（不一致 9/17，如 a.txt(0644≠0640); docs/2026/report.txt(0644≠0604); a b#c$d.txt(0644≠0660)）；目标为默认 0644/0755，需属性同步步骤经 SFTP stat 读取后 chmod | rclone 后属性同步步骤：SSH/SFTP 预扫描生成源 manifest（mode/uid/gid/mtime/link），目标侧 chmod/chown/utimes 并重建符号链接（ADR-12 第 4 节） |
| sftp-nfs | 属主/属组 (UID/GID) | 不支持 | 不支持：rclone sftp 后端 --metadata 不写入 UID/GID（不一致 15/17，如 a.txt(0:0≠1001:1002); docs/2026/report.txt(0:0≠1001:1002); 中文 文件.txt(0:0≠1001:1002)）；需属性同步步骤经 SFTP stat 读取后 chown（目标 NFS 需 no_root_squash 或以 root 运行） | 同上：以源 manifest 执行 chown uid:gid（目标 NFS 需 no_root_squash 或 root 运行） |
| sftp-nfs | 符号链接（按链接本身） | 不支持 | 不支持：rclone sftp 后端默认跟随符号链接，link_a 复制为普通文件且 broken_link 失败（link_a 为普通/目录而非链接; broken_link 缺失）；--links 不生效，需属性同步步骤按 SFTP stat 重建符号链接 | 同上：源 manifest 记录 symlink 目标，rclone 加 --sftp-skip-links 避免跟随/失败，目标侧 ln -s 重建 |
| local-s3 | 符号链接（按链接本身） | 部分 | 按链接本身保存为 .rclonelink 对象（link_a.rclonelink, broken_link.rclonelink，内容为链接目标）；对象存储无原生符号链接，需 rclone --links 约定恢复，非透明符号链接；参数 --links | 按 .rclonelink 约定恢复为真实符号链接，或对象清单记录符号链接目标并在落盘侧重建 |
| nfs-s3 | 符号链接（按链接本身） | 部分 | 按链接本身保存为 .rclonelink 对象（link_a.rclonelink, broken_link.rclonelink，内容为链接目标）；对象存储无原生符号链接，需 rclone --links 约定恢复，非透明符号链接；参数 --links | 按 .rclonelink 约定恢复为真实符号链接，或对象清单记录符号链接目标并在落盘侧重建 |
| smb-s3 | 符号链接（按链接本身） | 不支持 | 不支持：SMB 协议不暴露符号链接（Samba 跟随 link_a 为普通对象，broken_link 缺失）；需源端清单或改用 SFTP/SSH 补齐 | 源端清单（SMB 不可见）或改用 SSH/SFTP 源；源侧无法读取时扫描阶段提示“符号链接不可保留”并列出（ST-07 风格清单） |
| sftp-s3 | 符号链接（按链接本身） | 不支持 | 不支持：rclone sftp 后端跟随符号链接复制为普通文件（link_a），broken_link 失败；--links 不生效，需属性同步步骤补齐 | 同上：源 manifest 记录 symlink 目标，rclone 加 --sftp-skip-links 避免跟随/失败，目标侧 ln -s 重建 |
| s3-s3 | 存储类型 STANDARD / STANDARD_IA | 部分 | rclone 支持 --s3-storage-class STANDARD_IA（以同名存储类发送），但 MinIO 拒绝：2026/12/15 07:26:42 ERROR : special 名称.txt: Failed to copy: operation error S3: PutObject, https response error StatusCode: 400, RequestID: 18F15CA7D088295E, HostID: dd9025bab4ad464b049177c95eb6ebf3 | rclone 以 --s3-storage-class 同名映射；MinIO 不支持 STANDARD_IA，真实四云以厂商 SDK/API 复核并可在 rclone 后属性同步步骤中 CopyObject 修正存储类 |

## 5. PRD 3.10.1 全部源 / 目标组合清单

### 5.1 对象存储组合（24 条）

| 源 | 目标 | 测试方式 / 代表验证 | 状态 | 待真实环境复核项 |
|---|---|---|---|---|
| 阿里云 OSS | 阿里云 OSS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| 阿里云 OSS | 华为云 OBS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| 阿里云 OSS | 腾讯云 COS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| 阿里云 OSS | 天翼云对象存储 ZOS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |
| 华为云 OBS | 阿里云 OSS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| 华为云 OBS | 华为云 OBS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| 华为云 OBS | 腾讯云 COS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| 华为云 OBS | 天翼云对象存储 ZOS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |
| 腾讯云 COS | 阿里云 OSS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| 腾讯云 COS | 华为云 OBS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| 腾讯云 COS | 腾讯云 COS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| 腾讯云 COS | 天翼云对象存储 ZOS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |
| 天翼云对象存储 ZOS | 阿里云 OSS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| 天翼云对象存储 ZOS | 华为云 OBS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| 天翼云对象存储 ZOS | 腾讯云 COS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| 天翼云对象存储 ZOS | 天翼云对象存储 ZOS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；源云账号待提供；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |
| MinIO | 阿里云 OSS | 已用 MinIO(minio-src)→MinIO(minio-dst) 独立实例实测（组合 s3-s3，--metadata）；目标云以同一 S3 兼容端点代表 | 代表环境通过；待真实环境复核 | 已用 MinIO 源桶实测（s3-s3）；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| MinIO | 华为云 OBS | 已用 MinIO(minio-src)→MinIO(minio-dst) 独立实例实测（组合 s3-s3，--metadata）；目标云以同一 S3 兼容端点代表 | 代表环境通过；待真实环境复核 | 已用 MinIO 源桶实测（s3-s3）；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| MinIO | 腾讯云 COS | 已用 MinIO(minio-src)→MinIO(minio-dst) 独立实例实测（组合 s3-s3，--metadata）；目标云以同一 S3 兼容端点代表 | 代表环境通过；待真实环境复核 | 已用 MinIO 源桶实测（s3-s3）；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| MinIO | 天翼云对象存储 ZOS | 已用 MinIO(minio-src)→MinIO(minio-dst) 独立实例实测（组合 s3-s3，--metadata）；目标云以同一 S3 兼容端点代表 | 代表环境通过；待真实环境复核 | 已用 MinIO 源桶实测（s3-s3）；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |
| 其他 S3 兼容存储 | 阿里云 OSS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；以 MinIO 代表；待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类） |
| 其他 S3 兼容存储 | 华为云 OBS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；以 MinIO 代表；待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类） |
| 其他 S3 兼容存储 | 腾讯云 COS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；以 MinIO 代表；待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类） |
| 其他 S3 兼容存储 | 天翼云对象存储 ZOS | S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测 | 待真实环境复核（源云账号） | S3 兼容模式；以 MinIO 代表；待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类） |

### 5.2 文件组合（40 条）

| 源 | 目标 | 测试方式 / 代表验证 | 状态 | 待真实环境复核项 |
|---|---|---|---|---|
| Linux 主机目录（SSH / SFTP） | 阿里云 NAS（NFS） | SFTP 源→NFSv4 目标已实测（sftp-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash） |
| Linux 主机目录（SSH / SFTP） | 华为云 SFS（NFS） | SFTP 源→NFSv4 目标已实测（sftp-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash） |
| Linux 主机目录（SSH / SFTP） | 腾讯云 CFS（NFS） | SFTP 源→NFSv4 目标已实测（sftp-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash） |
| Linux 主机目录（SSH / SFTP） | 天翼云弹性文件服务（NFS） | SFTP 源→NFSv4 目标已实测（sftp-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash） |
| Linux 主机目录（SSH / SFTP） | 阿里云 OSS | SFTP 源→MinIO S3 目标已实测（sftp-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实 OSS 账号复核（S3 兼容端点、元数据） |
| Linux 主机目录（SSH / SFTP） | 华为云 OBS | SFTP 源→MinIO S3 目标已实测（sftp-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实 OBS 账号复核（S3 兼容端点、元数据） |
| Linux 主机目录（SSH / SFTP） | 腾讯云 COS | SFTP 源→MinIO S3 目标已实测（sftp-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实 COS 账号复核（S3 兼容端点、元数据） |
| Linux 主机目录（SSH / SFTP） | 天翼云对象存储 ZOS | SFTP 源→MinIO S3 目标已实测（sftp-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）；待真实 ZOS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv3，只读挂载） | 阿里云 NAS（NFS） | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv3，只读挂载） | 华为云 SFS（NFS） | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv3，只读挂载） | 腾讯云 CFS（NFS） | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv3，只读挂载） | 天翼云弹性文件服务（NFS） | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv3，只读挂载） | 阿里云 OSS | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实 OSS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv3，只读挂载） | 华为云 OBS | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实 OBS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv3，只读挂载） | 腾讯云 COS | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实 COS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv3，只读挂载） | 天翼云对象存储 ZOS | 脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功 | 待真实环境复核（NFSv3 客户端内核限制） | 未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核；待真实 ZOS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv4，只读挂载） | 阿里云 NAS（NFS） | NFS 源→NFSv4 目标已实测（组合 nfs-nfs，目标以本地 NFSv4 服务代表云 NAS） | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv4，只读挂载） | 华为云 SFS（NFS） | NFS 源→NFSv4 目标已实测（组合 nfs-nfs，目标以本地 NFSv4 服务代表云 NAS） | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv4，只读挂载） | 腾讯云 CFS（NFS） | NFS 源→NFSv4 目标已实测（组合 nfs-nfs，目标以本地 NFSv4 服务代表云 NAS） | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv4，只读挂载） | 天翼云弹性文件服务（NFS） | NFS 源→NFSv4 目标已实测（组合 nfs-nfs，目标以本地 NFSv4 服务代表云 NAS） | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash） |
| NFS 共享（NFSv4，只读挂载） | 阿里云 OSS | NFSv4 源→MinIO S3 目标已实测（nfs-s3） | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实 OSS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv4，只读挂载） | 华为云 OBS | NFSv4 源→MinIO S3 目标已实测（nfs-s3） | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实 OBS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv4，只读挂载） | 腾讯云 COS | NFSv4 源→MinIO S3 目标已实测（nfs-s3） | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实 COS 账号复核（S3 兼容端点、元数据） |
| NFS 共享（NFSv4，只读挂载） | 天翼云对象存储 ZOS | NFSv4 源→MinIO S3 目标已实测（nfs-s3） | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）；待真实 ZOS 账号复核（S3 兼容端点、元数据） |
| SMB 共享（SMB 2.1+） | 阿里云 NAS（NFS） | SMB 源→NFSv4 目标已实测（smb-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash） |
| SMB 共享（SMB 2.1+） | 华为云 SFS（NFS） | SMB 源→NFSv4 目标已实测（smb-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash） |
| SMB 共享（SMB 2.1+） | 腾讯云 CFS（NFS） | SMB 源→NFSv4 目标已实测（smb-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash） |
| SMB 共享（SMB 2.1+） | 天翼云弹性文件服务（NFS） | SMB 源→NFSv4 目标已实测（smb-nfs）；权限位/属主/符号链接不支持需补齐 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash） |
| SMB 共享（SMB 2.1+） | 阿里云 OSS | SMB 源→MinIO S3 目标已实测（smb-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实 OSS 账号复核（S3 兼容端点、元数据） |
| SMB 共享（SMB 2.1+） | 华为云 OBS | SMB 源→MinIO S3 目标已实测（smb-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实 OBS 账号复核（S3 兼容端点、元数据） |
| SMB 共享（SMB 2.1+） | 腾讯云 COS | SMB 源→MinIO S3 目标已实测（smb-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实 COS 账号复核（S3 兼容端点、元数据） |
| SMB 共享（SMB 2.1+） | 天翼云对象存储 ZOS | SMB 源→MinIO S3 目标已实测（smb-s3）；符号链接/权限位需补齐 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）；待真实 ZOS 账号复核（S3 兼容端点、元数据） |
| Windows 主机目录（经 SMB） | 阿里云 NAS（NFS） | Windows SMB 以 Linux Samba 代表（smb-nfs）；Windows 特有语义未实测 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash） |
| Windows 主机目录（经 SMB） | 华为云 SFS（NFS） | Windows SMB 以 Linux Samba 代表（smb-nfs）；Windows 特有语义未实测 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash） |
| Windows 主机目录（经 SMB） | 腾讯云 CFS（NFS） | Windows SMB 以 Linux Samba 代表（smb-nfs）；Windows 特有语义未实测 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash） |
| Windows 主机目录（经 SMB） | 天翼云弹性文件服务（NFS） | Windows SMB 以 Linux Samba 代表（smb-nfs）；Windows 特有语义未实测 | 代表环境已实测（本地 NFSv4）；待真实云 NAS 复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash） |
| Windows 主机目录（经 SMB） | 阿里云 OSS | Windows SMB 以 Linux Samba 代表（smb-s3）；Windows 特有语义未实测 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实 OSS 账号复核（S3 兼容端点、元数据） |
| Windows 主机目录（经 SMB） | 华为云 OBS | Windows SMB 以 Linux Samba 代表（smb-s3）；Windows 特有语义未实测 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实 OBS 账号复核（S3 兼容端点、元数据） |
| Windows 主机目录（经 SMB） | 腾讯云 COS | Windows SMB 以 Linux Samba 代表（smb-s3）；Windows 特有语义未实测 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实 COS 账号复核（S3 兼容端点、元数据） |
| Windows 主机目录（经 SMB） | 天翼云对象存储 ZOS | Windows SMB 以 Linux Samba 代表（smb-s3）；Windows 特有语义未实测 | 代表环境已实测（MinIO S3）；待真实云对象存储复核 | 待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测；待真实 ZOS 账号复核（S3 兼容端点、元数据） |

## 6. 环境限制与待真实环境复核项

- rclone 版本固定：`v1.76.1`（下载地址与 SHA256 校验见 `deploy/test/t0-09/fetch-rclone.sh`）。
- MinIO 镜像：`ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z`（ADR-15），两独立实例 `minio-src` / `minio-dst`。
- MinIO 存储类：拒绝 `STANDARD_IA`（400 InvalidStorageClass），无法在本地验证低频访问存储类；真实四家云待复核。
- NFSv3：failed（mount.nfs: Protocol not supported）
- NFSv4：源只读挂载=ok，目标挂载=ok；源/目标 NFS 服务 export 使用 no_root_squash 以验证 UID/GID 保留，真实云 NAS 的 root squash 需配置映射或非 root 属主。
- SMB：使用 Samba（SMB2/3）与 rclone 原生 `smb` 后端（go-smb2）；Docker Desktop macOS 内核不支持 CIFS 挂载，故未用 mount.cifs 验证。
- SFTP：OpenSSH `internal-sftp` 以 root 密钥登录，模拟 Linux 主机目录 SSH/SFTP 源。
- 待用户提供云账号：阿里云 OSS、华为云 OBS、腾讯云 COS、天翼云 ZOS 的测试桶与只读/读写 AK/SK；四家云文件存储（NAS/SFS/CFS/弹性文件服务）的挂载点与 NFS 版本。
- 待真实环境复核：四家云对象存储元数据头（x-oss-meta-/x-obs-meta-/x-cos-meta- 等）、Content-Disposition 支持、STANDARD_IA 存储类；四家云 NAS root squash 与 NFS 版本；Windows SMB 重解析点与权限；NFSv3 客户端；SFTP/SMB 大文件吞吐。

## 7. 复现

```bash
bash deploy/test/t0-09/fetch-rclone.sh          # 下载并 SHA256 校验 rclone v1.76.1
bash deploy/test/t0-09/run.sh                  # 启动 compose 并执行全部代表性组合
bash deploy/test/t0-09/down.sh                 # 清理环境
```

原始结果 JSON：`node/test/results/t0-09-results.json`；脚本：`deploy/test/t0-09/harness.py`。
