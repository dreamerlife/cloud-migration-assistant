# API 文档

> 机器可读描述以控制台运行时生成的 OpenAPI 为准：`GET /v3/api-docs`（JSON；`dev`/`test`/`it` 环境免认证，其他环境须认证；`prod` 环境默认关闭，见 `application-prod.yml`），导出到 `docs/api/openapi.json`。本目录记录约定、错误码与接口清单。

## 1. 约定

| 项 | 约定 |
|---|---|
| 前缀 | `/api/v1` |
| 认证 | `Authorization: Bearer <访问令牌>`；免登录问卷使用 `/api/v1/public/surveys/{token}` |
| 项目范围 | 项目内资源路径为 `/api/v1/projects/{projectId}/...` |
| 返回结构 | `{ "code": 0, "message": "ok", "data": ... }`；`code ≠ 0` 为错误，HTTP 状态与错误码对应，见 `errors.md` |
| 分页 | 请求 `page`（从 1 开始，默认 1）、`size`（1 ~ 100，默认 20）；返回 `data = { items, total, page, size }`；越界返回 `40001`。后端以 `@Valid PageQuery` 接收、`PageResult` 返回 |
| 排序 | `sort=field,asc|desc`，方向缺省为升序；字段名只允许字母、数字、下划线 |
| 时间 | ISO 8601，带时区 |
| 标识 | 业务主键为 UUIDv7（`Ids.uuidv7()`），按生成时间排序 |
| 认证失败 | 未认证 `40101`、无权限 `40301`，同样使用统一返回结构 |
| 实时推送 | SSE，`/api/v1/stream/...` |
| 权限 | 每个接口用 `@RequirePerm` 声明所需权限码（PRD 2.1），由 `PermissionInterceptor` 按当前项目全部角色的权限并集校验，客户独立；无权限 `40301`，未认证 `40101` |
| 项目上下文 | 带权限码的接口必须能确定项目：依次取路径变量 `projectId` → 查询参数 `projectId` → 请求头 `X-Project-Id`；都取不到返回 `40301`「缺少项目上下文」，格式非法返回 `40001`，非项目成员返回 `40301`「不是该项目的成员」。校验通过后请求内可用 `ProjectRoleContext.projectId()` / `.role()`；客户角色读取未定版数据前调用 `CustomerScope.requireFrozen()`，返回 `40303` |
| 归档只读 | 项目归档后（PJ-02），带项目上下文的写请求（POST / PUT / PATCH / DELETE）统一返回 `40302`，由 `ArchivedProjectInterceptor` 拦截；读接口不受影响。归档项目上仍需放行的写接口（如取消归档）标注 `@AllowArchivedWrite` |
| 幂等 | 创建类接口支持 `Idempotency-Key` 请求头 |

## 2. 文件

| 文件 | 内容 | 维护时机 |
|---|---|---|
| `errors.md` | 错误码表 | 新增错误码时 |
| `endpoints.md` | 接口清单（计划 / 已实现） | 接口实现或变更时，状态改为"已实现"并写明任务编号 |
| `openapi.json` | OpenAPI 3 导出（由 springdoc 生成） | 后端接口变更后执行 `make openapi` |

## 3. OpenAPI 与前端类型

前端 `npm run test` 中的 `src/api/coverage.test.ts` 按方法和规范化路径比对 OpenAPI 与生产调用。节点和安装脚本专用操作、等效入口按具体操作登记原因。该检查不能判断菜单可达性、权限、动作分支或数据类型覆盖，每项用户功能还需组件测试及真实菜单验收。

- 控制台服务 `cma-app` 使用 springdoc-openapi 2.8.x 自动扫描 `@RestController` 生成 `/v3/api-docs`，元数据见 `OpenApiConfig`；安全放行规则见 `SecurityConfig`（仅 `dev`、`test`、`it` 环境免认证）；`prod` 环境由 `application-prod.yml` 设置 `springdoc.api-docs.enabled=false` 关闭 `/v3/api-docs`。技术决策见 ADR-16。
- 后端接口变化后，在仓库根目录执行一条命令同时刷新 OpenAPI 与前端类型：

```bash
make openapi
```

  该命令先通过 `OpenApiExportTest`（轻量上下文，不依赖数据库、Redis、MinIO 与 Docker）导出 `docs/api/openapi.json`，再执行 `cd web && npm run gen:api`，用 `openapi-typescript` 生成 `web/src/api/generated/schema.d.ts`。
- 两个生成文件均入库：前端 lint、测试与构建无需启动后端；接口变更的合并请求须包含重新生成后的文件。
