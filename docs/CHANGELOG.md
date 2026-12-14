# 变更记录

格式参照 Keep a Changelog，版本遵循语义化版本。

## [未发布]

### 新增

- 项目骨架：前端、控制台服务、节点、db-sync、协议、部署与 CI
- 开发环境检查 `make dev-check`（JDK 21、Maven、Go、Node.js、Docker、protoc 及插件）与脚本测试 `make test-scripts`；新增 `make verify`、`make build`、`make help`；README 补充环境配置与首次构建（T0-01）
- CI 流水线 `.github/workflows/ci.yml`（GitHub Actions，ADR-14）：lint、单元测试、Trivy 漏洞扫描与 SBOM、多架构镜像构建，`ci-ok` 汇总阻断合并；新增 ESLint、Checkstyle、golangci-lint 配置与 `make lint`；删除 `.ci/pipeline.yml`（T0-02）

### 修复

- 修复首次 lint 发现的 ESLint 2 处、Checkstyle 4 处、golangci-lint 2 处问题（T0-02）

- 固定 maven-surefire-plugin 3.4.0，使 ArchUnit 测试实际执行（skeleton-build）
