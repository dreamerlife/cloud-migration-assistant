# 工程技术文档索引

`docs/` 只保留工程技术类文档；PRD 与架构文档以本目录为唯一版本。实施计划、任务进展、迭代报告、变更记录与项目说明由项目负责人本地维护（仓库根目录仅保留 `README.md` 与 `CHANGELOG.md`）。

| 文档 | 内容 | 维护方式 |
|---|---|---|
| [REQUIREMENTS.md](REQUIREMENTS.md) | 产品需求（PRD，唯一版本） | 需求变更时修订版本 |
| [ARCHITECTURE.md](ARCHITECTURE.md) | 系统架构（唯一版本） | 架构变更时修订版本，决策另记 ADR |
| [UI-RULES.md](UI-RULES.md) | 界面文案规则（QDS-FE 第 5 章） | 随设计规范更新 |
| [database/](database/) | 表结构、变更记录 | 每个 Flyway 脚本 |
| [api/](api/) | 接口约定、错误码、接口清单、OpenAPI | 每个接口实现或变更 |
| [protocol/](protocol/) | 节点 gRPC 协议 | 每次 proto 变更 |
| [adr/](adr/) | 架构决策记录 | 每个技术决策，含 [项目成员多角色](adr/ADR-17-项目成员多角色.md) |
| [ops/](ops/) | 配置项、部署手册、持续集成、测试环境（`ops/testlab.md`）、Windows WinRM 开启与组策略（`ops/winrm-gpo.md`） | 新增配置、组件、端口或测试环境时 |
| [delivery/](delivery/) | 交付材料（云只读权限策略等） | 相关任务完成时 |
