# Landfall（见屿）当前代码树架构

> 本文档严格描述**当前分支磁盘上已落地**的代码结构与运行链路；快速启动与目录入口见 [README.md](../README.md)，尚未落盘的业务模块与后续页面规划见 [docs/specs/design-proposal.md](./specs/design-proposal.md)。

## 后端包结构与依赖方向

后端源码位于 `backend/src/main/java/com/landfall/`（Java 21 + Spring Boot 3.4.5），当前落盘 `LandfallApplication`、跨模块公共底座 `common`，以及 `admin`、`auth`、`interaction`、`moderation`、`post`、`recommendation`、`social`、`stat` 八个业务模块与 `media`、`storage` 两个基础模块：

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
│   ├── admin                    # 管理后台控制器与跨模块软删清理编排（无自有业务表，仅通过各模块公开门面协作）
│   │   └── internal             # AdminPostController、AdminTagController、AdminCommentController、UserSoftDeleteCleanupListener
│   ├── auth                     # 跨模块公开面：AuthContext、AuthenticatedUser、UserDirectory、UserWriteGuard、UserRegistrationMetrics、UserSoftDeletedEvent
│   │   └── internal             # 注册/登录/OpaqueToken 会话、后台用户与 RBAC 角色权限树管理及 sys_* 持久化映射
│   ├── interaction              # 互动与评论治理公开面：CommentModerationService、CommentAdminQuery、UserInteractionCleanupService
│   │   └── internal             # 点赞/收藏/评分/两级评论控制器与服务、我的收藏分页、CommentAccessPolicy、PostViewerInteractionLookupImpl
│   ├── moderation               # 敏感词同步检测门面：SensitiveWordGuard、SensitiveCheckResult、SensitiveWordLevel、SensitiveWordMatch
│   │   └── internal             # DfaMatcher、SensitiveWordEngine（Redis 版本号热更新）、SensitiveWordController/Service/Mapper
│   ├── post                     # 作品读写、互动支撑与后台治理门面：PostAccessPolicy、PostInteractionSupport、PostViewerInteractionLookup、PostStatMetrics、PostModerationService、TagModerationService
│   │   └── internal             # PublicPostController（发现流/检索/详情）、PostController（发帖/编辑/删除/编辑草稿）、PostQueryService、PostCommandService、PostStatConfig、读写 DTO
│   ├── recommendation           # 推荐排序服务：PostRecommendationRanker、RecommendationCandidate（互动热度 × 时间衰减 × 用户标签偏好）
│   ├── media                    # 媒体对象存储先传后绑：公开门面 MediaAssetBinder、MediaAssetQuery、MediaAssetView
│   │   └── internal             # MediaUploadController/MediaUploadService（两步预签名直传与魔数核验）、MediaAssetQueryService、MediaOrphanCleanupService
│   ├── social                   # 关注关系与用户主页（公开门面 MutualFollowDirectory、UserFollowCleanupService）
│   │   └── internal             # FollowController/FollowService（写）、ProfileController/ProfileQueryService（公开读）、UserFollowMapper/UserFollowEntity
│   └── stat                     # 管理后台统计看板概览（活跃指标、近 7 日趋势、热门标签、内容形态占比与高分作品榜）
│       └── internal             # StatController/StatQueryService/StatOverviewResp/DailyStatResp/TagStatResp/ContentTypeStatResp/TopRatedPostStatResp
└── storage                      # 纯净对象存储端口 StorageAdapter（presignPut/presignGet/inspect/readHeader/delete）、S3StorageAdapter 实现与 StorageProperties
```

## 作品读取链路（包 3）

公开读取统一挂在 `/api/v1/public/**`，由安全配置逐条显式放行；携带有效令牌时注入访问者上下文，用于作者本人可见自己的私密作品。

| 端点 | 用途 | 实现 |
| :--- | :--- | :--- |
| `GET /api/v1/public/posts` | 发现流分页（`LATEST` / `HOT` / `TOP_RATED` / `RECOMMEND`） | `PublicPostController` → `PostQueryService#listFeed` |
| `GET /api/v1/public/posts/search` | 关键词 / 多标签 AND / 发布日期区间 / 内容形态 | `PostQueryService#search` |
| `GET /api/v1/public/posts/{postId}` | 详情聚合（作品 + 媒体 + 作者 + 统计 + 评分） | `PostQueryService#getDetail` |

- **可见性**：查询层把 `PostAccessPolicy.canView` 的判定翻译成 SQL 谓词，两者由 `PostReadIT#visibilityPolicyAndSqlAgree` 参数化对拍，防止 Java 与 SQL 两份实现漂移。
- **封面**：`posts` 不存封面，查询层仅对当前页作品 ID 调用 `MediaAssetQuery#findCoverUrlsByPostIds` 执行单条 `DISTINCT ON (post_id)` 批量查询并在内存离线签发限时 `GET` URL（图文优先缩略图回退原图，视频取封面），不跨模块直查 `media_assets` 表，也无对象存储网络 N+1。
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
- **行锁、防提权/防自锁、软删级联清理与提交后会话失效**：四类写操作均在 `TransactionTemplate` 短事务内按 UUID 升序加锁（目标用户 `SysUserMapper.selectActiveIdForUpdate` `FOR UPDATE`，跨账号时对操作者加 `selectActiveStatusForShare` `FOR SHARE`，消除并发互降/撤权写偏斜；目标未命中或已软删返 `404` + `50002`）；各业务写入口（发帖、关注、点赞、收藏、评分、评论）统一在事务起点经 `UserWriteGuard` 对当前操作者（及被关注目标）加 `sys_user` `FOR SHARE` 锁，与后台软删 `FOR UPDATE` 互斥，杜绝已软删账号产生在途孤儿写入。软删用户时在同一事务内同步发布 `UserSoftDeletedEvent`，由 `module.admin` 的 `UserSoftDeleteCleanupListener` 遵循全局无环锁偏序（`sys_role(id↑) -> sys_user(id↑) -> posts(id↑, FOR NO KEY UPDATE) -> 明细表`）先对受影响作品与该用户作品并集按 UUID 升序加锁，再依次清除双向 `user_follows`、删除点赞/收藏/评分、软删该用户评论与作品并解绑关联媒体、重算受影响作品计数与评分均值。禁止管理员对自己修改状态或软删（`400` + `20105`），允许管理员对自己重置密码；仅持有 `ROLE_ADMIN` 的操作者可变更其他 `ROLE_ADMIN` 账号的状态、密码、删除状态或角色集合，或向任意账号授予 `ROLE_ADMIN`（非超管越权一律返 `403` + `20003`）；超管不得摘除自身 `ROLE_ADMIN`（`400` + `20105`）；重置密码在事务外以 `SecureRandom` 拒绝采样生成 12 位三类字符临时密码并完成 BCrypt 哈希（明文仅本次响应返回、不落日志）；角色覆盖通过 `SysRoleMapper.selectByIdsForKeyShare` 校验角色存在（`404` + `70002`）；封禁、重置密码与软删在事务提交后执行全端踢下线（`StpUtil.logout`）并清除 `AuthRbacCache`，角色覆盖仅清缓存不踢会话。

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
- **统计口径与跨模块隔离**：`StatQueryService` 统一按 `Asia/Shanghai` 自然日构造近 7 日左闭右开区间 `[today - 6d 00:00:00, today + 1d 00:00:00)`，通过 `UserRegistrationMetrics` 读取未软删有效用户总数（`deleted_at IS NULL`）与每日新增注册数，通过 `ActivityLogQuery` 读取 `user_activity_logs` 每日去重活跃用户数（`COUNT(DISTINCT user_id)`），并通过 `PostStatMetrics` 跨模块聚合已发布公开作品总量（`status = 'PUBLISHED' AND visibility = 'PUBLIC'`，私密与仅好友作品不计入后台统计）、热门标签 Top 10、内容形态占比（固定按 `TEXT` / `IMAGE` / `VIDEO` 补 0）与高分作品榜 Top 8（`rating_count > 0`，作者昵称经 `UserDirectory` 批量解析）；缺失日统一补 `0` 且按日期升序返回，`todayNewUsers` 与 `todayDau` 直接取自同一窗口当日槽位。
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
GET    /api/v1/admin/posts                        → ApiResponse<PageResult<AdminPostResp>>
POST   /api/v1/admin/posts/{postId}/takedown      → ApiResponse<Void>
POST   /api/v1/admin/posts/{postId}/restore       → ApiResponse<Void>
DELETE /api/v1/admin/posts/{postId}               → ApiResponse<Void>
GET    /api/v1/admin/tags                         → ApiResponse<PageResult<AdminTagResp>>
DELETE /api/v1/admin/tags/{tagId}                 → ApiResponse<Void>
GET    /api/v1/admin/comments                     → ApiResponse<PageResult<CommentAdminSummary>>
POST   /api/v1/admin/comments/{commentId}/takedown → ApiResponse<Void>
POST   /api/v1/admin/comments/{commentId}/restore  → ApiResponse<Void>
```

- **只做聚合与鉴权**：`module.admin` 的 Controller 只负责 HTTP 参数、OpenAPI 声明与 `@SaCheckPermission` 校验，列表与治理动作全部委托 `PostModerationService`、`TagModerationService` 与 `CommentModerationService` 公开门面，不直连其它模块 `.internal` 或业务表（ArchUnit 门禁约束）。
- **细粒度权限点**：作品治理 `admin:post:manage`、标签治理 `admin:tag:manage`、评论治理 `admin:comment:manage` 已随 RBAC 基线迁移 [V001__auth_init_rbac.sql](../backend/src/main/resources/db/migration/V001__auth_init_rbac.sql) 写入 `sys_permission` 并授予内置角色；权限树接口自动带出，可在角色权限树页面动态授予自定义角色。标签话题不设后台改名入口，避免篡改用户已发布作品的标签表达。
- **私密作品完全隐私隔离与下架语义**：`PRIVATE` 作品完全排除在后台作品检索、后台下架/恢复/软删（返 `404` / `30001`）、后台评论列表与评论治理动作、以及后台标签作品计数与删除范围之外（仅关联 `PRIVATE` 作品且无任何非私密有效作品关联的私人标签不在后台标签列表暴露，删除亦返 `404` / `30203`）。对公开或好友作品执行下架 / 恢复只改 `posts.status`（`TAKEDOWN` ↔ `PUBLISHED`），作品原可见性保持不变；后台评论恢复仅允许 `SHADOW_HIDDEN` / `TAKEDOWN` 回到 `NORMAL`，拒绝复活用户自删的 `DELETED` 评论（返 `400` / `10400`）。

## 互动、两级评论与个人收藏链路（module.interaction · 包 4）

```text
POST   /api/v1/posts/{postId}/likes            → ApiResponse<PostInteractionStateResp>
DELETE /api/v1/posts/{postId}/likes            → ApiResponse<PostInteractionStateResp>
POST   /api/v1/posts/{postId}/collects         → ApiResponse<PostInteractionStateResp>
DELETE /api/v1/posts/{postId}/collects         → ApiResponse<PostInteractionStateResp>
PUT    /api/v1/posts/{postId}/rating           → ApiResponse<PostRatingStateResp>
POST   /api/v1/posts/{postId}/comments         → ApiResponse<CommentItemResp>
DELETE /api/v1/comments/{commentId}            → ApiResponse<Void>
GET    /api/v1/public/posts/{postId}/comments  → ApiResponse<PageResult<CommentItemResp>>
GET    /api/v1/me/collections                  → ApiResponse<PageResult<MyCollectedPostRow>>
```

- **可见性前置鉴权与表边界隔离**：所有公开互动读接口、批量互动状态查询及写接口统一先经 `PostInteractionSupport` 调用 `PostAccessPolicy` 校验当前访问者对作品的可见权（`PRIVATE` 仅作者、`FRIENDS` 仅作者与互关好友、`TAKEDOWN` 公开/好友作品仅作者与具备后台作品权限者可读但不可新增互动，无权统一返 `404` / `30001`）。`module.interaction` 独占 `post_likes`、`post_collects`、`post_ratings`、`comments` 四张表，对 `posts` 的行锁（`FOR NO KEY UPDATE`）与计数/均分回写全部经 `PostInteractionSupport` 完成，详情页的访问者互动状态则由 `PostViewerInteractionLookup` 反向提供给 `module.post`。
- **两级评论根支配子树与阿瓦隆影子隐藏**（迁移 [V011__interaction_comment_moderation.sql](../backend/src/main/resources/db/migration/V011__interaction_comment_moderation.sql)）：评论命中高危敏感词硬拦截（`400` / `30004`），命中一般敏感词正常返回 `200` 并落为 `SHADOW_HIDDEN`（仅评论作者本人与后台可见，不计入作品公开 `comment_count`）。公开 `comment_count` 严格等于「自身 `NORMAL` 且（若为子回复则所属根评论亦为 `NORMAL`）」的有效可见评论数；当根评论进入 `SHADOW_HIDDEN` / `TAKEDOWN` / `DELETED` 时，非特权访问者不可见整棵子树且禁止在其下继续回复（返 `400` / `40003`），根评论后台下架与恢复会自动重算整棵有效子树的 `comment_count`。前台 `DELETE /api/v1/comments/{commentId}` 严格仅允许评论作者本人自删（对非作者不可见的私密作品评论或隐藏评论统一返 `404` / `10404` 防存在性探测）。评论分页采用 3 条 `comments` 批量 SQL + 1 次 `UserDirectory.findAllByIds` 组装根评论、子回复预览与用户信息，消除逐条 N+1。
- **个人收藏定长分页与脱敏占位**：`GET /api/v1/me/collections` 在 `post_collects` 上执行固定页大小分页，再经 `PostInteractionSupport#findViewableCollectionSummaries` 批量回填当前仍对收藏者可见的作品摘要；作品转为私密、取消互关、下架或删除后保留收藏槽位并返回 `available = false`（标题、正文、形态、时间与统计计数全部置 `null` 防侧信道泄露），允许用户调用取消收藏清理失效条目（存在收藏行则幂等删除并返回归零计数，原本未收藏则返 `404` / `30001` 防存在性探测）。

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

## 媒体对象存储直传直读与作品写链路（media / post · 包 2）

```text
POST   /api/v1/media/uploads                    → ApiResponse<CreateMediaUploadResp> （登录，申请预签名 PUT）
POST   /api/v1/media/uploads/{assetId}/complete → ApiResponse<MediaUploadResp>       （上传者，HEAD + 32B 魔数确认）
GET    /api/v1/public/config/media              → ApiResponse<MediaUploadConfigResp> （游客）
POST   /api/v1/posts                            → ApiResponse<PostResp>              （登录，含 assetIds）
PUT    /api/v1/posts/{postId}                   → ApiResponse<Void>                  （作者）
DELETE /api/v1/posts/{postId}                   → ApiResponse<Void>                  （作者，逻辑删除）
GET    /api/v1/posts/{postId}/edit              → ApiResponse<PostEditResp>          （作者）
```

- **两步预签名直传 + 先传后绑**（详见 [docs/adr/0002-s3-presigned-media-direct-transfer.md](./adr/0002-s3-presigned-media-direct-transfer.md) 与迁移 [V010__media_object_storage.sql](../backend/src/main/resources/db/migration/V010__media_object_storage.sql)）：`MediaUploadService#createUpload` 校验扩展名/MIME/体积后生成不可变对象 Key，将 `Content-Type` 与文件 `SHA-256` 绑定进 `S3Presigner`（基于 `publicEndpoint` 签发）签名头并插入意向行（`post_id IS NULL`、`uploaded_at IS NULL`）；浏览器直传 MinIO/S3 后调 `completeUpload`，服务端在数据库事务外执行 `HEAD` 大小/MIME 对账与 `Range: bytes=0-31` 前 32 字节魔数核验（含 PNG IHDR 8000 万像素上限防护），通过后写 `uploaded_at = now()`，违规对象与意向行立即幂等清除；发布/编辑时 `MediaAssetBinder` 在作品事务内要求 `post_id IS NULL AND uploaded_at IS NOT NULL` 按序绑定，与库层 `chk_media_assets_bound_uploaded` 约束一致。
- **形态由素材推导**：`assetIds` 为空 → `TEXT`、全图片 1~9 张 → `IMAGE`、恰 1 视频 → `VIDEO`；混排与数量越界分别返回 `30109` / `30108`，`post_type` 不接受客户端声明。
- **编辑即整体替换**：`MediaAssetBinder.replaceBinding` 先把旧素材退回 `UNBOUND` 再绑新集合，换图、换序与图文→视频互转共用一条路径；失败由事务回滚恢复旧绑定（`PostEditDeleteIT` 有专项断言）。
- **终态逻辑删除与素材解绑**：`DELETE`（及后台作品软删、用户软删级联）将作品置为终态 `status='DELETED'` 并同步调用 `MediaAssetBinder.unbindAll` 解绑全部关联素材，由孤儿素材清理任务回收对象存储文件；重复删除幂等，「我的作品」（`GET /api/v1/posts/mine`）、公开读接口与 `PostAccessPolicy` 均排除 `DELETED` 作品并统一按 `30001` 隐藏。
- **客户端派生图与离线直读签名**：浏览器 `features/media/derived-media.ts` 使用 `<canvas>` 在本地生成长边 `640px` 的白底 JPEG 缩略图与 MP4 首帧封面随直传写入私有桶（失败自动降级不阻断原文件）；读取链路零后端字节流代理，列表封面与详情/编辑媒体明细统一经 `MediaAssetQuery` 按 `ORDER BY sort_order, created_at, id` 查询后在内存离线签发限时 `GET` URL，视频 `RANGE` 播放由浏览器直接向对象存储预签名 URL 发 `Range` 请求获取 `206` 响应。
- **前端媒体链路**：`features/media/direct-upload.ts` 用 Web Crypto 计算 `SHA-256` 并通过独立 `XMLHttpRequest`（原样透传签名头、不携带业务 `Bearer` 令牌或 Cookie）直传对象存储并上报进度；`MediaUploader` 支持多图并发上传按选图槽位保序、失败重试重新申请 `assetId`、缩略图裂图 `@error` 回退 `rawUrl` 及视频封面展示；`VideoPlayer` 与 `MediaGallery` 直接消费预签名 URL。
- **孤儿素材清理**：`MediaOrphanCleanupJob` 按 `landfall.media.cleanup-cron`（默认每小时第 17 分）触发 `MediaOrphanCleanupService`，分批删除 `post_id IS NULL AND created_at < now() - 保留期` 的已完成未绑定素材与半途放弃意向行：先 `DELETE ... FOR UPDATE SKIP LOCKED ... RETURNING` 原子删行，再幂等删除 `object_key / thumbnail_key / cover_key / hls_key` 对象；对象删除失败只记日志、不回滚数据库行。
- **前端时长预检**：`probeVideoDuration` 读本地视频元数据（5 秒超时、失败返回空），`exceedsDurationLimit` 给 1 秒容器误差容差；读不到时长时放行、由服务端兜底，不因探测器失灵阻断发布。
- **后台治理门面**：`PostModerationService`（非私密作品筛选 / 下架 / 恢复 / 软删）、`TagModerationService`（非私密有效作品口径筛选 / 删除）与 `CommentModerationService`（非私密作品评论筛选 / 下架 / 恢复）是 `module.admin` 唯一允许调用的治理入口；`takedown` / `restore` 的 SQL 不含 `visibility`，下架不覆盖原可见性；状态机非法流转与目标不存在统一 `30001` / `30203` / `40003` / `10400`。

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

- **后端 ArchUnit**（`backend/src/test/java/com/landfall/architecture/ModuleArchitectureTest.java`）：扫描 `com.landfall` 全量生产类，校验 `com.landfall.module.(*)..` 跨模块与非模块禁止访问 `..internal..`（附测试夹具自证拦截生效）、`storage` 包纯净边界（禁依赖业务模块、Web/Servlet 与本地文件系统类型）、全库 16 张物理表的模块独占 SQL / `@TableName` 归属（自动与 `db/migration/V*.sql` 中全部 `CREATE TABLE` 双向对账，新增未登记物理表即红灯失败）、业务模块与 `common` 子包无循环依赖、Controller 不依赖本仓 `*Mapper`/`*Entity`/`@TableName`、禁止字段注入及生产类非空扫描守卫。
- **前端静态与分层门禁**：`frontend/oxlint.config.ts` 通过 `no-restricted-imports` 机械拦截双前端手写裸 `axios`、跨 `features/*` 深层导入私有文件、`views`/`layouts`/`features` 逆向依赖、`shared`/`ui` 反向耦合与 `const enum`；`frontend/tsconfig.base.json` 启用 `strict` 与 `erasableSyntaxOnly`（编译器级禁止全部 TS `enum`）；`frontend/.oxfmtrc.json` 负责 `.ts`/`.vue`/`.css`/`.json` 统一格式化。
- **双轨门禁串联**：
  - 快速门禁（免容器）：`Makefile` 暴露 `make check-docs`、`make check-migrations`（`scripts/check-migrations.py` 拦截对 `origin/dev` 历史 `V*.sql` 的改/删）、`make backend-style-check`、`make backend-verify`（`*Test.java`、ArchUnit、打包、Spotless、Checkstyle）、`make openapi-export`、`make check-contract`（导出 OpenAPI + 重新生成客户端并校验 `git diff --exit-code` 与未跟踪文件零漂移）、`make frontend-style-check` 与 `make frontend-verify`（`oxfmt --check`、`oxlint`、全工作区 `vue-tsc`/`tsc --noEmit`、Vitest 单测与双端 `vite build`），供本地、`.pre-commit-config.yaml` 与 `.github/workflows/ci.yml` 的 `verify` 任务复用；
  - 真库集成门禁：`make backend-it`（`*IT.java`，由 `AbstractIntegrationTest` 动态建删临时 PostgreSQL 16 库、临时 S3 测试桶并隔离 Redis DB `15`，且拒绝非本地回环地址），供本地 `make up` 后与 CI 的 `integration-test` 任务（挂载 `postgres:16-alpine` + `redis:7-alpine` + `alpine/minio` 服务容器）执行。
