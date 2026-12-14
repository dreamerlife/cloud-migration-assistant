# 变更记录

格式参照 Keep a Changelog，版本遵循语义化版本。

## [未发布]

### 新增

- 项目骨架：前端、控制台服务、节点、db-sync、协议、部署与 CI
- 开发环境检查 `make dev-check`（JDK 21、Maven、Go、Node.js、Docker、protoc 及插件）与脚本测试 `make test-scripts`；新增 `make verify`、`make build`、`make help`；README 补充环境配置与首次构建（T0-01）

### 修复

- 固定 maven-surefire-plugin 3.4.0，使 ArchUnit 测试实际执行（skeleton-build）
