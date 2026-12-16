# ADR-16：OpenAPI 文档由 springdoc 生成，前端类型随 OpenAPI 重新生成

| 项 | 内容 |
|---|---|
| 状态 | 已采纳 |
| 日期 | 2026-12-15 |
| 关联任务 | T0-05 |

## 背景

前端需要与后端接口约定保持一致的 TypeScript 类型；后端此前没有 OpenAPI 描述。实施计划要求 `/v3/api-docs` 可用、`docs/api/openapi.json` 可导出，并在后端接口变化后一条命令重新生成前端类型。

## 决策

- `cma-app` 引入 `springdoc-openapi-starter-webmvc-api` 2.8.17（对应 Spring Boot 3.5），提供 `GET /v3/api-docs`；接口描述由 springdoc 从 `@RestController` 自动扫描，元数据在 `cma-app` 的 `OpenApiConfig` 中定义。
- `SecurityConfig` 仅在 `dev`、`test`、`it` 环境免认证放行 `/v3/api-docs`、`/v3/api-docs/**`；其他环境（如 `prod`）沿用认证要求。`prod` 环境另在 `application-prod.yml` 中设置 `springdoc.api-docs.enabled=false`（2026-12-16 评审决定，生产关闭 OpenAPI 描述）。
- 根目录 `make openapi` 一条命令完成导出与生成：
  1. `cma-app` 的 `OpenApiExportTest` 以轻量 Spring 上下文启动（仅扫描控制器与 `OpenApiConfig`，排除数据源、Flyway、Redis、Security 自动配置），通过随机端口请求 `/v3/api-docs` 并写出 `docs/api/openapi.json`；
  2. `web` 执行 `npm run gen:api`，由 `openapi-typescript` 将 `docs/api/openapi.json` 生成为 `web/src/api/generated/schema.d.ts`。
- `docs/api/openapi.json` 与 `web/src/api/generated/schema.d.ts` 均入库：前端构建、类型检查与 Vitest 不依赖 JDK/Maven；合并请求 diff 可直接审阅接口变化。修改接口的提交必须同时提交重新生成的两个文件。
- 导出测试默认只校验生成成功，仅在传入 `-Dopenapi.output` 时写文件，因此日常 `mvn verify` 不会改动工作区。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| 轻量测试上下文导出（采纳） | 不依赖 Docker、数据库、Redis、MinIO，几秒完成 | 控制器若依赖外部基础设施 Bean 需调整导出上下文；当前无生产控制器，后续按需扩展 |
| 启动完整应用 + Testcontainers 导出（springdoc maven 插件或集成测试） | 上下文最完整 | 每次生成都要拉依赖容器，慢且要求本机 Docker |
| 运行时从已部署控制台下载 `/v3/api-docs` | 无需测试代码 | 依赖部署环境与鉴权，不适合离线与 CI |
| 生成类型不入库（构建时生成） | 仓库文件更少 | 前端 lint/test/build 需先跑 Maven，CI 与本地成本高 |

## 验证数据

- `make openapi` 生成 `docs/api/openapi.json`（OpenAPI 3.1.0，标题“云迁移助手 API”）与 `schema.d.ts`。
- `ApiConventionIT.apiDocsAvailableInTestProfile` 在 `it` 环境验证 `/v3/api-docs` 返回 200。
- `mvn -B clean verify` 通过（单元 35、集成 12）；`openapi-typescript 7.13.0` 生成成功。

## 影响

- 新增接口时无需手写 OpenAPI 注解即可被扫描；需要补充说明时使用 springdoc/swagger 注解。
- 生产环境（`CMA_PROFILE=prod`）已关闭 `/v3/api-docs`（`application-prod.yml` 中 `springdoc.api-docs.enabled=false`）；`make openapi` 通过 `OpenApiExportTest` 显式启用导出，不受影响。
