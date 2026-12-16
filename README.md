# 云迁移助手（Cloud Migration Assistant）

需求：[`docs/REQUIREMENTS.md`](docs/REQUIREMENTS.md)（PRD V1.5）　架构：[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)（V1.5）　实施计划与任务进展：[`IMPLEMENTATION.md`](IMPLEMENTATION.md)　迭代报告：[`iterations/`](iterations/)　变更记录：[`CHANGELOG.md`](CHANGELOG.md)　工程技术文档：[`docs/`](docs/README.md)（界面规范 QDS-FE v1.1.0）

## 目录

| 目录 | 内容 | 技术 |
|---|---|---|
| `web/` | 管理控制台前端 | Vue 3、Vite、TypeScript、Element Plus、UnoCSS |
| `server/` | 控制台服务（Maven 多模块，模块化单体） | Java 21、Spring Boot 3 |
| `node/` | 采集节点、迁移执行节点、轻量 Agent | Go 1.26 |
| `db-sync/` | 数据库增量同步（Debezium 嵌入式） | Java 21 |
| `proto/` | 节点与控制台的 gRPC 协议 | Protocol Buffers |
| `deploy/` | SaaS（Helm）、私有化（Docker Compose）、离线包 | — |
| `scripts/` | 开发脚本（环境检查等）及其测试 | Bash |
| `docs/` | 工程技术文档（PRD、架构、接口、数据库、协议、ADR、运维、交付材料、界面规则） | Markdown |
| `iterations/` | 迭代交付报告与模板 | Markdown |
| `.github/workflows/` | GitHub Actions 流水线 | GitHub Actions |

仓库根目录文档：`README.md`（项目说明）、`CHANGELOG.md`（版本变更）、`IMPLEMENTATION.md`（一期实施计划与附录 B 任务进展）、`iterations/`（迭代报告）。

## 环境配置

### 1. 工具与版本

| 工具 | 版本 | macOS 安装 |
|---|---|---|
| JDK | 21（必须是 21，不接受 22 及以上） | `brew install --cask temurin@21` |
| Maven | ≥ 3.9 | `brew install maven` |
| Go | ≥ 1.26 | `brew install go` |
| Node.js | ≥ 22（含 npm） | `brew install node@22` |
| Docker | ≥ 24，守护进程运行中 | Docker Desktop 或 `brew install colima docker` |
| protoc | ≥ 3.21 | `brew install protobuf` |
| protoc-gen-go / protoc-gen-go-grpc | 最新 | `go install google.golang.org/protobuf/cmd/protoc-gen-go@latest`<br>`go install google.golang.org/grpc/cmd/protoc-gen-go-grpc@latest` |

Linux 使用发行版包管理器或官方二进制安装同等版本。

macOS 14 及更早版本已不在 Homebrew 预编译包的支持范围内，`brew install protobuf` 会连同 cmake、abseil 从源码编译，约需 15 ~ 25 分钟；下载卡住时可临时设置 `https_proxy` 后重试。

### 2. JAVA_HOME 与 PATH

本机装有多个 JDK 时，Maven 与 IDE 默认可能选中较新的版本，必须显式指定 JDK 21。

macOS（zsh）写入 `~/.zprofile`：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:/opt/homebrew/bin:$HOME/go/bin:$PATH"
```

Linux（bash）写入 `~/.bashrc` 与 `~/.profile`：

```bash
export JAVA_HOME=/usr/lib/jvm/temurin-21-jdk-amd64   # 以实际安装路径为准
export PATH="$JAVA_HOME/bin:$HOME/go/bin:$PATH"
```

- `/opt/homebrew/bin` 是 Apple 芯片 Homebrew 路径，Intel 机型为 `/usr/local/bin`。
- `$HOME/go/bin` 是 `go install` 的安装目录（`go env GOPATH` 加 `/bin`），protoc 插件在这里。
- IDE、脚本与编码智能体启动的非交互 shell 不读 `~/.zshrc`，配置写在 `~/.zprofile`（或 `~/.zshenv`）才会生效。
- 写入后新开终端，执行 `mvn -v`，确认 `Java version` 为 21。
- 装有 Anaconda 等自带 protoc 的环境时，其 `bin` 可能排在 Homebrew 之前，用 `type -a protoc` 确认实际命中的是 ≥ 3.21 的版本；必要时在 `~/.zshrc` 末尾再执行一次 `export PATH="/opt/homebrew/bin:$HOME/go/bin:$PATH"`。

### 3. 网络较慢时的镜像（可选）

```bash
npm config set registry https://registry.npmmirror.com
go env -w GOPROXY=https://goproxy.cn,direct
```

Maven 在 `~/.m2/settings.xml` 配置镜像（如阿里云 `https://maven.aliyun.com/repository/public`）。

## 首次构建

```bash
make dev-check   # 检查环境，全部 [ OK ] 后继续；[WARN] 不阻断构建
make verify      # 全部构建与测试
```

`make verify` 依次执行：环境检查及脚本测试、`npm ci && npm run build`、`mvn -B clean verify`、`go vet && go test`、db-sync 打包。首次运行需下载依赖，在正常网络下约 15 ~ 25 分钟；依赖已缓存时约 1 分钟。

## 本地开发

| 组件 | 前置 | 命令 |
|---|---|---|
| 依赖服务 | Docker | `make infra`（PostgreSQL 15、Redis 7、MinIO；PostgreSQL 首次初始化会创建非超级用户应用账号 `cma_app`，旧数据卷需执行 `deploy/compose/initdb/01-app-role.sh` 或重建卷） |
| 前端 | Node.js 22+ | `cd web && npm install && npm run dev` |
| 控制台服务 | JDK 21、Maven 3.9 | `cd server && mvn -pl cma-app -am spring-boot:run` |
| 节点 | Go 1.26 | `cd node && go run ./cmd/cma-node --mode=collect` |
| 协议代码 | protoc、protoc-gen-go、protoc-gen-go-grpc | Go：`make proto`（`make node`、`make lint`、`make verify` 自动执行）；Java：`mvn` 构建时由 protobuf-maven-plugin 生成。生成代码不入库 |

`make help` 列出全部命令。

## 测试

| 类型 | 命名 | 运行 | 说明 |
|---|---|---|---|
| 单元测试 | `*Test` | `mvn test`、`go test ./...` | 不依赖外部服务 |
| 集成测试 | `*IT`（`server/cma-app/src/test/java/com/cma/it/`） | `mvn verify` | 继承 `IntegrationTestBase`，由 Testcontainers 启动 PostgreSQL 15、Redis 7、MinIO，需要 Docker 运行中；`-DskipITs` 跳过 |

拉取 Docker Hub 镜像较慢时，可在 `~/.testcontainers.properties` 设置 `hub.image.name.prefix=<镜像加速地址>/`，或为 Docker 配置代理。

## 分支与提交

`main` 可发布；迭代内全部任务共用一个迭代分支 `feat/iter-N`，在本地小步提交与验证，迭代全部任务完成后连同迭代报告（`iterations/iteration-N.md`）一次性提 **1 个 PR**（每个迭代只触发 1 次 PR CI，详见 `IMPLEMENTATION.md` 第 9 章与 `docs/ops/ci.md` 第 5 节）；必要时的独立任务分支使用 `feat/<任务编号>-<描述>`，如 `feat/T4-06-sixr`；提交信息遵循 Conventional Commits 并写明任务编号与需求编号，如 `feat(T4-06, E-01): 6R 接入真实数据`。
