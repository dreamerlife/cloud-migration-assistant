# 迁移节点 rclone 配置与参数（T0-09，ADR-12）

> 迁移执行节点（T7-01）内置 rclone，负责 PRD 3.10 对象存储与文件迁移；属性保留验证结论与补齐方案见 `docs/adr/ADR-12-rclone属性保留补齐方案.md`。

## 1. 固定版本

- 版本：**rclone v1.76.1**
- 下载与 SHA256 校验：`deploy/test/t0-09/fetch-rclone.sh`
  - `rclone-v1.76.1-linux-amd64.zip`：`76e009a1d5d9325eeec3f9e0f6140c48f7b06a8cc66cec4d8ce8f1024ffa6c31`
  - `rclone-v1.76.1-osx-arm64.zip`：`f8a11796fca19cf93e8f2ea9975c63ce976b48975af3f3ccf734441479eac292`
- 二进制不提交仓库；T7-01 镜像构建时固定下载/复制并校验 SHA256，不以发行版 apt 包版本为准。

## 2. 推荐参数

| 场景 | 参数 |
|---|---|
| 文件→文件（本地/NFS/SFTP/SMB → 本地/NFS） | `--metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`；建议进程以 root 或 `CAP_CHOWN`/`CAP_DAC_OVERRIDE` 运行以保留 UID/GID |
| 文件→对象存储 | 文件参数 + `--s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`；空目录生成 0 字节目录标记对象 |
| 对象→对象 | `--metadata --s3-upload-cutoff 100M --s3-chunk-size 16M --transfers 16 --checkers 8`；存储类用 `--s3-storage-class STANDARD` / `STANDARD_IA` |
| SFTP 源 | 推荐 `--sftp-skip-links`，符号链接/权限位/属主由 rclone 之后的属性同步步骤按源清单补齐 |
| 限速（ST-08） | `--bwlimit 10M`–`10G` 或 `off` |
| 进度/日志 | `--use-json-log --stats 1s`（`ProgressTracker` 解析） |

参数封装在 `node/internal/migration/rclone.Options`（`DefaultOptions` / `ObjectOptions`，`Args(src,dst)`），并发数限制 1–64，大小参数按 rclone 的 1024 进制解析。

## 3. remote 配置

`rclone.RemoteConfig.Section()` 生成 rclone INI 配置（配置文件权限 0600，口令用 rclone obscure 算法混淆，不落明文）：

| 类型 | rclone 配置要点 |
|---|---|
| MinIO / 其他 S3 | `type = s3`，`provider = Minio` / `Other`，`endpoint`、`access_key_id`、`secret_access_key`、`force_path_style = true` |
| 阿里云 OSS | `type = s3`，`provider = Alibaba` |
| 华为云 OBS | `type = s3`，`provider = HuaweiOBS` |
| 腾讯云 COS | `type = s3`，`provider = TencentCOS` |
| 天翼云 ZOS | `type = s3`，`provider = Other` + Endpoint |
| SFTP | `type = sftp`，`host`、`port`、`user`、`pass`（obscured）或 `key_file` |
| SMB | `type = smb`，`host`、`port`、`user`、`pass`（obscured）、`domain` |
| NFS | rclone 无 NFS 后端：按 `NFSMount.MountArgs()` 挂载（`mount -t nfs -o vers=4[,ro] server:export mountpoint`），再以 `type = local` 访问挂载点路径 |
| 本地目录 | 直接使用本地路径，或 `type = local` remote + `name:path` |

## 4. 属性同步步骤（门禁要求）

rclone 之后、校验之前由 T7-10 编排器调用 `node/internal/migration/rclone`：

- `BuildFileFixCommands` / `AttributeSyncer.FixFile`：按源属性清单与目标实测差异生成并执行 `chown` → `chmod` → `touch -c -d`，符号链接差异用 `rm -f` + `ln -s` 重建；用于 SFTP/SMB 源及兜底复核。
- `BuildObjectMetadataFixRequest` / `AttributeSyncer.FixObjectMetadata`：生成 S3 `CopyObject` 原位复制请求（`x-amz-metadata-directive: REPLACE`，携带 Content-Type/Encoding/Cache-Control/Disposition、`x-amz-meta-*` 与 `x-amz-storage-class`），由目标云 SDK/SigV4 签名发送，用于四家云元数据/存储类补齐。
- 源端属性清单（`SourceManifest`）由 SSH/SFTP（Linux）或 WinRM（Windows）预扫描生成；SMB 协议不提供 POSIX 权限/属主/符号链接。

## 5. 验证与复核

- 本地复现：`bash deploy/test/t0-09/fetch-rclone.sh && bash deploy/test/t0-09/run.sh`（Docker Desktop 用 compose 启动 MinIO、NFSv4、Samba、OpenSSH SFTP；见 `deploy/test/t0-09/README.md`）。
- 结果：`node/test/results/t0-09-results.json`、`docs/adr/attachments/ADR-12-支持矩阵.md`。
- 待真实环境复核：四家云对象存储与文件存储账号、NFSv3 客户端（Linux 宿主）、Windows SMB 共享。
