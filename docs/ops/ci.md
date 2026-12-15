# 持续集成

流水线：`.github/workflows/ci.yml`（ADR-14）。触发：合并请求、推送 `main`、推送 `v*` 标签、手动运行。

## 1. 阶段与任务

| 阶段 | 任务 | 内容 | 本地等价命令 |
|---|---|---|---|
| lint | lint-web | ESLint（`--max-warnings 0`）、vue-tsc 类型检查 | `make lint` |
| lint | lint-java | Checkstyle（`server/checkstyle.xml`） | `make lint` |
| lint | lint-go | golangci-lint v2（`node/.golangci.yml`：standard + gofmt） | `make lint`（仅 vet、gofmt） |
| lint | lint-scripts | shellcheck；dev-check 脚本测试 | `make test-scripts` |
| test | test-java | `mvn verify`；上传测试报告与控制台 jar | `cd server && mvn -B verify` |
| test | test-go | `go vet`、`go test -race` | `cd node && go test ./...` |
| test | test-web | `npm run build`、`npm run test`（Vitest，覆盖率阈值 60%） | `cd web && npm run build && npm run test` |
| test | build-db-sync | db-sync 打包并上传 jar | `make db-sync` |
| scan | scan | Trivy 文件系统扫描，HIGH / CRITICAL（已有修复版本）阻断；输出 CycloneDX SBOM（产物 `sbom`） | — |
| build | images | 4 个镜像：console、web、node-collect（amd64 + arm64），node-migrate（amd64） | — |
| — | ci-ok | 汇总以上全部任务，任一失败即失败 | — |

test-java 的 `mvn verify` 同时运行单元测试与集成测试（`*IT`，Testcontainers 使用执行机的 Docker），报告上传为产物 `test-reports`。

协议代码：lint-go、test-go 与 node-* 镜像任务先安装 protoc 与 Go 插件（版本见工作流 `env`）再执行 `make proto`；Java 协议代码由 Maven 构建时生成。

MinIO 镜像：工作流 `minio-image.yml` 在 `deploy/images/minio/` 变化或手动触发时构建并推送 `ghcr.io/<owner>/minio:<VERSION>`（ADR-15），推送后包需为公开。

漏洞豁免：只有必须跨大版本才能修复的漏洞登记在根目录 `.trivyignore`，每条写明组件、原因与 `exp:` 到期日，到期后 scan 重新阻断（ADR-14「漏洞扫描门禁与豁免」）。新增豁免须在合并请求中说明。

## 2. 镜像

| 镜像 | 推送条件 | 标签 |
|---|---|---|
| `ghcr.io/<owner>/cma-console`、`cma-web`、`cma-node-collect`、`cma-node-migrate` | 非合并请求 | 提交号；`main` 为 `edge`；`v*` 标签为同名版本 |

推送使用 `GITHUB_TOKEN`，无需额外密钥。

## 3. 阻断合并（分支保护）

仓库 Settings → Branches → 为 `main` 添加规则（或 Rulesets）：

- Require a pull request before merging
- Require status checks to pass：必需检查选 `ci-ok`；勾选 Require branches to be up to date
- Do not allow bypassing the above settings（按团队需要）

命令行等价（需 `gh` 已登录且有管理员权限）：

```bash
gh api -X PUT repos/<owner>/<repo>/branches/main/protection --input - <<'EOF'
{"required_status_checks":{"strict":true,"contexts":["ci-ok"]},
 "enforce_admins":true,
 "required_pull_request_reviews":{"required_approving_review_count":0},
 "restrictions":null}
EOF
```

## 4. 本地检查

分支保护对管理员同样生效，所有改动经合并请求进入 `main`。

### 工作流

```bash
actionlint .github/workflows/ci.yml   # brew install actionlint
```
