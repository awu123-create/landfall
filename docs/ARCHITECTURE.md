# Landfall（见屿）架构设计

> **唯一事实来源约定**：PostgreSQL 16 是唯一关系型业务真源（DDL 真源为 `backend/src/main/resources/db/migration/V*.sql`），MinIO / S3 持久化不可变媒体对象字节，Redis 7 仅承载会话与可重建缓存；REST 契约与错误码真源为 `frontend/packages/shared/openapi.json` 与 `ErrorCode.java`。本文只记录跨文件架构边界、并发不变量与选型取舍，不重复抄写表结构或路由清单。

---

## 一、三组件真源分工与故障自愈矩阵

| 组件 | 职责 | 关键结构 | 丢失影响与恢复路径 |
| :--- | :--- | :--- | :--- |
| **PostgreSQL 16** | 唯一关系型业务真相：用户与 5 表树形 RBAC、作品与标签、媒体上传会话与正式素材、关注/赞/藏/评分/两级评论与评论赞举、敏感词库、活跃流水 | `V001`~`V013` 共 19 张物理表（主键统一 RFC 9562 UUIDv7） | 不可丢失（依赖 PG 数据卷与事务持久化） |
| **MinIO / S3** | 私有桶持久化原始图片/MP4 与客户端派生缩略图/视频首帧封面；直传与直读均经限时 SigV4 预签名 URL 直连对象存储 | 桶 `landfall-media`，对象键 `media/{assetId}/...` | 对象不可丢失；半途放弃或软删解绑产生的孤儿对象由 `MediaOrphanCleanupService` 定时幂等回收 |
| **Redis 7** | Sa-Token `OpaqueToken` 会话、带 `rbac_version` 校验的用户权限快照缓存、DFA 敏感词库版本号 `landfall:moderation:words:version`、AI 用户每日限流计数 `landfall:ai:quota:user:*` | 内存键值（测试隔离使用 DB `15`） | **可自愈**：清空后在线用户重新登录即可，权限快照与敏感词前缀树下次请求自动从 PG 重建，每日 AI 限额按自然日重建 |

---

## 二、模块边界与表独占归属

后端（`com.landfall`）采用单向分层与表独占模块化单体，违规跨模块引用或越界写表由 `ModuleArchitectureTest` 在编译测试期直接拦截：

- **公共与基础设施层**：`common`（统一信封 `ApiResponse<T>`、`TraceIdFilter`、`GlobalExceptionHandler`、分页钳位 `PaginationProperties`、UUIDv7 生成与 `user_activity_logs` 读写门面）；`storage`（纯净对象存储端口 `StorageAdapter` 与 `S3StorageAdapter`，零业务/Servlet/本地磁盘依赖）。
- **业务模块与 19 张物理表独占归属**：
  - `module.auth`：`sys_user`、`sys_role`、`sys_permission`、`sys_user_role`、`sys_role_permission`（公开门面：`AuthContext`、`UserDirectory`、`UserWriteGuard`、`UserRegistrationMetrics`、`UserSoftDeletedEvent`）；
  - `module.social`：`user_follows`（公开门面：`MutualFollowDirectory`、`UserFollowCleanupService`）；
  - `module.media`：`media_upload_sessions`、`media_assets`（公开门面：`MediaAssetBinder`、`MediaAssetQuery`、`BoundPostPlayabilityLookup` 及与 `com.landfall.worker` 共享的 `Transcode*` 契约记录；另含 `@Hidden` 的内部转码编排接口 `/api/v1/internal/media/jobs/**`，仅供纯 Java 21 `media-worker` 容器凭 `X-Worker-Token` 调用）；
  - `module.post`：`posts`、`tags`、`post_tags`（公开门面：`PostAccessPolicy`、`PostInteractionSupport`、`PostAiContentQuery`、`PostStatMetrics`、`PostModerationService`、`TagModerationService`；本模块同时独占作品公开只读入口：`GET /api/v1/public/posts`（发现流）、`/posts/search`（多维检索）、`/posts/{postId}`（详情聚合）、`/tags`（公开热门标签），以及需登录的 `GET /api/v1/posts/mine`）；
  - `module.interaction`：`post_likes`、`post_collects`、`post_ratings`、`comments`、`comment_likes`、`comment_reports`（公开门面：`PostViewerInteractionLookup`、`CommentAiContentQuery`、`CommentModerationService`、`UserInteractionCleanupService`）；
  - `module.moderation`：`sensitive_words`（公开门面：`SensitiveWordGuard`）；
  - `module.ai`、`module.recommendation`、`module.stat`、`module.admin`：**零自有物理表**，仅组合各模块公开门面完成 OpenAI 兼容创作助手与详情双总结（基于 `com.openai:openai-java`、`Asia/Shanghai` 自然日 Redis Lua 限流 `429 / 60001`、未配密钥/超时/异常 `503 / 60002` 降级，并经 `PostAiContentQuery` 与 `CommentAiContentQuery` 隔离无权作品与不可见评论）、个性化重排、看板聚合（`Asia/Shanghai` 自然日口径）与后台治理鉴权。

前端（`frontend/`）采用四包工作区，分层依赖由 `frontend/oxlint.config.ts` 与 `tsconfig.base.json`（`strict` + `erasableSyntaxOnly`）硬约束：

- `packages/shared`：`openapi.json`、Orval 生成客户端（`orval-transformer.ts` 编译期解包 `ApiResponse<T>`）与 `mutator.ts`（运行期注入令牌、解包 `code === 0` 并抛出 `ApiError`）；
- `packages/ui`：Tailwind CSS v4 语义主题令牌与无业务基础原语；
- `apps/web-user`（`5173`）与 `apps/web-admin`（`5174`）：各自隔离存储 `landfall:user:token` / `landfall:admin:token`，组件统一经 `@tanstack/vue-query` 消费生成客户端，禁止手写裸 `axios` 或跨 `features/*` 深层导入私有实现；容器部署时由 Nginx 提供 SPA `try_files` 回退并将 `/api/` 反代至 `backend:8080`。

---

## 三、跨模块并发与领域不变量

1. **全局无环加锁偏序与在途写入围栏**：跨表事务严格遵循 `sys_role(id↑) -> sys_user(id↑) -> posts(id↑, FOR NO KEY UPDATE) -> 明细表`。所有业务写入口通过 `UserWriteGuard` 对操作者（及被关注目标）加 `sys_user FOR SHARE` 锁，与后台软删用户的 `FOR UPDATE` 互斥，杜绝软删级联清理（`UserSoftDeleteCleanupListener`）期间产生孤儿作品或互动计数漂移。
2. **RBAC 撤权缓存一致性**：变更用户角色或角色权限树在短事务内递增 `sys_user.rbac_version`，提交后再驱逐 Redis 缓存与失效会话，阻止并发慢请求将撤权前的旧权限集合回填进缓存。
3. **可见性与治理正交及 `PRIVATE` 绝对隐私隔离**：作品 `visibility`（`PUBLIC` / `FRIENDS` / `PRIVATE`）与 `status`（`PUBLISHED` / `TAKEDOWN` / `DELETED`）相互独立。`PostAccessPolicy` 与查询 SQL 谓词保持严格等价（`PostReadIT` 与 `CommunityStatefulFuzzIT` 对拍验证）；`PRIVATE` 作品仅作者本人可见，完全排除在后台作品检索、后台下架/恢复/删除（一律返 `404 / 30001`）、后台评论治理、后台标签统计与看板计数之外。
4. **两级评论根支配子树与阿瓦隆影子隐藏**：作品发布/编辑与个人资料修改命中任意启用敏感词直接拒绝（`400 / 30004`）；评论命中 `HIGH` 敏感词直接拒绝（`400 / 30004`），命中 `NORMAL` 敏感词正常返回 `200` 并落为 `SHADOW_HIDDEN`（仅发评人本人与后台可见）。作品公开 `comment_count` 严格等于「自身 `NORMAL` 且所属根评论亦为 `NORMAL`」的评论数；根评论处于 `SHADOW_HIDDEN` / `TAKEDOWN` / `DELETED` 时对普通访问者隐藏整棵子树并拒绝新增子回复（`40003`），根评论下架与恢复同步重算有效子树计数。个人收藏列表在作品变为不可见时保留固定分页槽位并以 `available = false` 置空全部元数据防侧信道泄露。
5. **媒体双表预签名直传与校验边界**：`createUpload` 校验扩展名/MIME/大小后将 `Content-Type` 与文件 `SHA-256` 签入 `S3Presigner`（基于浏览器可达的 `publicEndpoint` 离线签名），仅在 `media_upload_sessions` 插入 `PENDING` 会话草稿并返回 `sessionId`；客户端直传对象存储后调用 `POST /api/v1/media/uploads/{sessionId}/complete`，服务端在数据库事务外经内网 `endpoint` 执行 `HEAD` 元数据对账（大小、MIME 与对象存储回传的 `checksumSHA256` 摘要；摘要缺失或不符一律拒绝，不静默放行）与 `Range: bytes=0-31` 首部魔数核验（含 PNG IHDR 8000 万像素炸弹拦截），违规当场删除 `PENDING` 会话与 S3 对象，通过后在短事务内将会话置 `COMMITTED` 并首次写入 `media_assets`（表内无 `uploaded_at` 可空列，入表即已核验正式素材）。短视频 60 秒时长上限仅由前端 `probeVideoDuration` 做交互预检，服务端只核验字节大小、MIME 与容器魔数。

6. **视频长轮询转码编排、世代围栏与独立签名播放列表**：前端 Nginx 显式拦截 `/api/v1/internal/` 返回 `404`，后端内部接口由 `X-Worker-Token`（两侧 SHA-256 后 `MessageDigest.isEqual`，未配密钥默认拒绝一切调用）独立防护并标 `@Hidden`。`claim?waitSeconds=15`（钳位 `0..15`）用单条 `FOR UPDATE SKIP LOCKED` SQL 原子领取 `FALLBACK_READY` 或租约超时的 `PROCESSING` 行，递增 `transcode_attempt` 并设置 `transcode_lease_until`（默认 2 分钟，worker 处理期间每 20 秒调 `renew` 心跳续租，世代已变则立刻强杀本地 FFmpeg 放弃任务）；停机与等待者满载时 `claim` 先短路返回 `204`，一次库都不查。无任务时挂起 `DeferredResult` 释放 Tomcat 线程与数据库连接，新视频 `completeUpload` 落库后内存瞬时唤醒（`<10ms`）。切片键按世代隔离为 `media/{assetId}/attempts/{attempt}/stream.ts`，`renew`（心跳续租）、`upload-target`（续租并绑定输出摘要）、`complete`（`HlsPlaylistParser` 逐行白名单校验 m3u8 + `HEAD` 核验切片，相同已完成 `attempt` 幂等成功）与 `fail`（绝不触碰 `play_mode`）均校验当前 `PROCESSING + transcode_attempt`，旧 Worker 迟到回报一律 `404 / 30114`。播放列表由独立 `MEDIA_PLAYLIST_SECRET`（未配时启动用 `SecureRandom` 生成 256-bit 内存密钥）做 HMAC 签名；`MediaPlaylistService` 要求 `post_id IS NOT NULL` 且经 `BoundPostPlayabilityLookup` 确认关联作品仍处于 `PUBLISHED`，`Cache-Control` 按 `min(exp - now, readUrlTtl - 5s)` 钳位，约定见 [docs/specs/media-hls-playlist.md](specs/media-hls-playlist.md)。`MediaOrphanCleanupService` 分别回收超期 `PENDING` 会话与超期未绑定且无有效转码租约的 `media_assets`，一律先删 S3 对象（含历史 `1..transcode_attempt` 切片）全部成功后再删数据库行。转码执行体为 `backend` 内置但不启动 Spring 的纯 Java 21 `com.landfall.worker`（`backend/Dockerfile` `target: media-worker`，`-Xmx96m`，ArchUnit 硬禁依赖 Spring / JDBC / MyBatis / Redis / AWS S3 SDK）；对象存储维持 `S3_ENDPOINT` 与 `S3_PUBLIC_ENDPOINT` 双端点，`S3_PUBLIC_ENDPOINT` 非本地回环时 Worker 预签名自动复用 `publicPresigner`，消除双机 `--add-host minio`。`make verify` 拉起双 target 容器并以 `smoke.py --require-hls` 做真 FFmpeg 端到端门禁。

7. **对象存储与数据库的协作规则**：数据库只持有对象引用与已核验事实，对象存储持有不可变字节，领域代码只依赖 `StorageAdapter` 窄端口。三条硬规则：① 未完成、失败或迟到的对象是**孤儿候选**，允许存在，由 `MediaOrphanCleanupService` 回收或运维对账清理，不要求写入路径当场清干净；② **有数据库引用但对象缺失是完整性事故** —— 因此删除一律先删对象、全部成功后再删数据库行，迁移与清理都不得留下悬空引用；③ `media_upload_sessions` 行是长期保留的上传事实（`completeUpload` 的幂等重放依赖它），只回收超期 `PENDING` 会话，`COMMITTED` 会话不删。

8. **公开聚合不得反推非公开内容**：公开热门标签 `GET /api/v1/public/tags` 只统计 `status = 'PUBLISHED' AND visibility = 'PUBLIC'` 作品上的标签引用，私密、仅好友可见、已下架与已删除作品一概不计入 `postCount`，否则可借某个冷门标签的计数反推他人私密作品的存在；口径与第 3 条「`PRIVATE` 作品完全排除在后台检索、统计与治理之外」一致，由 `PostReadIT#hotTagsOnlyCountPublishedPublicPosts` 守住。该接口与发现流、检索、详情同属 `module.post` 的公开只读入口，返回按关联公开作品数倒序、同数按标签名升序，`limit` 缺省 30 并收敛到 `1..50`，不做参数报错。

9. **评论互动统一准入与锁序**：评论点赞、取消赞与举报三个写入口统一经 `CommentEngagementService#lockInteractableComment`，固定按 `sys_user FOR SHARE` → 无锁初读评论取所属作品 → `posts FOR NO KEY UPDATE` 且作品 `PUBLISHED` 且对操作者可见 → 持作品锁重读目标评论与所属根评论并校验均 `NORMAL`、根评论属于同一作品且 `root_id IS NULL` 的顺序执行。评论不存在、作品无权互动或目标/根评论非 `NORMAL` 一律 `404 / 30001`（含作者本人软隐藏/下架评论），举报自己的正常评论仍为 `40004`，重复点赞、取消赞与举报保持幂等且计数与明细同事务零漂移。

10. **统计看板统一有效口径**：`StatQueryService.overview()` 经只读 `REPEATABLE_READ` 事务读取单一数据库快照。`dailyTrends[].postCount` 直接按 `posts.created_at` 以 `Asia/Shanghai` 自然日归日且只统计查询时仍为 `PUBLISHED + PUBLIC` 的作品；`totalPosts`、`topTags`、`contentTypeDistribution`、`topRatedPosts` 同样只含 `PUBLISHED + PUBLIC`，排除 `PRIVATE`、`FRIENDS`、`TAKEDOWN` 与 `DELETED`。七日 `dailyDau` 与顶部 `todayDau` 统一为「当日有行为且查询时未软删的去重用户数」，活跃榜按 `action_count DESC, user_id ASC` 稳定排序并分批读取候选用户，二者均经 `UserDirectory` 分批过滤软删账号（`common.activity` 不直接读取或关联 `sys_user`），凑满 8 名有效用户或候选流尽即停。

11. **读路径快照事务的生效边界**：Spring 的事务属性源默认只对 `public` 方法生效，包级私有或 `protected` 方法上的 `@Transactional` 会被静默忽略，同类内部自调用同样绕过代理，这两种情况下注解都不会开启事务。因此非 `public` 或存在类内自调用的快照读入口（`StatQueryService.overview`、`PostCommentService.list`、`MyCollectionService.page`、`PostInteractionService.state` / `batchStates`、`PostRatingService.state`）统一经 `TransactionTemplates.readOnlyRepeatableRead(...)` 显式开启只读 `REPEATABLE_READ` 事务；既有 `public` 读门面（如 `PostQueryService`、`CommentModerationService.page`）仍沿用生效的 `@Transactional`，不为迁就框架放宽方法可见性。

---

## 四、核心 Why Not（选型否决原因）

- **为何不经后端代理媒体字节流，也不设 `staging/ + CopyObject` 搬运**：后端转发图片与视频 Range 流会占用 JVM 堆与容器带宽；同桶 `CopyObject` 会令大视频产生双倍对象存储写放大。采用固定对象键 + 预签名绑定 `SHA-256` 校验头 + `completeUpload` 首部魔数核验，配合 `endpoint`（容器内网核验/清理）与 `publicEndpoint`（宿主机/浏览器离线签名）双端点分离，在零字节中转与零二次拷贝下保证预签名 `Host` 合法且未核验对象永不被业务引用。
- **为何 HLS 播放列表用服务端签名地址而不是把 m3u8 也当普通对象直链**：单文件切片的 m3u8 内部仍以相对路径 `stream.ts` 引用私有对象，浏览器按相对路径取分片必然 403；若把 m3u8 与切片都签成长期直链，等于把“谁都能拿的地址”写进详情缓存，可见性只能靠前端自觉。改为「详情按权限下发短期签名地址 + 端点内改写切片 URI 为预签名地址」，密钥与切片地址都不出服务端，`exp` 到期即失效（`playlist-ttl-minutes`），伪造地址只会命中 `404 / 30116` 而无法枚举素材。
- **为何关键词检索使用转义 `ILIKE` 而非 `pg_trgm` GIN 索引**：PostgreSQL `pg_trgm` 以三元组切分文本，对 1~2 字中文高频词（如“海”“咖啡”）无法命中索引且易退化。当前规模下采用 `SqlPatterns.containsIlike` 转义通配符后的 `ILIKE ... ESCAPE '\'`，保证短中文关键词精确召回。
- **为何列表统一采用 `page/pageSize` 偏移分页而非游标分页**：发现流支持 `HOT`、`TOP_RATED`（`rating_count >= 3`）与个性化 `RECOMMEND`（近期互动标签偏好 × 时间重力衰减）等动态分值排序，游标翻页在分值实时变化下易漏项或需暴露复杂复合游标；统一经 `PaginationProperties`（上限钳位 `100`）输出五字段 `PageResult<T>` 保持前后端契约一致。
- **为何无权访问与资源不存在统一返回 `404`（`30001` / `10404`）而非 `403`**：区分 `403` 与 `404` 会允许外部调用方通过遍历 UUID 探测 `PRIVATE` 私密作品、`FRIENDS` 好友作品或他人 `SHADOW_HIDDEN` 评论是否存在；统一返回 `404` 消除存在性侧信道。

---

## 五、质量与验证门禁

- **本地提交前（`.pre-commit-config.yaml`）**：仅对暂存区执行秒级文件卫生、`check-ast`、后端 `Spotless + Checkstyle` 与前端 `oxfmt + oxlint`。
- **静态、单测与契约零漂移（`make check` / CI `Lint, Test & Build`）**：Gitleaks 密钥扫描、已合入 Flyway 迁移 `git diff` 不可变检查、`make backend-verify`（含 ArchUnit、`DfaMatcherTest` 随机重叠词典对拍与 `OpenApiContractExportTest` 全契约结构不变量扫描）、`make check-contract`、`make frontend-verify`（含 `permission-tree.spec.ts` 随机树勾选级联属性测试与双端生产构建）。
- **真容器状态机对拍与全栈黑盒验收（CI `Integration Tests`）**：`make backend-it`（真实 PG 16 + Redis 7 + MinIO 集成测试及 `CommunityStatefulFuzzIT` 多角色随机 HTTP 状态机与内存 Reference Oracle 差分对拍），随后执行 `make up && make seed && make smoke` 验证 6 容器编排、Nginx `/api` 反代与预签名媒体直传/Range 直读全链路。
