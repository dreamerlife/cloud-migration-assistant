# ADR-14：CI 平台采用 GitHub Actions

| 项 | 内容 |
|---|---|
| 状态 | 已采纳 |
| 日期 | 2026-12-14 |
| 关联任务 | T0-02 |

## 背景

架构 10.4 按 GitLab CI 编写流水线（`.ci/pipeline.yml`）。实施时代码托管确定为 GitHub，需要在合并请求上自动运行流水线并阻断失败的合并。

## 决策

- 代码托管 GitHub，流水线使用 GitHub Actions，定义在 `.github/workflows/ci.yml`；删除 `.ci/pipeline.yml`。
- 阶段与架构 10.4 保持一致：lint → test → scan → build；集成测试阶段在 T0-04 Testcontainers 基座就绪后并入 test 阶段（Testcontainers 直接使用执行机的 Docker，不再需要单独的 compose 启动步骤）。
- 镜像推送到 GitHub Container Registry（`ghcr.io/<owner>/cma-*`）；合并请求只构建不推送，`main` 推送 `edge` 与提交号标签，`v*` 标签推送同名版本标签。
- 多架构镜像用 buildx + QEMU；Go 与前端的编译阶段在构建机原生架构运行并交叉编译，避免模拟编译拖慢流水线。
- 分支保护把汇总任务 `ci-ok` 设为必需检查，任一阶段失败即阻断合并。
- 私有化离线包（原 `release:private`）在 T9 交付时作为发布工作流加入。

## 漏洞扫描门禁与豁免

- scan 阶段对 HIGH、CRITICAL 且已有修复版本的漏洞阻断（`ignore-unfixed`）。
- 修复顺序：先升级直接依赖的补丁 / 小版本；不行则在 `server/pom.xml`、`db-sync/pom.xml` 中覆盖传递依赖版本并注明原因。
- 只有当前主版本线没有修复、必须跨大版本（如 Spring Boot 4）才能修复的漏洞，才登记到仓库根目录 `.trivyignore`，每条写明组件、原因与复查日期，并用 `exp:` 设置到期日，到期后 CI 重新阻断。
- 2026-12-14 首次登记：Spring Framework 6.2.x 的 3 个 CRITICAL（仅 7.0.9 修复），复查日 2027-03-14。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| GitLab CI（原设计） | 与架构文档一致；自建可内网部署 | 需自建 GitLab 与 Runner，当前无现成环境 |
| GitHub Actions（采纳） | 托管执行机即开即用；ghcr 免费镜像仓库；Actions 生态成熟 | 托管执行机在境外，私有化交付时需另备内网流水线 |

## 验证数据

见 `docs/iterations/iteration-0.md` T0-02 验证记录（本地 actionlint 与首个合并请求的流水线运行结果）。

## 影响

- 架构 10.4 的流水线描述需在下次修订时改为本 ADR 的内容（与实施计划 1.1 的补充设计决定一并写回）。
- 私有化交付若要求内网构建，可按相同阶段改写为 GitLab CI，镜像构建命令不变。
