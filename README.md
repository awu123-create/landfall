# Landfall（见屿）

多媒体内容展示社区系统（Spring Boot 3 + Java 21 模块化单体后端 + Vue 3 / TypeScript 双前端 pnpm 工作区；总体产品规划见 [docs/specs/design-proposal.md](./docs/specs/design-proposal.md)）。

## 当前仓库结构

```text
landfall/
├── backend/                 # Java 21 + Spring Boot 3.4.5 后端（内置 Maven Wrapper、Flyway 迁移、MyBatis-Plus）
├── frontend/                # pnpm workspace（Node >= 22 + pnpm 12.23.0）
│   ├── packages/shared/     # OpenAPI 3.1 快照、Orval 生成客户端与纯 TS Axios mutator
│   ├── packages/ui/         # Tailwind CSS v4 + shadcn-vue（reka-ui）无业务基础原语
│   ├── apps/web-user/       # 用户端 Vue 3 应用（开发端口 5173，/api 转发至 localhost:8080）
│   └── apps/web-admin/      # 管理后台 Vue 3 应用（开发端口 5174，/api 转发至 localhost:8080）
├── docs/                    # ARCHITECTURE.md、adr/、standards/、agents/、specs/
├── scripts/                 # 仓库校验与基准脚本（check-docs.py、check-migrations.py、benchmark-slice3.py）
├── docker-compose.yml       # 本地 PostgreSQL 16 + Redis 7 + MinIO S3（含健康检查）
├── .env.example             # 本地环境变量模板
├── Makefile                 # 本地与 CI 复用的统一任务入口
├── .pre-commit-config.yaml  # 提交前门禁（detect-secrets、Java/前端格式与静态检查、文档与迁移防篡改校验）
└── .github/workflows/ci.yml # GitHub Actions: 快速检查（含契约零漂移与双端校验）+ 真实 PG 16 / Redis 7 / MinIO 集成测试
```

## 环境要求

- **Java 21**（通过 `backend/mvnw` 构建，无需全局安装 Maven）
- **Node.js >= 22** 与 **pnpm `12.23.0`**（建议启用 `corepack enable` 自动对齐 `frontend/package.json` 的 `packageManager`）
- **Docker Compose**（本地 PostgreSQL 16、Redis 7 与 MinIO 对象存储）
- **Python 3**、**`pre-commit` >= 3.2.0** 与 **GNU `make`**（Windows 环境建议使用 WSL 或安装 `make`）

## 快速启动

```bash
cp .env.example .env
make setup-hooks             # 安装本地 pre-commit 钩子
make up                      # 启动本地 PostgreSQL 16、Redis 7 与 MinIO 并等待健康检查就绪
make backend-run             # 启动后端服务（默认端口 8080，可通过 SERVER_PORT 覆盖）
make frontend-install        # 安装 frontend/ 工作区依赖
pnpm --dir frontend dev:user # 启动用户端（http://localhost:5173）
pnpm --dir frontend dev:admin # 启动管理后台（http://localhost:5174）
```

启动后验证：
- 健康检查：`GET http://localhost:8080/api/v1/public/health`
- 前台认证接口：`POST /api/v1/auth/register`、`POST /api/v1/auth/login`、`GET /api/v1/auth/me`、`PUT /api/v1/auth/password`、`POST /api/v1/auth/logout`（本地默认幂等初始化超级管理员账号，凭据见 `.env.example` 中的 `BOOTSTRAP_ADMIN_*`，生产环境将 `BOOTSTRAP_ADMIN_ENABLED` 设为 `false`）
- OpenAPI 3 文档：`GET http://localhost:8080/v3/api-docs` / `http://localhost:8080/swagger-ui.html`

## 常用校验命令

```bash
make check               # check-docs + check-migrations + backend-verify + frontend-verify
make openapi-export      # 免容器导出确定性 frontend/packages/shared/openapi.json
make frontend-api        # 根据 openapi.json 重新生成 @landfall/shared/src/api/generated/
make check-contract      # 导出 OpenAPI + 重新生成客户端并校验零漂移（CI 复用）
make frontend-fmt        # 使用 oxfmt 自动格式化 frontend/ 源码
make frontend-style-check # 仅执行前端 oxfmt 检查 + oxlint 静态/架构边界检查
make frontend-verify     # 前端全量门禁（oxfmt、oxlint、vue-tsc、vitest、双端 vite build）
make check-migrations    # 单独执行 Flyway 命名与历史迁移防篡改检查
make backend-it          # 连接本地 Docker PostgreSQL 16 + Redis 7 + MinIO 跑真库集成测试（动态临时库/临时桶 + Redis DB 15，不污染本地数据）
make backend-fmt         # 自动执行 Spotless Java 格式化
make backend-style-check # 仅执行 Spotless 检查 + Checkstyle 静态检查
make backend-verify      # 仅运行后端免容器全量 verify
make down                # 停止本地 Docker 容器
pre-commit run --all-files
```

## 关键文档

- 当前代码树架构：[docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)
- 全局编码规范：[CODING_STANDARDS.md](./CODING_STANDARDS.md)
- 领域统一词表：[GLOSSARY.md](./GLOSSARY.md)
- 后端规范与契约：[docs/standards/java/code.md](./docs/standards/java/code.md)、[docs/standards/java/testing.md](./docs/standards/java/testing.md)、[docs/standards/api-contract.md](./docs/standards/api-contract.md)
- 前端规范与测试：[docs/standards/web/code.md](./docs/standards/web/code.md)、[docs/standards/web/testing.md](./docs/standards/web/testing.md)
- 总体规划纲要：[docs/specs/design-proposal.md](./docs/specs/design-proposal.md)
