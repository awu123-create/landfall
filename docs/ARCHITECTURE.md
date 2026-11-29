# Landfall（见屿）当前代码树架构

> 本文档严格描述**当前分支磁盘上已落地**的代码结构与运行链路；快速启动与目录入口见 [README.md](../README.md)，尚未落盘的业务模块与后续页面规划见 [docs/specs/design-proposal.md](./specs/design-proposal.md)。

## 后端包结构与依赖方向

后端源码位于 `backend/src/main/java/com/landfall/`（Java 21 + Spring Boot 3.4.5），当前落盘 `LandfallApplication`、跨模块公共底座 `common` 以及认证与权限模块 `module.auth`：

```text
com.landfall
├── LandfallApplication          # @SpringBootApplication + @ConfigurationPropertiesScan
├── common
│   ├── api                      # ApiResponse<T>、ErrorCode、BusinessException、PaginationProperties、PageQuery、PageResult<T>
│   ├── exception                # GlobalExceptionHandler（@RestControllerAdvice，含 Sa-Token 鉴权异常映射）
│   ├── trace                    # TraceIdContext（公开入口）与 TraceIdFilter（package-private）
│   ├── id                       # UuidV7Generator（薄封装 uuid-creator 的 RFC 9562 单调 UUIDv7）
│   ├── persistence              # PersistenceConfig（@MapperScan）、PostgresUuidTypeHandler、UuidV7IdAssignInterceptor
│   ├── activity                 # ActivityLogRecorder、ActivityAction（公开）与包私有 ActivityLogEntity/Mapper
│   ├── openapi                  # OpenApiConfig（OpenAPI 3 元信息与 bearerAuth 鉴权定义）
│   └── web                      # PublicHealthController（GET /api/v1/public/health）与 HealthResp
└── module
    └── auth
        ├── AuthContext          # 公开请求认证上下文（currentUser/currentUserId/requireUserId/hasPermission）
        ├── AuthenticatedUser    # 不可变当前登录用户快照 record
        └── internal             # Sa-Token OpaqueToken 会话、RBAC Redis 缓存、前台认证接口、默认超管初始化与 5 张 RBAC 持久化层（ArchUnit 隔离）
```

单向依赖关系：`common.exception -> common.api -> common.trace`、`common.web -> common.api`、`common.persistence -> common.id`、`common.activity -> common.id`、`module.auth -> common.{api,activity,openapi}`；`common.openapi` 无内部横向依赖。

## 持久化、迁移与缓存基线

- **数据源与 Flyway 迁移**：接入 PostgreSQL 16 + MyBatis-Plus（禁全局 `@TableLogic`，`id-type: input`）+ Flyway 正向迁移。首版脚本 `backend/src/main/resources/db/migration/V001__auth_init_rbac.sql` 建立 `sys_user`、`sys_role`、`sys_permission`、`sys_user_role`、`sys_role_permission` 与 `user_activity_logs` 6 张表，预置 3 个内置角色（`ROLE_USER`、`ROLE_MODERATOR`、`ROLE_ADMIN`）及以 `admin:access` 为根的两级 9 权限点种子树；`sys_user` 对 `LOWER(username)` 与 `LOWER(email)` 建 `WHERE deleted_at IS NULL` 大小写不敏感部分唯一索引。
- **主键与类型映射**：`PostgresUuidTypeHandler` 全局处理 PostgreSQL 原生 `UUID`；`UuidV7IdAssignInterceptor` 在 `INSERT` 时为未赋值的 `UUID` `@TableId` 自动填充单调 UUIDv7（保留显式传入的主键）。
- **Redis 7 与 `OpaqueToken` 会话**：基于 Sa-Token（`sa-token-spring-boot3-starter` + `sa-token-redis-template`）与 `spring-security-crypto`（BCrypt）签发 32 字节加密随机 Base64URL `OpaqueToken`（`Authorization: Bearer <token>`），默认 7 天滑动续期，支持单端登出、改密全端踢下线与 `landfall:auth:rbac:<userId>` 权限缓存；本地配置默认幂等初始化超级管理员账号（`landfall.auth.bootstrap-admin.*`）。

## 请求追踪、双层鉴权与异常处理链路

```mermaid
flowchart LR
    Req["HTTP Request"] --> Filter["TraceIdFilter\n(Highest Precedence)"]
    Filter -->|"校验或生成 X-Trace-Id\n写 MDC / 响应头"| Auth["SaInterceptor\n白名单降级 / OpaqueToken / BANNED\nadmin:access / @SaCheckPermission"]
    Auth -->|"有效令牌注入 AuthContext\n公开白名单失效令牌静默降级为游客"| Ctrl["Controller\n/api/v1/public/** /api/v1/auth/**"]
    Ctrl -->|"正常"| Ok["200 ApiResponse(0, ok, data, traceId)"]
    Auth -->|"401/403 鉴权拒绝"| Four["400/401/403/404/405\n104xx / 200xx / 201xx（不打 ERROR）"]
    Ctrl -->|"4xx BusinessException / 参数校验"| Four
    Ctrl -->|"5xx BusinessException / 未预期异常"| Five["唯一一次 log.error（MDC 附 traceId）\n按错误码返回 5xx 脱敏响应（未知异常 500 + 10500）"]
    Ok --> Clear["finally: MDC.remove(traceId)"]
    Four --> Clear
    Five --> Clear
```

- **配置加载**：`backend/src/main/resources/application.yml` 通过 `spring.config.import` 可选读取根目录 `.env`（支持 `POSTGRES_*`、`REDIS_*`、`SERVER_PORT` 与 `BOOTSTRAP_ADMIN_*` 覆盖）。
- **分页与错误码契约**：分页归一化（`PaginationProperties` → `PageQuery` → `PageResult`）与 5 位百位子域错误码表以 [docs/standards/api-contract.md](./standards/api-contract.md) 为唯一权威定义；当前 `ErrorCode` 仅登记已有真实映射方的 `10400`/`10404`/`10405`/`10500`、`20001`/`20003`/`20004`/`20006`/`20007`、`20101`~`20104` 与 `30101`~`30104`。

## 前端四包工作区与契约同步链路

前端源码位于 `frontend/`（`pnpm workspace`，要求 `Node >= 22`、`pnpm 12.23.0`），当前已落盘四包工程底座与契约生成流水线：

```text
frontend/
├── packages/
│   ├── shared/   # openapi.json、Orval 生成客户端（src/api/generated/）、纯 TS Axios mutator 与 ApiError
│   └── ui/       # Tailwind CSS v4 语义令牌（theme.css，纯本地系统字体）、cn() 与 9 个 shadcn-vue/reka-ui 基础原语
└── apps/
    ├── web-user/ # 用户端 Vue 3 应用壳（端口 5173，/api 代理 localhost:8080，Token 键 landfall:user:token）
    └── web-admin/# 管理后台 Vue 3 应用壳（端口 5174，/api 代理 localhost:8080，Token 键 landfall:admin:token）
```

- **免容器 OpenAPI 契约导出与 Orval 转换**：`backend/src/test/java/com/landfall/common/openapi/OpenApiContractExportTest.java` 通过 ArchUnit 扫描生产 `@RestController` 并经 `SpringObjenesis` 零依赖实例化，免连 PostgreSQL/Redis 即可经 `make openapi-export` 写出键序稳定的 `frontend/packages/shared/openapi.json`；`frontend/packages/shared/orval-transformer.ts` 过滤 2xx（含 `206` Range）裸二进制媒体流响应端点并将 2xx 成功响应 `ApiResponse<T>` 解包为内层业务类型（`ApiResponseVoid` 转为 `void`），仅清理不再被引用的外壳 Schema，与 `frontend/packages/shared/src/http/mutator.ts` 运行期解包行为保持编译期/运行期一致。
- **纯 TS 传输层与双端解耦**：`frontend/packages/shared/src/http/mutator.ts` 通过 `configureApiClient({ getToken, onUnauthorized, onForbidden })` 注入各端会话与鉴权回调，统一注入 `Authorization: Bearer <token>`、`code === 0` 解包内层 `data`、原样透传请求取消（`axios.isCancel`），其余业务拒绝与异常统一抛出带 `code`、`message`、`httpStatus`、`traceId` 的 `ApiError`；双端通过 `createTokenStorage` 隔离存储 `landfall:user:token` 与 `landfall:admin:token`。

## 自动化架构与质量门禁

- **后端 ArchUnit**（`backend/src/test/java/com/landfall/architecture/ModuleArchitectureTest.java`）：校验 `com.landfall.module.(*)..` 跨模块与非模块禁止访问 `..internal..`（附测试夹具自证拦截生效）、业务模块与 `common` 子包无循环依赖、Controller 不依赖本仓 `*Mapper`/`*Entity`/`@TableName`、禁止字段注入及生产类非空扫描守卫。
- **前端静态与分层门禁**：`frontend/oxlint.config.ts` 通过 `no-restricted-imports` 机械拦截双前端手写裸 `axios`、跨 `features/*` 深层导入私有文件、`views`/`layouts`/`features` 逆向依赖、`shared`/`ui` 反向耦合与 `const enum`；`frontend/tsconfig.base.json` 启用 `strict` 与 `erasableSyntaxOnly`（编译器级禁止全部 TS `enum`）；`frontend/.oxfmtrc.json` 负责 `.ts`/`.vue`/`.css`/`.json` 统一格式化。
- **双轨门禁串联**：
  - 快速门禁（免容器）：`Makefile` 暴露 `make check-docs`、`make check-migrations`（`scripts/check-migrations.py` 拦截对 `origin/dev` 历史 `V*.sql` 的改/删）、`make backend-style-check`、`make backend-verify`（`*Test.java`、ArchUnit、打包、Spotless、Checkstyle）、`make openapi-export`、`make check-contract`（导出 OpenAPI + 重新生成客户端并校验 `git diff --exit-code` 与未跟踪文件零漂移）、`make frontend-style-check` 与 `make frontend-verify`（`oxfmt --check`、`oxlint`、全工作区 `vue-tsc`/`tsc --noEmit`、Vitest 单测与双端 `vite build`），供本地、`.pre-commit-config.yaml` 与 `.github/workflows/ci.yml` 的 `verify` 任务复用；
  - 真库集成门禁：`make backend-it`（`*IT.java`，由 `AbstractIntegrationTest` 动态建删临时 PostgreSQL 16 库并隔离 Redis DB `15`），供本地 `make up` 后与 CI 的 `integration-test` 任务（挂载 `postgres:16-alpine` + `redis:7-alpine` 服务容器）执行。
