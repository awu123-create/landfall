# Landfall（见屿）

- Landfall 是面向图文、短视频与纯文本创作的多媒体内容社区（Java 21 + Spring Boot 3 模块化单体后端、PostgreSQL 16、Redis 7、MinIO S3 对象存储，以及 Vue 3 / TypeScript 双前端 `pnpm` 工作区）。
- 统一命令入口走 `Makefile`：日常静态与契约校验 `make check`，真容器集成与随机状态机测试 `make backend-it`，全栈容器拉起、种子注入与端到端冒烟 `make up` / `make seed` / `make smoke`（或一键 `make verify`）。
- 架构不变量、并发锁序与核心选型取舍（Why Not）：`docs/ARCHITECTURE.md`；领域统一词表：`GLOSSARY.md`。
- 代码与配置即唯一事实来源：表结构以 `backend/src/main/resources/db/migration/V*.sql` 为准（已合入迁移禁止改动）；REST 接口与错误码以 `frontend/packages/shared/openapi.json` 及 `ErrorCode.java` 为准；模块边界与代码风格由 `ModuleArchitectureTest.java`、`backend/config/checkstyle/checkstyle.xml`、`frontend/oxlint.config.ts` 与 `.pre-commit-config.yaml` 机械守护。
- 早期产品范围与工作包划分背景（规划上下文，非现行代码事实）：`docs/specs/design-proposal.md`。
- 任务跟踪与分支命名（`<type>/<id>-<slug>`）：`docs/agents/issue-tracker.md`；Triage 标签词表：`docs/agents/triage-labels.md`；领域文档消费规则：`docs/agents/domain.md`。
- GitHub PR、源分支更新/重开与合入 `dev` 校验：`docs/agents/github.md`（PR 模板 `.github/pull_request_template.md`）。
