# 接口契约规范（API Contract Standard）

新增或修改后端 Controller 路由、请求/响应 DTO、SpringDoc OpenAPI 注解、错误码或 `frontend/packages/shared/openapi.json` 时阅读本文件。调用方原则与通用分级见 [CODING_STANDARDS.md](../../CODING_STANDARDS.md)。

## 路由前缀与资源路径（Paths）

所有后端 REST 接口统一挂载 `/api/v1` 前缀，路径片段命名资源，查询条件与命令参数随 Query 或 Body 传递：

- **显式公开只读前缀 `/api/v1/public/**`**：游客可直接访问的只读接口（公开配置、热门标签、发现流、公开检索、公开作品详情、公开评论分页、公开个人主页）统一归入 `/api/v1/public/**` 并在安全配置中逐条显式放行，严禁按 HTTP `GET` 方法粗暴全局放行。
- **前台认证与需登录业务前缀**：`/api/v1/auth/**`、`/api/v1/posts/**`、`/api/v1/media/**`、`/api/v1/comments/**`、`/api/v1/users/**`、`/api/v1/ai/**`。
- **管理后台前缀 `/api/v1/admin/**`**：后台全部接口挂载于此，统一强制要求 `admin:access` 准入权限及对应细粒度 `PermissionCode`。
- 路径层级表达资源从属关系（如 `/api/v1/posts/{postId}/comments`），路径变量统一采用 camelCase 资源标识（`{postId}`、`{commentId}`、`{userId}`）；所有只读查询无论过滤条件多少均使用 `GET` + Query 参数。

**Judgement.**

- 非标准增删改的业务动作作为目标资源下的动词子资源表达（如 `POST /api/v1/admin/users/{userId}/reset-password`、`PUT /api/v1/admin/users/{userId}/status`）。
- 用户分步执行的两个独立动作拆为两个端点，不用 `mode` 或 `dryRun` 布尔字段把两份契约塞进同一个接口。

## 响应信封、DTO 与字段一致性（Bodies and envelopes）

- **显式泛型信封**：所有 REST Controller 方法签名**必须显式返回 `ApiResponse<T>`**（列表分页返回 `ApiResponse<PageResult<T>>`，无业务数据写操作返回 `ApiResponse<Void>`）。禁止返回裸对象或裸 `String` 依赖全局 `ResponseBodyAdvice` 暗中包装，保证 SpringDoc 导出的 Schema 与真实 HTTP 响应完全一致。
- **信封与分页固定结构**：
  - `ApiResponse<T>` 固定包含 `code`（成功为 `0`）、`message`、`data`、`traceId`；请求头可选传 `X-Trace-Id`（仅接受 `^[A-Za-z0-9_-]{1,64}$`，缺失或非法时由服务端生成），服务端通过同名响应头 `X-Trace-Id` 与 `ApiResponse.traceId` 同步回传；
  - `PageResult<T>` 固定包含 `items`、`page`（从 `1` 起算）、`pageSize`（本次实际生效的页大小）、`total`、`hasMore`（时间流可附加可选 `cursor`）；
  - **分页入参契约**：`page` 与 `pageSize` 接受连续整数区间而非固定白名单（前端表格的 `10 / 20 / 50 / 100` 档位归 UI 预设）；缺省分别取 `1` 与可配置 `defaultSize`（默认 `20`）；`pageSize` 超过可配置 `maxSize`（默认 `100`）时静默钳位至 `maxSize` 并在 `PageResult.pageSize` 回传；`page < 1` 或 `pageSize < 1` 显式返回 `400` / `10400`。
- **DTO 命名与类型**：请求体使用 `<Operation>Req`，响应体使用 `<Operation>Resp`（Java 21 `record`），严禁将数据库 `Entity` 直接作为请求或响应类型暴露到契约层。
- **全契约同名同义**：同一领域概念在所有接口中保持相同字段名与类型——例如主键与关联 ID 在 JSON 中统一为 36 字符 UUID `string`（`postId`、`authorId`、`assetId`），所有时间字段统一为 ISO-8601 字符串，封闭状态集统一声明为枚举并在 `@Schema` 中暴露枚举值。
- 请求字段仅在服务端缺省即拒绝时标为必填（`@NotNull` / `@NotBlank`）；响应字段仅在每次返回均保证非空时标为 `required`，让 Orval 生成准确的 TypeScript 可空性。

## HTTP 状态码与错误码号段（Error codes）

HTTP 状态码表达传输与认证语义，业务分支判断**仅依赖 `ErrorCode` 数值码**，`message` 仅供人类阅读提示（前端逻辑严禁匹配 `message` 文本）：

| HTTP 状态码 | 适用语义 | 错误码号段归属（统一登记于公共 `ErrorCode` 枚举） |
| :--- | :--- | :--- |
| `200` | 业务执行成功（含阿瓦隆评论进入 `SHADOW_HIDDEN`） | `0` |
| `400` | 参数校验/反序列化失败或同步业务规则拒绝 | `10400` 通用参数错误；各包规则拦截归各自号段 |
| `401` | 未携带凭证（`20001`）或会话已过期/被踢下线（`20006`） | `2xxxx`（认证与会话） |
| `403` | 已登录但账号被封禁（`20004`）、缺后台准入（`20007`）或操作越权（`20003`） | `2xxxx`（RBAC 与权限） |
| `404` / `405` | 路由不存在（`10404`）、方法不支持（`10405`），或目标业务资源不存在/因可见性隐藏 | `1xxxx` 协议层；`3xxxx` 作品与媒体、`4xxxx` 评论与评分、`5xxxx` 社交用户、`7xxxx` 后台治理与角色 |
| `429` | 通用频控（`10429`）或个人每日 AI 助手额度耗尽（`60001`） | `1xxxx`、`6xxxx` |
| `500` / `503` | 内部未预期异常（`10500`）或上游大模型超时/未配密钥降级（`60002`） | `1xxxx`、`6xxxx` |

**5 位错误码百位子域分配表**（跨包并行防撞码；`1xxxx` 统一采用 `10000 + HTTP 状态码`）：

| 大段与归属 | 百位子段 | 覆盖范围与已登记基线码 |
| :--- | :--- | :--- |
| `1xxxx` 公共底座与协议层 | `104xx` / `105xx` | `10000 + HTTP 状态码`：`10400` 参数校验/反序列化、`10404` 路由不存在、`10405` 方法不支持、`10429` 通用频控、`10500` 系统内部异常 |
| `2xxxx` 认证与账号（包 1） | `200xx` / `201xx` | `200xx` 会话与权限（`20001`/`20003`/`20004`/`20006`/`20007`）；`201xx` 注册/登录/改密与当前管理员自操作保护（`20101` 重名、`20102` 重邮、`20103` 账密错误、`20104` 原密码错误、`20105` 管理员禁止对自身执行该操作） |
| `3xxxx` 内容、媒体与同步拦截（包 2 / 3 / 7） | `300xx` / `301xx` / `302xx` | `300xx` 作品与同步敏感词（`30001`/`30004`）；`301xx` 媒体上传/转码/先传后绑（包 2）；`302xx` 标签归一化与限制（包 2/3） |
| `4xxxx` 评论、评分与互动（包 4） | `400xx` / `401xx` | `400xx` 评分与评论核心（`40001`/`40003`）；`401xx` 回复层级与互动冲突扩展 |
| `5xxxx` 社交与关注（包 5） | `500xx` | `500xx` 用户主页与关注关系（`50001` 不能关注自己、`50002` 用户不存在） |
| `6xxxx` 大模型与 AI 代理（包 7） | `600xx` | `600xx` 配额与上游降级（`60001`/`60002`） |
| `7xxxx` 后台治理与 RBAC（包 1 / 6 / 7） | `700xx` / `701xx` / `702xx` | `700xx` RBAC 角色与权限树（包 1，`70001`～`70005`）；`701xx` 敏感词库与人工复审治理（包 7）；`702xx` 后台用户/作品/评论/标签治理（包 6） |

登记与治理铁律：
- 全后端只在公共 `ErrorCode` 枚举登记唯一真相，新增错误码必须在所属百位子域内登记且**同 PR 有真实抛出或映射方**（禁止提前写空壳常量）；
- 已对外使用的错误码退役后禁止复用于其他语义；
- 按 `ErrorCode` 绑定的 HTTP 状态码区分日志与告警责任：`4xx` 不打 `ERROR` 日志；`500` 在全局异常处理器唯一记录一次完整堆栈 `log.error` 并对外脱敏；`503` 归属外部依赖故障，独立记录降级日志而不伪装为用户输入错误或内部 bug。

## OpenAPI 快照与 Orval 生成流水线（Contract generation）

1. **契约与生成代码一并提交入库（严禁手改）**：后端新增或修改 Controller 路由、参数、DTO 字段或枚举时，在同一提交中导出更新 `frontend/packages/shared/openapi.json`，并在 `frontend/` 下运行 `pnpm api:generate`（Orval 按 `@Tag` 拆分，仅生成纯请求函数与 TypeScript 类型，排除二进制媒体流端点）将 `frontend/packages/shared/src/api/generated/` 一并提交入库。GitHub 上看代码可直接追踪生成的函数与类型签名；根目录 `.gitattributes` 通过 `frontend/packages/shared/src/api/generated/** linguist-generated=true` 自动折叠 PR 中的生成文件 Diff 噪音。
2. **合并冲突零手解规矩**：拉齐 `origin/dev` 时只要 `frontend/packages/shared/src/api/generated/` 出现冲突（或双边均修改过接口契约），**永远不手解 `generated/` 冲突**，对齐 `openapi.json` 后直接在 `frontend/` 下重跑一行 `pnpm api:generate` 全量覆盖。
3. **CI 防漏同步与类型门禁**：CI 流水线依次执行导出 OpenAPI → `pnpm --dir frontend api:generate` → `git diff --exit-code`（忘记重新生成提交直接红灯阻断），并在 `frontend/` 下运行全工作区 `vue-tsc --noEmit` 确保双端调用点零类型错误。

## 作品读接口（Post read endpoints · 包 3）

> **状态**：`Proposed`。本节的决策背景与取舍见 [ADR 0001](../adr/0001-post-read-query-contract.md)；实现切片 #24 / #25 合入 `dev` 时，本节随 ADR 一并转为现行契约。

### 端点

| 端点 | 鉴权 | 用途 | 成功响应 |
| :--- | :--- | :--- | :--- |
| `GET /api/v1/public/posts` | 游客放行（携带有效 Token 时注入用户上下文） | 发现流 | `ApiResponse<PageResult<PostSummaryResp>>` |
| `GET /api/v1/public/posts/{postId}` | 同上 | 作品详情聚合 | `ApiResponse<PostDetailResp>` |
| `GET /api/v1/public/posts/search` | 同上 | 多维检索 | `ApiResponse<PageResult<PostSummaryResp>>` |
| `GET /api/v1/posts/mine` | 需登录 | 我的作品 | `ApiResponse<PageResult<MyPostSummaryResp>>` |

### 查询参数

`PostFeedQueryReq`（发现流）：`page`、`pageSize`、`sort`（`LATEST` / `HOT` / `TOP_RATED` / `RECOMMEND`，缺省 `LATEST`）。

`PostSearchQueryReq`（检索）：上述三项，外加

| 参数 | 类型 | 含义 |
| :--- | :--- | :--- |
| `keyword` | `string` | 匹配 `title` 与 `content`，`ILIKE` 大小写不敏感 |
| `tagIds` | `UUID` 可重复参数 | 多标签为 **AND** 语义 |
| `from` / `to` | `YYYY-MM-DD` | 发布日期区间，按 `Asia/Shanghai` 折算为左闭右开 |
| `contentType` | `TEXT` / `IMAGE` / `VIDEO` | 内容形态过滤 |

检索要求上述过滤条件**至少一项非空**；全部为空时返回 `400` / `10400`，禁止无参全表导出。

### 响应字段

`PostSummaryResp`：`postId`(`UUID`)、`title`、`coverUrl`(可空)、`contentType`、`author{ userId, nickname, avatarUrl }`、`tags[{ tagId, name }]`、`stats{ likeCount, collectCount, commentCount, ratingCount, ratingAvg }`、`createdAt`(ISO-8601)。

`PostDetailResp`：`PostSummaryResp` 全部字段，外加 `content`、`media[{ assetId, mediaType, rawUrl, coverUrl, playMode, width, height, durationSeconds }]`、`rating{ avg, count }`、`currentUser`。

- `currentUser` 在游客访问时为 `null`；已登录时为 `{ liked, collected, followingAuthor, mutualFollow, myRating }`。其中互动状态由包 4 实现的 `PostViewerInteractionLookup` 公开门面按 `(postId, viewerId)` 回填，关注与互关状态走包 5 的 `MutualFollowDirectory` 门面，包 3 不跨模块直查互动或关注表。
- `mutualFollow` 表示**作者是否也关注了当前访问者**，与 `followingAuthor`（当前访问者是否关注作者）是两个方向，详情页关注按钮的「互相关注」态依赖它。该字段由服务端计算下发，**不允许前端为它额外发起请求**。当前已接入（走包 5 的 `MutualFollowDirectory` 门面）。
- `isSelf`（当前访问者是否即作者）**不在响应中下发**，由前端比较 `author.userId` 与当前登录用户 ID 得出，避免同一事实在契约里存两份。
- `RECOMMEND` 当前**直接等价于 `LATEST`**（包 7 排序服务未接入）。降级标记 `degraded` 随包 7 接入时一并引入到列表响应；在此之前不存在「已降级」与「正常推荐」的区别，无需该字段。

`MyPostSummaryResp`：`PostSummaryResp` 全部字段，外加 `visibility` 与 `status`，使作者能区分自己作品是公开、仅好友、仅自己，以及是否已被下架。

### 语义约定

- **可见性**：所有列表过滤与详情判定统一调用 `PostAccessPolicy`，且列表 SQL 条件须与 `canView` 同口径，杜绝「列表看得到、点进去 403」。
- **不存在与无权查看同响应**：详情对私密作品、他人仅好友作品、已下架作品与真实不存在的 ID 一律返回 `404` / `30001`，避免借响应差异探测作品存在性。
- **时间**：查询参数按 `Asia/Shanghai` 解释并折算为左闭右开 `[from 00:00:00, to + 1d 00:00:00)`，在查询层完成，不依赖数据库会话时区。
- **分页**：`page` 从 `1` 起算；`pageSize` 缺省 `defaultSize`、超过 `maxSize` 时钳位并在 `PageResult.pageSize` 回传；`page < 1` 或 `pageSize < 1` 返回 `400` / `10400`。
- **排序稳定性**：每个档位都必须带 tie-breaker（`created_at DESC, post_id DESC`），否则同秒创建的作品在翻页边界会重复或漏条。
- **`TOP_RATED` 门槛与降级**：默认要求 `rating_count >= 3`；全站无满足者时降级为「有评分即可」，降级在一次查询内完成，不返回空列表。
- **错误码**：复用 `30001`（作品不存在或无权查看）与 `10400`（参数校验失败）；标签数量或长度限制如需新增错误码，登记在 `302xx` 子域，且同一 PR 必须有真实抛出方。

## 媒体预签名直传与作品写接口（Media direct upload & post write · 包 2）

> **状态**：`Accepted`（架构取舍见 [ADR 0002](../adr/0002-s3-presigned-media-direct-transfer.md)，表结构演进见 [V005__media_asset_sort_order.sql](../../backend/src/main/resources/db/migration/V005__media_asset_sort_order.sql) 与 [V010__media_object_storage.sql](../../backend/src/main/resources/db/migration/V010__media_object_storage.sql)）。

### 端点

| 端点 | 鉴权 | 用途 | 成功响应 |
| :--- | :--- | :--- | :--- |
| `POST /api/v1/media/uploads` | 需登录 | 申请对象存储预签名直传授权并登记意向行（`uploaded_at IS NULL`） | `ApiResponse<CreateMediaUploadResp>` |
| `POST /api/v1/media/uploads/{assetId}/complete` | 上传者本人 | 核验对象存储文件大小、MIME 与前 32 字节魔数，转为可绑定的 `UNBOUND` 素材 | `ApiResponse<MediaUploadResp>` |
| `GET /api/v1/public/config/media` | 游客放行 | 上传限制（大小 / 数量 / 时长 / MIME） | `ApiResponse<MediaUploadConfigResp>` |
| `POST /api/v1/posts` | 需登录 | 发帖（纯文本 / 1~9 图 / 单视频），事务内绑定素材 | `ApiResponse<PostResp>` |
| `PUT /api/v1/posts/{postId}` | 作者本人 | 编辑正文、可见性、标签与素材集合 | `ApiResponse<Void>` |
| `DELETE /api/v1/posts/{postId}` | 作者本人 | 逻辑删除（`status=DELETED`） | `ApiResponse<Void>` |
| `GET /api/v1/posts/{postId}/edit` | 作者本人 | 编辑草稿回显（含有序 `assetIds` 与限时预签名媒体明细） | `ApiResponse<PostEditResp>` |

### 请求与响应字段

- `POST /api/v1/media/uploads`：请求 `CreateMediaUploadReq` 含 `fileName`、`contentType`（`image/jpeg` / `image/png` / `video/mp4`）、`sizeBytes`（`1` ~ `50MB`）、`sha256`（64 位小写十六进制）及可选派生 JPEG 声明 `derived{ contentType, sizeBytes, sha256 }`。响应 `CreateMediaUploadResp` 返回 `assetId`、`mediaType`、`originalUpload` 与可选 `derivedUpload`（均含 `method="PUT"`、`url`、必传签名头 `headers`、`expiresAt`）。
- `POST /api/v1/media/uploads/{assetId}/complete`：请求 `CompleteMediaUploadReq` 含可选展示元数据 `width`、`height`、`durationSeconds` 与布尔值 `derivedUploaded`。响应 `MediaUploadResp` 返回 `assetId`、`mediaType`、限时预签名读取地址 `rawUrl` / `thumbUrl` / `coverUrl`、`playMode`、`width`、`height`、`durationSeconds`、`sizeBytes`。
- `CreatePostReq` / `UpdatePostReq`：`title`、`content`（均必填）、`visibility`（缺省 `PUBLIC`）、`tagNames`、`assetIds`。**`assetIds` 的顺序即展示顺序**，落库写入 `media_assets.sort_order`。
- `PostEditResp`：`postId`、`title`、`content`、`visibility`、`tagNames`、`assetIds`（按 `sort_order` 升序）、`media`（与 `assetIds` 同序的限时预签名素材明细，供编辑页回显缩略图与播放模式；公开详情走 `PostDetailResp.media`）。

### 语义约定

- **两步直传 + 先传后绑**：`createMediaUpload` 分配不可变对象 Key（`media/{assetId}/original.{jpg|png|mp4}` 及可选 `thumbnail.jpg` / `cover.jpg`）并将 `Content-Type` 与 `SHA-256` 签入 `PUT` 请求头；浏览器用独立 `XMLHttpRequest` 原样携带 `headers` 直传对象存储（不附带业务 `Bearer` 令牌）；`completeMediaUpload` 在数据库事务外执行 `HEAD` 与 `Range: bytes=0-31` 魔数核验后置 `uploaded_at = now()`。发布/编辑时在同一事务内 `UPDATE ... SET post_id, sort_order WHERE uploader_id = ? AND post_id IS NULL AND uploaded_at IS NOT NULL`，影响行数不为 1 即整体回滚。
- **形态由素材推导**：`assetIds` 为空 → `TEXT`；全图片且 1~9 张 → `IMAGE`；恰好 1 个视频 → `VIDEO`；图文混排或数量越界直接拒绝，不接受客户端声明作品类型。
- **编辑整体替换**：先解绑旧素材（退回 `UNBOUND`）再绑定新集合，换图、换序、图↔视频互转走同一条路径；任一步失败由事务回滚，不会留下半绑定状态。编辑不改 `audit_status`。
- **删除是终态逻辑删除**：置 `status='DELETED'` 并同步调用 `MediaAssetBinder.unbindAll` 解绑关联素材（交由孤儿素材清理任务回收对象存储），`visibility` 保持原值；重复删除幂等返回成功，「我的作品」（`GET /api/v1/posts/mine`）与公开读接口均不再返回已删除作品，按 ID 访问统一按 `30001` 隐藏。
- **不存在与无权同响应**：非作者、作品不存在、已删除作品一律 `404` / `30001`，不借响应差异探测作品存在性。
- **上传限制与派生降级**：业务上限（50MB、9 图、60s）经 `GET /api/v1/public/config/media` 下发前端预检，服务端以同一份 `landfall.storage.*` / `landfall.media.*` 配置复核；浏览器 Canvas 生成 `640px` 白底 JPEG 缩略图或视频首帧封面失败时不阻断原文件直传（`derivedUploaded=false` 时服务端清空派生 Key，读方回退 `rawUrl` 或无封面占位）；视频默认以 `play_mode=RANGE`、`transcode_status=FALLBACK_READY` 落库，浏览器直接向对象存储预签名 `GET` 地址发起 HTTP `Range` 请求获取 `206` 分段响应。

### 错误码

| 码 | HTTP | 语义 |
| :--- | :--- | :--- |
| `30101` | 400 | 上传的文件为空 |
| `30102` | 400 | 文件体积或图片像素超出限制 |
| `30103` | 400 | 不支持的文件扩展名或 MIME 类型不匹配 |
| `30104` | 400 | 文件内容与扩展名不符（前 32 字节魔数校验失败） |
| `30105` | 404 | 媒体素材不存在 |
| `30106` | 403 | 素材不属于当前用户 |
| `30107` | 400 | 素材已绑定其他作品 |
| `30108` | 400 | 图片数量必须 1~9 / 视频必须恰好 1 |
| `30109` | 400 | 媒体类型与作品形态不符（图文混排等） |
| `30112` | 400 | 媒体文件尚未完成对象存储直传确认 |
| `30113` | 400 | 对象存储文件实际大小或 MIME 与上传声明不符 |
| `30201` | 400 | 标签超过 10 个 |
| `30202` | 400 | 单个标签超过 50 字 |
| `30203` | 404 | 标签不存在 |

> 已退役码：`30110`（旧后端流 Range 不可满足）、`30111`（旧后端派生文件流未命中）、`30204`（旧后台标签改名重名冲突，后台标签改名入口已移除），按退役码禁复用铁律永久保留号位不作他用。管理后台的作品下架/恢复/软删、评论下架/恢复与标签删除分别由 `PostModerationService`、`CommentModerationService`、`TagModerationService` 公开门面提供，HTTP 路由归 `module.admin`（包 6）；`PRIVATE` 私密作品不进入后台列表、统计或治理操作视野（统一返 `404` / `30001`），且 `takedown` / `restore` 的 SQL 不改写 `visibility` 字段。
