# ADR-12：rclone 属性保留能力验证与属性同步补齐方案

| 项 | 内容 |
|---|---|
| 状态 | 已采纳（门禁：rclone 单独不满足部分 ST-06 组合，采用 rclone + 属性同步步骤） |
| 日期 | 2026-12-15 |
| 关联任务 | T0-09（需求 ST-06、ST-07；PRD 3.10.1） |

## 背景

PRD 3.10.1 规定了对象存储与文件迁移的源 / 目标组合，ST-06 要求迁移时保留：

- 文件：修改时间、空目录；目标为文件存储时保留 POSIX 权限位、属主和属组（UID / GID）；符号链接按链接本身复制；硬链接按独立文件复制。
- 对象：Content-Type、Content-Encoding、Cache-Control、Content-Disposition 和用户自定义元数据；标准、低频访问存储类型按同名类型映射。

实施计划第 8 章门禁：T0-09 若 rclone 属性保留不满足 ST-06，则对不满足的组合在 rclone 之后补一个属性同步步骤。本任务以固定版本 rclone 在本地/Docker 环境逐组合实测（写源 → rclone 同步 → 读目标比对），输出组合 × 属性矩阵，并给出补齐方案与封装实现。

## 决策

1. **固定版本**：固定使用 **rclone v1.76.1**（测试日期最新稳定版）。`deploy/test/t0-09/fetch-rclone.sh` 从固定 GitHub Release URL 下载并校验 SHA256（不提交二进制）：
   - `rclone-v1.76.1-linux-amd64.zip`：`76e009a1d5d9325eeec3f9e0f6140c48f7b06a8cc66cec4d8ce8f1024ffa6c31`
   - `rclone-v1.76.1-osx-arm64.zip`：`f8a11796fca19cf93e8f2ea9975c63ce976b48975af3f3ccf734441479eac292`
   迁移执行节点镜像（T7-01）应固定该版本二进制并校验 SHA256，不使用基础镜像自带版本。
2. **推荐参数**（封装于 `node/internal/migration/rclone` 的 `Options`，测试脚本使用相同参数）：
   - 文件→文件（本地/NFS/SFTP/SMB → 本地/NFS）：`--metadata --links --create-empty-src-dirs --transfers 16 --checkers 8`。
   - 文件→对象存储：在上述基础上增加 `--s3-directory-markers --s3-upload-cutoff 100M --s3-chunk-size 16M`（ST-04 要求 ≥ 100 MB 分片上传；`--s3-directory-markers` 保留空目录）。
   - 对象→对象：`--metadata --s3-upload-cutoff 100M --s3-chunk-size 16M --transfers 16 --checkers 8`；存储类型映射使用 `--s3-storage-class STANDARD` / `STANDARD_IA`（或在 remote 配置 `storage_class`）。
   - 文件→文件保留 UID/GID 需迁移进程以 root 或具备 `CAP_CHOWN` / `CAP_DAC_OVERRIDE` 运行；NFS 目标 export 需允许 root（`no_root_squash`）或在目标侧做 UID/GID 映射；NFS 源按 PRD 只读挂载可正常读取。
3. **验证结果**（2026-12-15，Docker Desktop macOS arm64 容器，11 个代表性组合实跑，完整矩阵见 [ADR-12 支持矩阵](attachments/ADR-12-支持矩阵.md)，原始数据 `node/test/results/t0-09-results.json`）：
   - **文件→文件**：
     - 本地→本地、本地→NFSv4、NFSv4（只读源）→NFSv4：mtime、空目录、权限位、UID/GID、符号链接（含悬空链接，按链接本身）、硬链接（复制为独立文件）、中文/特殊字符名、多级目录、105 MiB 大文件**全部支持**。
     - SMB→NFS / SMB→本地：mtime、空目录、硬链接独立复制、中文/特殊字符名、多级目录、大文件支持；**POSIX 权限位、UID/GID、符号链接不支持**（rclone `smb` 后端/协议不携带 POSIX 属性，Samba 跟随符号链接，悬空链接不可见）。
     - SFTP（Linux 主机目录 SSH/SFTP）→NFS：mtime、空目录、硬链接、中文/特殊字符名、多级目录、大文件支持；**POSIX 权限位、UID/GID、符号链接不支持**（rclone v1.76.1 `sftp` 后端 `--metadata` 不写入 mode/uid/gid，默认跟随符号链接，悬空链接导致该文件复制失败、rclone 退出码 1，`--links` 不生效）。
   - **文件→对象存储（MinIO S3 兼容目标）**：
     - 修改时间通过 `--metadata` 写入 `x-amz-meta-mtime`（与源一致）；空目录通过 `--s3-directory-markers` 保留为 0 字节目录标记对象（rclone 为所有目录生成标记对象，ST-09 对象计数需忽略以 `/` 结尾的标记）；硬链接独立复制、中文/特殊字符键名、多级前缀、105 MiB 分片上传（ETag 含 `-`，默认 `--s3-upload-cutoff 100M --s3-chunk-size 16M`）支持。
     - 符号链接：本地/NFS 源通过 `--links` 保存为 `.rclonelink` 对象（内容为链接目标），**部分支持**（对象存储无原生符号链接，仅 rclone 约定）；SMB/SFTP 源**不支持**（跟随复制为普通对象/悬空链接失败）。
     - 对象属性（Content-Type 等）源为文件系统，不适用；Content-Type 由 rclone 按扩展名推断；POSIX 权限位/属主对对象目标不适用（ST-06 仅要求目标为文件存储时保留；本地/NFS 源经 `--metadata` 额外写入 `x-amz-meta-mode/uid/gid`）。
   - **对象→对象（MinIO→MinIO 独立实例，代表四家云对象存储）**：Content-Type、Content-Encoding、Cache-Control、Content-Disposition、用户自定义元数据（`x-amz-meta-*`）**全部支持**（`--metadata`）；中文/特殊字符键名、多级前缀、105 MiB 分片对象支持且实测 ETag 保持一致。**存储类型部分支持**：rclone 能通过 `--s3-storage-class` 发送同名存储类，但 MinIO 拒绝 `STANDARD_IA`（400 `InvalidStorageClass`），无法本地验证低频访问映射，四家云待真实环境复核。
   - **未通过 / 部分通过 ST-06 的组合**：SMB 源（文件→文件/对象）的权限位、UID/GID、符号链接；SFTP 源（文件→文件/对象）的权限位、UID/GID、符号链接；本地/NFS→对象的符号链接（`.rclonelink` 约定）；对象间存储类型（MinIO 限制，待真实云复核）；文件→对象空目录依赖 `--s3-directory-markers` 且产生目录标记对象。
4. **门禁执行：rclone 之后增加属性同步步骤**（入口已封装在 `node/internal/migration/rclone`，T7-10 编排器调用）：
   - **文件属性同步（SFTP / SMB / 复核兜底）**：
     - 传输前生成源端属性清单 `SourceManifest`：`{相对路径, 类型(文件/目录/符号链接), mode, uid, gid, mtime, size, link_target}`。
       - SFTP/SSH 源（PRD 复用采集凭据，具备 SSH 通道）：定位/遍历时通过 SSH 执行只读 `find -printf` 或 SFTP `stat/lstat` 采集清单（不依赖 rclone）。
       - SMB 源：SMB 协议不暴露 POSIX mode/uid/gid，Linux Samba 共享若有对应 SSH 凭据则经 SSH 采集清单；仅有 SMB 时权限位与属主按任务目标策略（默认/指定目标 UID:GID 与权限掩码）统一设置；Windows 主机目录经 SMB 时通过该主机 WinRM（复用采集通道）枚举重解析点/符号链接目标，POSIX 属主按目标策略设置；无法获取清单时在扫描阶段将“符号链接/权限位不可保留”列入不迁移项/风险提示（ST-07 清单风格）。
     - rclone 复制时对 SFTP 源启用 `--sftp-skip-links`（避免跟随符号链接与悬空链接失败），SMB 源保持默认；复制完成后由 `AttributeSyncer` 按清单补齐：
       - 文件/目录：`chown uid:gid`、`chmod mode`、`touch -c -d <mtime>`（命令生成见 `BuildFileFixCommands`，按源/目标实际差异只执行缺失项，顺序 chown → chmod → touch，避免 chown 清除 setuid 位）；目标为 NFS 时需 `no_root_squash` 或由目标属主账号执行。
       - 符号链接：`rm -f` + `ln -s <link_target> <path>` 按链接本身重建（`BuildFileFixCommands` 对符号链接差异返回重建命令）。
       - 硬链接保持独立文件（不重建硬链接关系，符合 ST-06）。
     - 本地/NFS→本地/NFS 已全部满足，属性同步步骤作为校验兜底（比对不一致时执行相同命令）；本地/NFS→对象无需 POSIX 补齐，仅保留 `.rclonelink` 与空目录标记约定。
   - **对象元数据同步（对象→对象 / 文件→对象可选）**：
     - rclone `--metadata` 已覆盖 MinIO 实测的全部 ST-06 对象属性；对四家云（OSS/OBS/COS/ZOS）因 provider 映射差异可能未保留的 Content-Type/Content-Encoding/Cache-Control/Content-Disposition/用户元数据/存储类，rclone 后按需执行 `AttributeSyncer.FixObjectMetadata`：生成 S3 `CopyObject` 原位复制请求（`PUT /{bucket}/{key}`，`x-amz-copy-source`、`x-amz-metadata-directive: REPLACE`、Content-* 头、`x-amz-meta-*`、`x-amz-storage-class`），由目标云 SDK（或 SigV4 签名器）签名后发送；厂商私有元数据头（OSS `x-oss-meta-*`、OBS `x-obs-meta-*`、COS `x-cos-meta-*`）由对应 SDK/适配器转换。
     - CopyObject 限制：单次复制对象 ≤ 5 GB，超过需分片复制并在 `CompleteMultipartUpload` 保留元数据，T7-10 对 >5 GB 对象使用厂商 SDK 分片复制方案；元数据替换复制可能改变对象 ETag，T7-12 校验需兼容（见影响）。
     - 存储类型：`--s3-storage-class` 按同名映射（STANDARD ↔ STANDARD_IA）；若源对象存储类需在目标保留且 rclone 未自动携带，由属性同步步骤以 CopyObject `x-amz-storage-class` 修正或使用 `--s3-storage-class` 任务级覆盖；归档/冷归档（GLACIER/DEEP_ARCHIVE）对象按 ST-07 不迁移。
   - **属性同步执行入口**：`node/internal/migration/rclone/attributes.go` 提供 `BuildFileFixCommands`、`AttributeSyncer.FixFile`、`BuildObjectMetadataFixRequest`、`AttributeSyncer.FixObjectMetadata`，命令执行与 S3 请求发送均通过接口注入，T7-10 编排器在 rclone 成功后、校验前调用，并记录补齐日志与失败清单。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| rclone v1.76.1 + 属性同步步骤（采纳） | 对象/文件统一引擎；已验证对象元数据与本地/NFS 文件属性全保留；补齐步骤可针对 SFTP/SMB/厂商差异做增量修复，接口可单测 | 需要实现源端 manifest 采集与目标补齐；属性同步步骤增加少量传输后处理时间与失败面 |
| 仅用 rclone，不补属性同步 | 实现最少 | SFTP/SMB 源的权限位、属主、符号链接不满足 ST-06；对象存储类与厂商元数据无法保证；门禁不通过 |
| 文件迁移改用 rsync / tar over SSH | 本地/NFS/SFTP 文件属性保留成熟 | 不支持对象存储目标与 S3→S3；SMB/Windows 与四家云对象存储需另一套引擎；与 PRD 统一 rclone 引擎要求不符 |
| 迁移引擎完全改用厂商 SDK 自研 | 可精细控制属性与校验 | 工程量大、对象列举/并发/断点续传/限速需重做；不满足迭代 7 周期 |
| 对所有文件使用 tar 打包传输 | 保留 POSIX 属性、符号链接与硬链接 | 对象目标无意义；大目录随机读/增量/断点续传差；无法保留 ST-05 增量语义 |

## 验证数据

验证日期 2026-12-15，本机 macOS 14 arm64 / Docker Desktop（容器内核 `6.10.11-linuxkit` aarch64），rclone v1.76.1（SHA256 校验通过）。验证环境与脚本在 `deploy/test/t0-09/`，原始结果在 `node/test/results/t0-09-results.json`，自动生成的完整矩阵在 [ADR-12 支持矩阵](attachments/ADR-12-支持矩阵.md)。

- **测试数据集**：多级目录（`nested/l1/l2/l3`、`docs/2026`）、空目录（`empty_dir`）、中文与特殊字符文件名（`中文 文件.txt`、`a b#c$d.txt`）、105 MiB 大文件（`big/105mb.bin`，>100 MiB 触发分片）、不同权限位（0640/0604/0660/0600/0750/0705 等）与 UID/GID（1001:1002、1003:1004、1005:1006）、符号链接（`link_a`、悬空 `broken_link`）、硬链接（`a.txt` 与 `hard_b.txt` 同 inode）、对象自定义元数据（`x-amz-meta-author/project/custom-key`）与 Content-Type/Content-Encoding/Cache-Control/Content-Disposition。
- **执行的代表性组合（11 个）**：本地→本地、本地→NFSv4、NFSv4（只读源）→NFSv4、SMB→NFSv4、SMB→本地、SFTP→NFSv4、本地→S3(MinIO)、NFSv4→S3(MinIO)、SMB→S3(MinIO)、SFTP→S3(MinIO)、S3(MinIO 实例1)→S3(MinIO 实例2)。每个组合自动化执行“写源 → rclone 同步 → 读目标比对”，结果与说明见附件矩阵。
- **PRD 3.10.1 全量清单**：附件矩阵第 5 节逐一列出对象存储 6 源 × 4 目标 = 24 条、文件 5 源（Linux SSH/SFTP、NFSv3、NFSv4、SMB、Windows SMB）× 4 云文件存储 + 4 云对象存储 = 40 条，共 64 条，并说明测试方式与待真实环境复核项。
- **环境限制（如实记录）**：
  - NFSv3：Docker Desktop macOS 虚拟内核的 NFS 客户端不支持 v3（`mount -t nfs -o vers=3` 报 `Protocol not supported`），本机未实跑 NFSv3 源；NFSv4 只读源与目标实测通过；脚本在具备 NFSv3 客户端的 Linux 宿主会探测并自动执行 `nfs3-nfs` 组合。
  - NFS UID/GID：NFS 服务 export 配置 `no_root_squash` 以验证属主保留；真实云 NAS 若启用 root squash，需目标侧 UID/GID 映射或特权挂载，已在待复核项列出。
  - SMB：Docker Desktop 内核不支持 CIFS 挂载（实测 `mount.cifs` 失败），验证使用 rclone 原生 `smb` 后端连接 Samba（SMB2/3，`server min protocol = SMB2_10`）代表 SMB 2.1+ 源；生产节点可使用 `cifs-utils` 挂载或 rclone smb 后端（待真实共享复核）。
  - MinIO 存储类：MinIO `RELEASE.2025-10-15T17-29-55Z` 拒绝 `x-amz-storage-class: STANDARD_IA`（400 `InvalidStorageClass`），且 HEAD 不返回默认 `STANDARD` 头；标准对象按默认 STANDARD 处理，低频访问映射只在真实四云复核。
  - 四家云对象存储（OSS/OBS/COS/ZOS）与四家云文件存储（NAS/SFS/CFS/弹性文件服务）无测试账号，均以 S3 兼容端点（MinIO 两实例）与本地 NFSv4 服务代表验证，状态标注“待真实环境复核”。
  - Windows 主机目录经 SMB 以 Linux Samba 共享代表，Windows 重解析点/符号链接与 NTFS ACL（ST-07 不迁移）未实测。
- **代码与测试**：`node/internal/migration/rclone` 实现参数构造、remote 配置（local/s3/sftp/smb/NFS 挂载，口令按 rclone obscure 算法混淆）、进程执行注入、rclone rcd JSON-RPC 客户端、JSON 日志进度解析、文件/对象属性补齐入口；32 个 Go 测试函数，语句覆盖率 **95.3%**；`go vet ./...`、`gofmt -l .`、`go test -race ./...`、`golangci-lint run` 通过；脚本通过 shellcheck 0.12.0；Trivy v0.70.0 HIGH/CRITICAL（ignore-unfixed）无新增依赖漏洞（未新增 Go 依赖）。

## 影响

- **T7-01（迁移执行节点镜像）**：将 rclone 固定为 v1.76.1（下载预编译包并校验 SHA256，或用同版本 RPM/镜像层），不要依赖 `apt install rclone` 的发行版版本；镜像需包含 `nfs-common`、`cifs-utils` 与具备 chown/chmod/touch 的 coreutils。
- **T7-04 / T7-05（源与目标接入）**：remote 配置由本包 `RemoteConfig` 生成；四家云 provider 映射：OSS→`Alibaba`、OBS→`HuaweiOBS`、COS→`TencentCOS`、ZOS/MinIO/其他 S3→`Other`/`Minio`；NFS 通过挂载（`NFSMount.MountArgs`）后按 local 远端访问；SFTP 注意 v1.76.1 需 `--sftp-skip-links` 配合属性同步步骤。
- **T7-08（全量）**：对象上传默认 `--s3-upload-cutoff 100M --s3-chunk-size 16M` 满足 ST-04 ≥100 MB 分片；并发 16/小文件 64 可由 `Options.Transfers` 配置（1–64 校验）。
- **T7-10（属性保留与不迁移项）**：必须实现本 ADR 第 4 节属性同步步骤：传输前生成 `SourceManifest`（SSH/SFTP/WinRM 清单），rclone 成功后调用 `AttributeSyncer.FixFile` / `FixObjectMetadata`；扫描/任务详情将 SMB/Windows 不可获取的符号链接与权限信息列入提示或不迁移项清单。
- **T7-12（校验）**：文件权限位/属主/mtime 校验应以 `SourceManifest` 为期望值（对象校验仍按大小/ETag）；文件→对象启用 `--s3-directory-markers` 时目标会多出以 `/` 结尾的 0 字节目录标记对象，数量校验需忽略目录标记；大对象元数据修复（CopyObject REPLACE）可能改变 ETag，分片对象校验必要时回退大小或内容 MD5/SHA256。
- **T7-15（前端数据迁移页）**：新建任务/任务详情应展示属性保留能力提示：SFTP/SMB 源需属性同步步骤、文件→对象符号链接以 `.rclonelink` 保存、待真实云复核项在首次对接各云时补齐。
- **T7-09（增量）**：属性同步步骤应为幂等操作，增量后仅对变更文件重放；S3 元数据修复会触发 CopyObject 并更新对象修改时间，需纳入增量变更判定说明。
- **文档与运维**：新增 `docs/ops/rclone.md` 记录迁移节点 rclone 版本、参数、remote 配置与属性同步步骤；`docs/REQUIREMENTS.md` 与 `docs/ARCHITECTURE.md` 未修改。门禁结论：**rclone 单独对 SFTP/SMB 源与对象存储类不满足 ST-06；按门禁要求采用“rclone + 属性同步步骤”补齐，门禁通过**；四家云与 NFSv3/Windows 真实环境项在 T7-04/T7-05/T7-10 联调时复核。

## 待真实环境复核项（需用户提供）

| 项 | 需要的资源 | 复核内容 |
|---|---|---|
| 阿里云 OSS / 华为云 OBS / 腾讯云 COS / 天翼云 ZOS（源与目标） | 每家测试桶 + AK/SK（读写分离/只读源、可写目标），Endpoint 与地域 | 对象元数据头（`x-oss-meta-*` / `x-obs-meta-*` / `x-cos-meta-*` / ZOS）、Content-Disposition、Content-Encoding、STANDARD/STANDARD_IA 存储类映射、跨云复制、>100 MB 分片与 ETag |
| 阿里云 NAS / 华为云 SFS / 腾讯云 CFS / 天翼云文件服务 | 每家 NFS 挂载点、NFS 版本（v3/v4）、导出权限（root squash 配置） | NFSv3/v4 挂载、mtime/空目录/权限位/UID/GID/符号链接、root squash 下属性同步步骤的权限映射 |
| NFSv3 源 | Linux 宿主（具备 NFSv3 客户端内核模块） | `deploy/test/t0-09/run.sh` 自动探测并执行 `nfs3-nfs` 组合 |
| Windows 主机目录经 SMB | Windows Server 测试机与 SMB 共享、WinRM 凭据 | 重解析点/符号链接、权限/属主策略、SMB 2.1/3.x 实际表现 |
