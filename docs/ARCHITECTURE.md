# Landfall（见屿）当前代码树架构

> 本文档严格描述**当前分支磁盘上已落地**的代码结构与运行链路；快速启动与目录入口见 [README.md](../README.md)，尚未落盘的业务模块与后续页面规划见 [docs/specs/design-proposal.md](./specs/design-proposal.md)。

## 后端包结构与依赖方向

后端源码位于 `backend/src/main/java/com/landfall/`（Java 21 + Spring Boot 3.4.5），当前落盘 `LandfallApplication`、跨模块公共底座 `common`，以及 `auth`、`moderation`、`post`、`recommendation`、`social`、`stat` 六个业务模块与 `media`、`storage` 两个基础模块：

```text
com.landfall
├── LandfallApplication          # @SpringBootApplication + @ConfigurationPropertiesScan
├── common
│   ├── activity                 # ActivityLogRecorder（写入）与 ActivityLogQuery（按自然日聚合 DAU 与读取近期作品互动流水）
│   ├── api                      # ApiResponse<T>、ErrorCode、BusinessException、PaginationProperties、PageQuery、PageResult<T>
│   ├── exception                # GlobalExceptionHandler（@RestControllerAdvice）
│   ├── id                       # UuidV7Generator（薄封装 uuid-creator 的 RFC 9562 单调 UUIDv7）
│   ├── openapi                  # OpenApiConfig（OpenAPI 3 元信息）
│   ├── persistence              # PersistenceConfig、SqlPatterns、UUIDv7 主键兜底拦截器、PostgreSQL UUID 类型处理器
│   ├── trace                    # TraceIdContext（公开入口）与 TraceIdFilter（package-private）
│   └── web                      # PublicHealthController（GET /api/v1/public/health）与 HealthResp
├── module
│   ├── auth                     # 跨模块公开面：AuthContext、AuthenticatedUser、UserDirectory、UserRegistrationMetrics、UserSummary
│   │   └── internal             # 注册/登录/OpaqueToken 会话、后台用户与 RBAC 角色权限树管理及 sys_* 持久化映射
│   ├── moderation               # 敏感词同步检测门面：SensitiveWordGuard、SensitiveCheckResult、SensitiveWordLevel、SensitiveWordMatch
│   │   └── internal             # DfaMatcher、SensitiveWordEngine（Redis 版本号热更新）、SensitiveWordController/Service/Mapper
│   ├── post                     # 作品读写与治理：PostAccessPolicy、PostStatMetrics、给后台的 PostModerationService / TagModerationService
│   │   └── internal             # PublicPostController（发现流/检索/详情）、PostController（发帖/编辑/删除/编辑草稿）、PostQueryService、PostCommandService、PostStatConfig、读写 DTO
│   ├── recommendation           # 推荐排序服务：PostRecommendationRanker、RecommendationCandidate（互动热度 × 时间衰减 × 用户标签偏好）
│   ├── media                    # 媒体先传后绑：上传、缩略图、公开上传配置与字节流读取
│   │   └── internal             # MediaUploadController/MediaUploadService/MediaThumbnailer、MediaStreamController/MediaStreamService
│   ├── social                   # 关注关系与用户主页（写入 + 公开读取 + 互关门面 MutualFollowDirectory）
│   │   └── internal             # FollowController/FollowService（写）、ProfileController/ProfileQueryService（公开读）、UserFollowMapper/UserFollowEntity
│   └── stat                     # 管理后台统计看板概览（活跃指标、近 7 日趋势、热门标签、内容形态占比与高分作品榜）
│       └── internal             # StatController/StatQueryService/StatOverviewResp/DailyStatResp/TagStatResp/ContentTypeStatResp/TopRatedPostStatResp
└── storage                      # StorageAdapter 抽象（upload/store/delete）、LocalDiskStorageAdapter 实现与 StorageProperties
```

## 作品读取链路（包 3）

公开读取统一挂在 `/api/v1/public/**`，由安全配置逐条显式放行；携带有效令牌时注入访问者上下文，用于作者本人可见自己的私密作品。

| 端点 | 用途 | 实现 |
| :--- | :--- | :--- |
| `GET /api/v1/public/posts` | 发现流分页（`LATEST` / `HOT` / `TOP_RATED` / `RECOMMEND`） | `PublicPostController` → `PostQueryService#listFeed` |
| `GET /api/v1/public/posts/search` | 关键词 / 多标签 AND / 发布日期区间 / 内容形态 | `PostQueryService#search` |
| `GET /api/v1/public/posts/{postId}` | 详情聚合（作品 + 媒体 + 作者 + 统计 + 评分） | `PostQueryService#getDetail` |

- **可见性**：查询层把 `PostAccessPolicy.canView` 的判定翻译成 SQL 谓词，两者由 `PostReadIT#visibilityPolicyAndSqlAgree` 参数化对拍，防止 Java 与 SQL 两份实现漂移。
- **封面**：`posts` 不存封面，列表用 `LEFT JOIN LATERAL` 取该作品首条媒体的封面/缩略图/原图逐级回退，避免逐行补查。
- **标签**：按当前页批量 `= ANY(?::uuid[])` 取回后在内存分组，不做 N+1。
- **无权与不存在**：详情统一返回 `404` / `30001`，不区分二者以防存在性探测。
- **推荐排序（`sort=RECOMMEND`）**：`PostQueryService` 在保持全部可见性与筛选 SQL 谓词不变的前提下取近期 500 条可见候选作品，调用 `com.landfall.module.recommendation.PostRecommendationRanker` 读取访问者近 30 天内有目标作品的互动流水（`ActivityLogQuery#findRecentPostActivities`），单批 `loadTags` 汇总候选作品与已互动作品标签后，按「互动热度（赞×3 + 藏×4 + 评×2 + 评分数×均分×1.5） × 时间衰减（重力曲线） × 标签偏好加权（`1 + ln(1 + tagAffinity) × 1.5`）」重排并切片分页；游客或无近期互动记录的冷启动用户自动退化为纯互动热度 + 时间衰减，深分页（offset ≥ 500）退化为 `LATEST`。`PostCommandService#createTextPost` 发文同步写入 `ActivityAction.POST_CREATE` 流水以支撑 DAU 与标签偏好积累。

单向依赖关系：`common.exception -> common.api -> common.trace`、`common.web -> common.api`；`common.id`、`common.persistence` 与 `common.openapi` 无内部横向依赖。业务模块通过 `AuthContext`（当前用户）、`UserDirectory`（按 id 批量读取用户展示信息）与 `UserRegistrationMetrics`（读取未软删用户总数与按自然日汇总的新增注册数）访问身份数据，通过 `ActivityLogQuery` 读取按自然日汇总的 DAU，**不得直接依赖 `sys_user` 表或 auth 的 `.internal` 包**。

## 请求追踪与异常处理链路

```mermaid
flowchart LR
    Req["HTTP Request"] --> Filter["TraceIdFilter\n(Highest Precedence)"]
    Filter -->|"校验或生成 X-Trace-Id\n写 MDC / 响应头 / 请求属性"| Auth["Sa-Token 拦截器\n公开白名单 / 登录会话 / 权限注解"]
    Auth --> Ctrl["Controller\n(auth / social / stat)"]
    Ctrl -->|"正常"| Ok["200 ApiResponse(0, ok, data, traceId)"]
    Ctrl -->|"4xx BusinessException / 参数绑定校验"| Four["400/401/403/404/405 + 对应业务码\n不打 ERROR 日志"]
    Ctrl -->|"5xx BusinessException / 未预期异常"| Five["唯一一次 log.error（MDC 附 traceId）\n按错误码返回 5xx 脱敏响应（未知异常 500 + 10500）"]
    Ok --> Clear["finally: MDC.remove(traceId)"]
    Four --> Clear
    Five --> Clear
```

- **配置加载**：`backend/src/main/resources/application.yml` 通过 `spring.config.import` 可选读取根目录 `.env`（支持 `SERVER_PORT` 等覆盖）。
- **分页与错误码契约**：分页归一化（`PaginationProperties` → `PageQuery` → `PageResult`）与 5 位百位子域错误码表以 [docs/standards/api-contract.md](./standards/api-contract.md) 为唯一权威定义。

## 关注关系写入链路（social）

```mermaid
sequenceDiagram
    actor U as 登录用户
    participant C as FollowController
    participant A as AuthContext
    participant S as FollowService
    participant D as UserDirectory
    participant DB as user_follows (PostgreSQL)

    U->>C: POST /api/v1/users/{userId}/follow
    C->>A: requireUserId()（无会话 → 20001 / 20006）
    C->>S: follow(viewerId, targetUserId)
    S->>S: viewerId == targetUserId → 50001
    S->>D: findById(targetUserId)（未命中/已软删 → 50002）
    S->>DB: INSERT（唯一约束 uk_user_follows_pair 兜底并发重复关注）
    S->>DB: EXISTS 反向关注 → mutualFollow
    S->>DB: COUNT(followee_id) → followerCount
    S-->>U: FollowStateResp(following, mutualFollow, followerCount)
```

- 表结构见迁移 [V002__social_init_follows.sql](../backend/src/main/resources/db/migration/V002__social_init_follows.sql)：单向 `Follow` 记录，**不设 `is_mutual` 冗余列**，双向记录同时存在才构成 `MutualFollow`（见 [GLOSSARY.md](../GLOSSARY.md)）。
- 关注/取关均为幂等写：唯一约束拦截重复关注，DELETE 对不存在的关系同样返回成功状态。

## 公开主页与关注/粉丝列表读取链路（social）

```text
GET /api/v1/public/users/{userId}/profile     → ApiResponse<UserProfileResp>
GET /api/v1/public/users/{userId}/followers   → ApiResponse<PageResult<UserSummaryResp>>?page&pageSize
GET /api/v1/public/users/{userId}/following   → ApiResponse<PageResult<UserSummaryResp>>?page&pageSize
```

- **游客可读**：三条路由挂在 `/api/v1/public/**` 白名单下；携带有效 `OpaqueToken` 时由 Sa-Token 注入当前用户上下文，此时叠加 `following`、`mutualFollow` 与 `self`，游客三者恒为 `false`。
- **计数口径**：`followerCount` 为 `COUNT(followee_id = userId)`、`followingCount` 为 `COUNT(follower_id = userId)`，与列表 `PageResult.total` 同源，保证主页数字与列表条数一致。
- **固定 SQL 数（无 N+1）**：列表先按 `(created_at DESC, id DESC)` 取一页关注关系 id，再分别批量读取用户展示信息（`UserDirectory.findAllByIds`）、访问者已关注集合与访问者粉丝集合；单次请求 SQL 数量固定，不随行数增长。
- **分页契约**：统一经 `PaginationProperties.resolve` 归一化，`pageSize` 超过 `maxSize`（默认 100）静默钳位并在 `PageResult.pageSize` 回传实际值，`page < 1` 或 `pageSize < 1` 抛 `400` + `10400`。
- **不存在或已软删用户**：主页与列表均返回 `404` + `50002`，与关注写入口径一致。
- **互关门面**：`module.social.MutualFollowDirectory` 是跨模块唯一允许的关注关系查询入口（`findMutualFollows(viewerId, candidateIds)` / `isMutualFollow(viewerId, targetUserId)` / `isFollowing(viewerId, targetUserId)`），内部以双向记录实时计算、按批查询，调用方（如包 3 的作品可见性过滤与详情页关注状态）不得直接读 `user_follows` 表。
- **关注流**：`GET /api/v1/posts/following`（登录）按「我关注的人」过滤 `posts.author_id`，可见性沿用 `visibilityPredicate`（PUBLIC + 自己 + 互关 FRIENDS）；作者集合来自 `MutualFollowDirectory.findFollowingUserIds`，不跨模块读 `user_follows`。
- **个人资料编辑**：`PUT /api/v1/auth/profile`（登录）更新昵称/简介，写入前走包 7 `SensitiveWordGuard.assertClean`，命中返回 `30004`；前端在个人主页「编辑资料」弹窗内调用并同步 `me` 缓存。- **主页作品区**：复用发现流 `GET /api/v1/public/posts?authorId=`（前端 `useAuthorPostsQuery`），加载中显示瀑布流骨架、失败可重试、空态提示「还没有作品」；自己的主页额外提供「管理我的作品」入口。

## 管理后台用户管理链路（auth）

```text
GET    /api/v1/admin/users                        → ApiResponse<PageResult<AdminUserResp>>?keyword&status&page&pageSize
PUT    /api/v1/admin/users/{userId}/status        → ApiResponse<Void>
POST   /api/v1/admin/users/{userId}/reset-password → ApiResponse<ResetPasswordResp>
DELETE /api/v1/admin/users/{userId}               → ApiResponse<Void>
PUT    /api/v1/admin/users/{userId}/roles         → ApiResponse<Void>
```

- **双层后台鉴权**：全部端点落在 `/api/v1/admin/**` 下，先由 `AuthConfig` 统一校验登录态与 `admin:access`（缺失返 `403` + `20007`），再由 `AdminUserController` 类级 `@SaCheckPermission("admin:user:manage")` 校验用户管理权限（缺失返 `403` + `20003`）。
- **无 N+1 分页检索**：分页统一经 `PaginationProperties.resolve` 归一化，按 `created_at DESC, id DESC` 过滤未软删用户（`deleted_at IS NULL`），`keyword` 经 `SqlPatterns.containsIlike` 转义 `\`/`%`/`_` 后以 `ILIKE ... ESCAPE '\'` 匹配 `username`/`email`/`nickname`；当前页用户经单条批量 `JOIN sys_role` 回填嵌套角色摘要，固定不超过 3 条 SQL。
- **行锁、防提权/防自锁与提交后会话失效**：四类写操作均在 `TransactionTemplate` 短事务内按 UUID 升序加锁（目标用户 `SysUserMapper.selectActiveIdForUpdate` `FOR UPDATE`，跨账号时对操作者加 `selectActiveStatusForShare` `FOR SHARE`，消除并发互降/撤权写偏斜；目标未命中或已软删返 `404` + `50002`）；禁止管理员对自己修改状态或软删（`400` + `20105`），允许管理员对自己重置密码；仅持有 `ROLE_ADMIN` 的操作者可变更其他 `ROLE_ADMIN` 账号的状态、密码、删除状态或角色集合，或向任意账号授予 `ROLE_ADMIN`（非超管越权一律返 `403` + `20003`）；超管不得摘除自身 `ROLE_ADMIN`（`400` + `20105`）；重置密码在事务外以 `SecureRandom` 拒绝采样生成 12 位三类字符临时密码并完成 BCrypt 哈希（明文仅本次响应返回、不落日志）；角色覆盖通过 `SysRoleMapper.selectByIdsForKeyShare` 校验角色存在（`404` + `70002`）；封禁、重置密码与软删在事务提交后执行全端踢下线（`StpUtil.logout`）并清除 `AuthRbacCache`，角色覆盖仅清缓存不踢会话。

## 管理后台 RBAC 角色与权限树管理链路（auth）

```text
GET    /api/v1/admin/permissions/tree          → ApiResponse<List<PermissionTreeNodeResp>>
GET    /api/v1/admin/roles                     → ApiResponse<List<AdminRoleResp>>
POST   /api/v1/admin/roles                     → ApiResponse<AdminRoleResp>
PUT    /api/v1/admin/roles/{roleId}            → ApiResponse<AdminRoleResp>
DELETE /api/v1/admin/roles/{roleId}            → ApiResponse<Void>
PUT    /api/v1/admin/roles/{roleId}/permissions → ApiResponse<AdminRoleResp>
```

- **双层后台鉴权**：全部端点落在 `/api/v1/admin/**` 下，先由 `AuthConfig` 统一校验登录态与 `admin:access`（缺失返 `403` + `20007`），再由 `AdminRbacController` 类级 `@SaCheckPermission("admin:role:manage")` 校验细粒度角色管理权限（缺失返 `403` + `20003`）。
- **无 N+1 组装与完整性校验**：权限树按 `(sort_order, id)` 一次拉取后按 `parent_id` 递归组装，并核对已输出节点数等于总行数（环或孤儿节点显式抛 `IllegalStateException`）；角色列表固定不超过 3 条 SQL（角色表 + 角色权限表 `IN` + 权限表 `IN`），各角色的 `permissionIds` 与 `permissionCodes` 按 `(sort_order, id)` 同序对齐。
- **短事务行锁与提交后批量清缓存**：角色编辑、删除与权限覆盖在 `TransactionTemplate` 短事务内通过 `SysRoleMapper.selectByIdForUpdate` 加行锁串行化同角色写操作；内置角色禁止删除（`400` / `70001`），`ROLE_ADMIN` 不可剥夺 `admin:access` 或 `admin:role:manage`（`400` / `70005`）；删除角色或覆盖权限在事务提交返回后才调用 `AuthRbacCache.evictAll(userIds)` 执行单次 Redis 批量 `DEL`，保障在线账号下一次请求即时生效且不把 Redis I/O 拖入数据库事务。

## 管理后台活跃统计链路（stat）

```text
GET /api/v1/admin/stats/overview → ApiResponse<StatOverviewResp>
```

- **双层后台鉴权**：路由落在 `/api/v1/admin/**` 下，先由 `AuthConfig` 统一校验登录态与 `admin:access`（缺失返 `403` + `20007`），再由 `StatController` 的 `@SaCheckPermission("admin:stat:view")` 校验细粒度统计查看权限（缺失返 `403` + `20003`）。
- **统计口径与跨模块隔离**：`StatQueryService` 统一按 `Asia/Shanghai` 自然日构造近 7 日左闭右开区间 `[today - 6d 00:00:00, today + 1d 00:00:00)`，通过 `UserRegistrationMetrics` 读取未软删有效用户总数（`deleted_at IS NULL`）与每日新增注册数，通过 `ActivityLogQuery` 读取 `user_activity_logs` 每日去重活跃用户数（`COUNT(DISTINCT user_id)`），并通过 `PostStatMetrics` 跨模块聚合已发布作品总量（`status = 'PUBLISHED'`）、热门标签 Top 10、内容形态占比（固定按 `TEXT` / `IMAGE` / `VIDEO` 补 0）与高分作品榜 Top 8（`rating_count > 0`，作者昵称经 `UserDirectory` 批量解析）；缺失日统一补 `0` 且按日期升序返回，`todayNewUsers` 与 `todayDau` 直接取自同一窗口当日槽位。
- **后台看板挂载**：`frontend/apps/web-admin` 通过 `/dashboard` 路由挂载薄页面壳 `views/DashboardView.vue`，内部组合 `features/dashboard/`（`StatsDashboardPanel` + 统一复用的 `EChartCanvas` + 按需注册的 ECharts 柱线趋势图 / 内容形态环形饼图 / 热门标签与高分作品横向条形图 + `@tanstack/vue-query` 消费 Orval 生成的 `statOverview`）。

## 管理后台登录与准入链路（web-admin）

```text
GET /login → LoginForm（features/admin-auth）
   → POST /api/v1/auth/login（Orval 生成客户端，Token 存 landfall:admin:token）
   → router.replace(回跳地址，经 resolveSafeAdminRedirect 过滤站外地址)
   → 路由守卫：me() 拉取权限集合 → admin:access 与路由 meta.permission 判定
        ├── 具备：进入 AdminShell 布局下对应管理页
        └── 缺失：跳转 /403（普通账号登录后即被拦截）
```

- **准入判定纯函数化**：`frontend/apps/web-admin/src/router/guard.ts` 的 `decideAdminRouteGate` 只接收「当前路由、所需权限点、是否已登录、是否具备后台准入」四项输入并返回放行或跳转目标，`router/index.ts` 负责补齐管理员信息后调用它，因此登录态、无权限、已登录回跳三条分支都能在 Vitest 中直接断言。
- **登录态与权限集合**：`stores/admin-session.ts` 在 Pinia 中只保存令牌、当前管理员与权限点摘要，`ensureCurrentUser()` 懒加载 `/api/v1/auth/me` 并复用并发请求；令牌失效时清空会话回到 `/login`，不把服务端数据塞进 Pinia 充当缓存。
- **布局壳与页面壳分层**：`layouts/AdminShell.vue` 提供侧边栏（品牌、按权限点过滤的主导航、账号卡与退出登录）、顶栏面包屑与移动端抽屉，`views/` 只保留极薄页面壳；看板、敏感词库、用户/角色/作品管理页共用同一 `RouterView` 挂载点。
- **无权限页**：`views/ForbiddenView.vue` 展示当前账号、角色与缺失的权限点，并提供「退出并重新登录」入口；守卫保证该页只在「已登录但权限不足」时可见。

## 后台治理接口（module.admin · 包 6）

```text
GET    /api/v1/admin/posts                     → ApiResponse<PageResult<AdminPostResp>>
POST   /api/v1/admin/posts/{postId}/takedown   → ApiResponse<Void>
POST   /api/v1/admin/posts/{postId}/restore    → ApiResponse<Void>
DELETE /api/v1/admin/posts/{postId}            → ApiResponse<Void>
GET    /api/v1/admin/tags                      → ApiResponse<PageResult<AdminTagResp>>
PUT    /api/v1/admin/tags/{tagId}              → ApiResponse<Void>
DELETE /api/v1/admin/tags/{tagId}              → ApiResponse<Void>
```

- **只做聚合与鉴权**：`module.admin` 的 Controller 只负责 HTTP 参数、OpenAPI 声明与 `@SaCheckPermission` 校验，列表与治理动作全部委托 `com.landfall.module.post.PostModerationService` / `TagModerationService` 公开门面，不直连其它模块 `.internal` 或表（ArchUnit 门禁约束）。
- **细粒度权限点**：作品治理 `admin:post:manage`、标签治理 `admin:tag:manage` 由迁移 [V006__admin_post_tag_permissions.sql](../backend/src/main/resources/db/migration/V006__admin_post_tag_permissions.sql) 写入 `sys_permission` 并授予内置角色，权限树接口自动带出，可在角色权限树页面动态授予自定义角色。
- **下架不覆盖可见性**：下架 / 恢复只改 `posts.status`（`TAKEDOWN` ↔ `PUBLISHED`），作品原可见性（`PUBLIC` / `FRIENDS` / `PRIVATE`）保持原样；删除为逻辑删除 `DELETED`。

## 敏感词同步检测与热更新链路（moderation）

```text
GET    /api/v1/admin/sensitive-words         → ApiResponse<PageResult<SensitiveWordResp>>
POST   /api/v1/admin/sensitive-words         → ApiResponse<SensitiveWordResp>
PUT    /api/v1/admin/sensitive-words/{wordId}→ ApiResponse<SensitiveWordResp>
DELETE /api/v1/admin/sensitive-words/{wordId}→ ApiResponse<Void>
POST   /api/v1/admin/sensitive-words/check   → ApiResponse<SensitiveWordCheckResp>
```

- **表与词条归一化**：表结构见迁移 [V004__moderation_init_sensitive_words.sql](../backend/src/main/resources/db/migration/V004__moderation_init_sensitive_words.sql)；敏感词统一去首尾空白转小写入库并设唯一索引 `uk_sensitive_words_word`，按 `HIGH` / `NORMAL` 分级。
- **DFA + Redis 版本号热更新**：`DfaMatcher` 构建不可变内存前缀树（支持大小写不敏感与重叠长词捕获）；`SensitiveWordEngine` 热路径比对 Redis 键 `landfall:moderation:words:version`（一致时零 DB 读），词库增删改/启停后立即自增版本号并重建本地前缀树。
- **跨模块接入与后台页面**：`com.landfall.module.moderation.SensitiveWordGuard` 向全组暴露 `check` / `assertClean`（命中返 `400` + `30004`），已接入作品发布（标题/正文/标签）与注册昵称校验；`web-admin` 挂载 `/words`（`views/SensitiveWordsView.vue` → `features/words/`），受 `admin:access` 与 `@SaCheckPermission("admin:word:manage")` 保护。

## 媒体先传后绑与作品写链路（media / post · 包 2）

```text
POST   /api/v1/media/upload        → ApiResponse<MediaUploadResp>       （登录，multipart）
GET    /api/v1/public/config/media → ApiResponse<MediaUploadConfigResp> （游客）
POST   /api/v1/posts               → ApiResponse<PostResp>              （登录，含 assetIds）
PUT    /api/v1/posts/{postId}      → ApiResponse<Void>                  （作者）
DELETE /api/v1/posts/{postId}      → ApiResponse<Void>                  （作者，逻辑删除）
GET    /api/v1/posts/{postId}/edit → ApiResponse<PostEditResp>          （作者）
GET    /api/v1/public/media/{assetId}/raw   → 200 全量 / 206 分段（Accept-Ranges: bytes）
GET    /api/v1/public/media/{assetId}/thumb → 200 JPEG 缩略图
GET    /api/v1/public/media/{assetId}/cover → 200 视频封面（未抽帧 404 / 30111）
```

- **先传后绑两段式**：`MediaUploadService` 校验后先落盘再插 `media_assets`（`post_id IS NULL`），落库失败补偿删除已落盘文件；发布/编辑时 `MediaAssetBinder` 在作品事务内按 `assetIds` 顺序绑定，影响行数不为 1 即整体回滚，杜绝「作品存在但媒体缺失」。
- **形态由素材推导**：`assetIds` 为空 → `TEXT`、全图片 1~9 张 → `IMAGE`、恰 1 视频 → `VIDEO`；混排与数量越界分别返回 `30109` / `30108`，`post_type` 不接受客户端声明。
- **编辑即整体替换**：`MediaAssetBinder.replaceBinding` 先把旧素材退回 `UNBOUND` 再绑新集合，换图、换序与图文→视频互转共用一条路径；失败由事务回滚恢复旧绑定（`PostEditDeleteIT` 有专项断言）。
- **逻辑删除**：`DELETE` 只置 `status='DELETED'`，`visibility` 与媒体绑定保留；重复删除幂等，作者在「我的作品」仍可见，公开读接口与 `PostAccessPolicy` 统一按 `30001` 隐藏。
- **图片处理**：`MediaThumbnailer` 用 JDK `ImageIO` 生成长边 640 的 JPEG 缩略图（白底、0.82 质量、8000 万像素上限），解码或编码失败返回空并回退原图，不让缩略图故障阻断发布。
- **视频降级**：无 FFmpeg 时视频以 `play_mode=RANGE`、`transcode_status=FALLBACK_READY` 落库，播放依赖 HTTP `206`；HLS 转码成功后才会改写 `play_mode` 与 `hls_url`。
- **字节流与 Range**：`MediaStreamService` 按 `media_assets` 的 `raw_url` / `thumb_url` / `cover_url` 解析文件并做根目录前缀校验；`MediaRange` 是纯函数解析器，只接受单区间 `bytes=`（`start-end`、`start-`、`-suffix` 三种形式），`end` 越界按文件尾截断，非法格式、越界起点与多区间统一 `416` / `30110`。`206` 响应体是 `FileSlice`（`FileChannel` 定位 + `BoundedInputStream`），只读命中区间，不把整个视频读入内存；`200` 与 `206` 均回传 `Accept-Ranges: bytes`。流层**不校验登录态**（浏览器原生 `<video>` 无法附加 Authorization 头），可见性在详情接口下发 URL 时经 `PostAccessPolicy` 把关，素材 ID 为 UUIDv7 不可枚举。
- **媒体读取顺序唯一来源**：`PostMediaQuery` 同时服务详情聚合与编辑草稿，统一 `ORDER BY sort_order, created_at, id`；列表页取封面、详情媒体条与编辑回显因此顺序一致，`sort_order` 不再是"只写不读"的冗余列。
- **前端媒体链路**：`features/media/urls.ts` 用 `assetId` 拼 `/api/v1/public/media/{id}/{raw|thumb|cover}`（`media_assets.raw_url` 是磁盘相对路径，不能直接当 `src`）；`MediaUploader` 并发上传、逐张推进度、失败可重试、顺序用前移/后移按钮调整；`VideoPlayer` 在 `playMode=HLS` 且浏览器不支持原生 HLS 时动态 `import("hls.js")`（独立 chunk，hls.js 也不可用则降级为提示文案），`RANGE` 直接指向流端点由浏览器自行发 `206` 分片；`MediaGallery` 承担详情多图轮播与单视频播放，`PostDetailView` 不再持有播放逻辑。
- **孤儿素材清理**：`MediaOrphanCleanupJob` 按 `landfall.media.cleanup-cron`（默认每小时第 17 分）触发 `MediaOrphanCleanupService`，分期删除 `post_id IS NULL AND created_at < now() - 保留期` 的素材：先 `DELETE ... RETURNING` 原子删行（语句自带 `post_id IS NULL` 谓词，与并发绑定互斥，不会误删刚绑定的素材），再删原始/缩略图/封面文件；文件删除失败只记日志、不回滚数据库行。保留期、批大小与开关分别为 `orphan-retention-hours`、`cleanup-batch-size`、`cleanup-enabled`（集成测试置 `false` 关掉调度，直接调服务方法保证断言确定性）。
- **前端时长预检**：`probeVideoDuration` 读本地视频元数据（5 秒超时、失败返回空），`exceedsDurationLimit` 给 1 秒容器误差容差；读不到时长时放行、由服务端兜底，不因探测器失灵阻断发布。
- **后台治理门面**：`PostModerationService`（筛选 / 下架 / 恢复 / 软删）与 `TagModerationService`（筛选 / 改名 / 删除）是 `module.admin` 唯一允许调用的入口；`takedown` / `restore` 的 SQL 不含 `visibility`，下架不得覆盖可见性；状态机非法流转与目标不存在统一 `30001` / `30203`。

## 前端四包工作区与契约同步链路

前端源码位于 `frontend/`（`pnpm workspace`，要求 `Node >= 22`、`pnpm 12.23.0`），当前已落盘四包工程底座与契约生成流水线：

```text
frontend/
├── packages/
│   ├── shared/   # openapi.json、Orval 生成客户端（src/api/generated/）、纯 TS Axios mutator 与 ApiError
│   └── ui/       # Tailwind CSS v4 语义令牌（theme.css，纯本地系统字体）、cn() 与 9 个 shadcn-vue/reka-ui 基础原语
└── apps/
    ├── web-user/ # 用户端 Vue 3 应用壳（端口 5173，/api 代理 localhost:8080，Token 键 landfall:user:token；含 features/auth/ 登录/注册/改密弹窗、features/media/ 九宫格上传与播放器、features/post-editor/ 创建与编辑共用表单，路由 /publish 与 /posts/:postId/edit）
    └── web-admin/# 管理后台 Vue 3 应用壳（端口 5174，/api 代理 localhost:8080，Token 键 landfall:admin:token；含 /login 登录页、admin:access 与细粒度权限路由守卫、/403 无权限页，以及 AdminShell 下的 /dashboard 看板、/words 敏感词库、/users 用户管理、/roles 角色权限树与 /posts 作品管理）
```

- **免容器 OpenAPI 契约导出与 Orval 转换**：`backend/src/test/java/com/landfall/common/openapi/OpenApiContractExportTest.java` 通过 ArchUnit 扫描生产 `@RestController` 并经 `SpringObjenesis` 零依赖实例化，免连 PostgreSQL/Redis 即可经 `make openapi-export` 写出键序稳定的 `frontend/packages/shared/openapi.json`；`frontend/packages/shared/orval-transformer.ts` 过滤 2xx（含 `206` Range）裸二进制媒体流响应端点并将 2xx 成功响应 `ApiResponse<T>` 解包为内层业务类型（`ApiResponseVoid` 转为 `void`），仅清理不再被引用的外壳 Schema，与 `frontend/packages/shared/src/http/mutator.ts` 运行期解包行为保持编译期/运行期一致。
- **纯 TS 传输层与双端解耦**：`frontend/packages/shared/src/http/mutator.ts` 通过 `configureApiClient({ getToken, onUnauthorized, onForbidden })` 注入各端会话与鉴权回调，统一注入 `Authorization: Bearer <token>`、`code === 0` 解包内层 `data`、原样透传请求取消（`axios.isCancel`），其余业务拒绝与异常统一抛出带 `code`、`message`、`httpStatus`、`traceId` 的 `ApiError`；双端通过 `createTokenStorage` 隔离存储 `landfall:user:token` 与 `landfall:admin:token`。

## 自动化架构与质量门禁

- **后端 ArchUnit**（`backend/src/test/java/com/landfall/architecture/ModuleArchitectureTest.java`）：校验 `com.landfall.module.(*)..` 跨模块与非模块禁止访问 `..internal..`（附测试夹具自证拦截生效）、业务模块与 `common` 子包无循环依赖、Controller 不依赖本仓 `*Mapper`/`*Entity`/`@TableName`、禁止字段注入及生产类非空扫描守卫。
- **前端静态与分层门禁**：`frontend/oxlint.config.ts` 通过 `no-restricted-imports` 机械拦截双前端手写裸 `axios`、跨 `features/*` 深层导入私有文件、`views`/`layouts`/`features` 逆向依赖、`shared`/`ui` 反向耦合与 `const enum`；`frontend/tsconfig.base.json` 启用 `strict` 与 `erasableSyntaxOnly`（编译器级禁止全部 TS `enum`）；`frontend/.oxfmtrc.json` 负责 `.ts`/`.vue`/`.css`/`.json` 统一格式化。
- **双轨门禁串联**：
  - 快速门禁（免容器）：`Makefile` 暴露 `make check-docs`、`make check-migrations`（`scripts/check-migrations.py` 拦截对 `origin/dev` 历史 `V*.sql` 的改/删）、`make backend-style-check`、`make backend-verify`（`*Test.java`、ArchUnit、打包、Spotless、Checkstyle）、`make openapi-export`、`make check-contract`（导出 OpenAPI + 重新生成客户端并校验 `git diff --exit-code` 与未跟踪文件零漂移）、`make frontend-style-check` 与 `make frontend-verify`（`oxfmt --check`、`oxlint`、全工作区 `vue-tsc`/`tsc --noEmit`、Vitest 单测与双端 `vite build`），供本地、`.pre-commit-config.yaml` 与 `.github/workflows/ci.yml` 的 `verify` 任务复用；
  - 真库集成门禁：`make backend-it`（`*IT.java`，由 `AbstractIntegrationTest` 动态建删临时 PostgreSQL 16 库并隔离 Redis DB `15`），供本地 `make up` 后与 CI 的 `integration-test` 任务（挂载 `postgres:16-alpine` + `redis:7-alpine` 服务容器）执行。
