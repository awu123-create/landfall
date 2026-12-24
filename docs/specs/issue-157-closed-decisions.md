# Issue #157 Closed Decisions

已定稿，后续实现与审查不翻旧账。来源：architect（Kimi K3.1 Pro，只读双盲）与主控独立草案对照，用户拍板。

## 范围与工单

- 按 #157 正文全量实现（6 个工作包），其中「搜索页已选标签 + 编辑器标签切分/超限」与子单 #161 内容一致，由同一 PR 承接并写 `Closes #161`。
- 提交粒度 3 个 PR（按变更意图）：
  1. **状态恢复**：播放器重签与竞态 + AI 迟到响应隔离 + 管理端评论草稿同步；
  2. **交互与校验**：搜索已选标签 + 编辑器标签 + 评论互动 + 演示模式 `replyCount`；
  3. **种子幂等**：`scripts/seed.py` 逐实体对账恢复。
- PR1 与 PR2 都改 `views/PostDetailView.vue`，串行合入（PR1 先）。
- 无后端改动、无 OpenAPI 改动、无 `ErrorCode` 改动、无 DB 迁移；`make check-contract` 保持零漂移。

## 播放器（`VideoPlayer.vue` / `MediaGallery.vue` / `PostDetailView.vue`）

- `reload` 事件改为**可等待回调**（父层返回是否取得有效详情）；`MediaGallery` 只透传；刷新失败停在错误态，**不回放旧链接**。
- 重签额度收敛为单一状态（当前 asset 是否已用自动恢复）。重置时机只有三处：换 `assetId`、`<video>` 触发 `playing` 或 `loadeddata`、用户手动点击重载。**不得**因 `hlsUrl` / `rawUrl` 变化而重置。
- 自动恢复（hls.js 首次致命错误与 Safari 原生 HLS 首次 `error` 共用同一入口）：记录续播位置 → 销毁当前 hls 实例以阻断旧事件 → 标记额度已用 → 等待父层刷新 → 刷新成功且 Vue 更新后才重挂（URL 已变由 watcher 负责，URL 未变才显式重挂）。第二次失败停在错误态，停止自动重拉。
- 手动重载必须先完成父层刷新再重挂，不得就地复用旧签名地址。
- 每次 attach 递增世代号；`await loader()` 返回后、错误回调与卸载路径都校验世代与卸载标记，过期实例立即 `destroy()`，不 attach、不写 `hlsInstance`。
- 不调整 hls.js 重试配置，不新增媒体状态机或恢复服务。

## 标签（#161）

- 搜索页新增独立「已选标签」胶囊区，数据源是 URL 中全部 `tagIds`，不依赖 `/api/v1/public/tags`；每颗可单独移除，并提供一键清空筛选。
- `tagNames` 只作显示提示，在 `SearchView` 内解析（**冻结** `features/feed/search-criteria.ts`，它直接映射 REST 查询参数）；缺失或与 `tagIds` 数量不匹配时回退短 UUID；`tagNames` 永不进入请求或筛选判断。
- 不新增「按标签 ID 查名称」的公开接口（会扩大契约并可能反推私密作品标签）。
- 编辑器标签只按中英文逗号与换行切分，保留标签内部空格；去重大小写不敏感（保留首次出现的写法）；删除 `.slice(0, 10)` 与 `mergeAdoptedTags` 的静默上限。
- 标签错误改为由 `parsedTags` 派生的 computed（去掉 `fieldErrors.tags` 重复状态）：超过 10 个或单标签超 50 字时常显错误并禁用提交按钮；提交函数保留同一校验作最后防线。

## 评论互动

- 二级回复复用现有点赞与举报入口（后端已支持，`CommentEngagementService` 校验根评论）。
- 举报表单移出根评论循环，面板级单份；预设原因按 Issue 原文 4 项：`垃圾广告` / `不友善言论` / `违法违规` / `其他说明`，选「其他说明」才展开自由文本，200 字上限不变。
- 举报结果移出表单，用带类型的 `reportMessage` 表达成功或失败（删除 `startsWith("已收到")` 字符串判断）；提交成功后表单收起，面板级提示保留。
- 举报与删除按钮在「有 token 且 `/auth/me` 未成功返回」时隐藏；无 token 的游客保持现状（显示举报、点击拉登录框）。
- 同时监听 `postId` 与 token，递增上下文世代并清理评论草稿、回复目标、展开状态、举报草稿与反馈。
- 创建、删除、点赞、举报都捕获开始时的世代，迟到响应不得修改新上下文。
- `features/interaction/queries.ts` 的缓存失效改为 `onMutate` 捕获请求开始时的 `postId`，不再在完成时读最新 props。
- 不改后端评论逻辑、不改评论锁序。

## AI 与演示模式

- `AiSummaryCard` / `AiPublishHelper` 捕获请求开始时的 `(postId, token, 世代)`；成功、失败与 finally 都先核对上下文，迟到结果一律丢弃；切帖/切号立即清空并让在途请求失效。
- `usePostSummaryMutation` 以 mutation 变量传入 `postId`，不再在 `mutationFn` 内读响应式值。
- `VITE_USE_MOCK_FEED=true` 时两个 AI mutation 返回本地确定性演示数据（新增 `mock-ai-assist.ts`，不打网络、不落库）。
- 保留 Vue Query mutation，不引入 AbortController、不新增通用异步框架。
- 演示模式评论：`mockCreateComment` 递增父评论 `replyCount`、`mockComments` 按现有回复计算 `replyCount` 与最多 2 条 `replies` 预览、`mockDeleteComment` 递减父级。

## 管理端评论筛选

- `changeStatus` / `changeReportedOnly` 触发即时查询前，把 `keywordDraft` / `postIdDraft` 恢复为当前生效的 `filters` 值（丢弃未提交草稿）；`applySearch` / `resetFilters` 行为不变。
- architect 判断「基线已满足、只补测试」经核实不成立（watch 只在 URL 的 keyword/postId 变化时同步草稿）。

## 幂等种子（`scripts/seed.py`）

- 删除「检测到 `seed_yufeng` 即整脚本退出」的全局哨兵，改为逐实体 ensure/reconcile，并输出「新建 / 复用」计数。
- 账号：按 username 查管理端用户列表精确匹配；缺失才注册，已有账号用固定种子密码登录；登录失败直接报错，不自动重置密码；资料与审核员角色按目标状态补齐。
- 敏感词：按词条对账，缺失 POST；级别、分类或启用状态漂移用已有 PUT 更新。
- 作品：逐作者读 `/api/v1/posts/mine`（含私密与已下架、排除已删除）按「作者 + 固定标题」定位；缺失才上传素材并创建，命中则复用 `postId` 且跳过媒体上传；重复标题直接报错，不自动删除。
- 评论：按帖读 `/api/v1/admin/comments?postId=`（覆盖 NORMAL / SHADOW_HIDDEN / TAKEDOWN / DELETED），按「作品 + 作者 + 正文 + `rootId`」定位；先确保根评论再确保回复；`DELETED` 不视为可用实体，保留历史行并按规格重建。
- 互动与治理：关注、赞、藏、评分、评论赞与举报直接幂等重放；下架样本仅在状态不符时调用。
- 回拨时间沿用现有固定活动日志 ID 与相对时间，`post_ids` 用查到的映射。
- 不新增本地 manifest、固定 UUID、种子表或测试专用停止开关；不改 `tests/smoke/smoke.py`；不改 `POST_SPECS` 的标题、正文与互动计划。

## 文件边界

- PR1 允许：`features/media/VideoPlayer.vue`、`features/media/MediaGallery.vue`、`views/PostDetailView.vue`、`features/ai-assist/{AiSummaryCard.vue,AiPublishHelper.vue,queries.ts,mock-ai-assist.ts}`、对应 `__tests__`、`web-admin/src/features/comments/CommentsPanel.vue` 及其测试。
- PR2 允许：`views/SearchView.vue`、`views/PostDetailView.vue`、`features/post-editor/PostEditorForm.vue`、`features/ai-assist/{ai-helpers.ts,index.ts}`、`features/interaction/{CommentPanel.vue,queries.ts,mock-interaction.ts}`、对应 `__tests__`（含新增 `post-editor/__tests__/post-editor-form.spec.ts`）。
- PR3 允许：`scripts/seed.py`。
- 共同冻结：`frontend/packages/shared/openapi.json`、`frontend/packages/shared/src/api/generated/**`、`frontend/packages/shared/src/mocks/generated/**`、`backend/**`（含 `ErrorCode.java`、`ModuleArchitectureTest.java`、`db/migration/V*.sql`）、`tests/smoke/smoke.py`、`features/feed/search-criteria.ts`、`features/media/models.ts`。

## 验证

- 组件与路由测试：持续 404 只自动重签 1 次、手动重载先刷新再挂载、await 期间卸载不泄漏、原生分支单次重签与续播；非热门与无名称外链均有可移除胶囊、清空后 URL 正确；`Spring Boot, Vue 3` 提交两个标签、大小写重复只提交一个、第 11 个标签报错且不发创建请求；二级回复点赞与举报、外置提示、切帖切号重置；AI 迟到响应丢弃；管理端切筛选清草稿。
- 门禁：`make check`、`make backend-it`、`make verify`。
- 连续种子：`make up && make seed && make seed && make smoke`，再用 `posts`/`sys_user` 关联 SQL 断言无重复标题（预期 0 行）；中断恢复在账号、媒体发帖、评论三阶段各人工中断后重跑。
- 人工实机：代理让 `.m3u8` 持续 404（Chromium 与 Safari/iOS 各一次）；私密作品非热门标签进搜索页；二级回复举报后提示仍在；管理端后退/前进切换筛选。

## 审查与返修（reviewer 单轮只读终审）

- 结论：2 项 P1，均在 `VideoPlayer.vue`；其余包无阻塞。两项已由主控直改修复，并各补一条回归用例。
- **P1-1**：`recoverMedia` 的「播放源已变化」分支不得再写 `playerError`。watcher 的 `attachHls` 已统一清错，再写会抹掉它刚写入的错误态与「重新加载媒体」按钮，页面只剩黑屏 `<video>`。
- **P1-2**：watch 依赖改为**标量键** `` `${assetId}\u0000${usesNativeSource}\u0000${sourceUrl}` ``。数组 getter 每次求值都是新对象，`props.media` 一换对象就误触发重挂；且 HLS 期间 `rawUrl` 变化与播放无关。`recoverMedia` 同步快照 `previousUsesNativeSource`，播放源或模式变化即早退，避免与 watcher 双挂。
- 红灯复现（pre-fix）：`Unable to find an accessible element with the role "alert"` 与 `expected […] to have a length of 2 but got 3`；修复后播放器 13/13 绿，`pnpm verify` exit=0（web-user 176 用例）。
- 同一陷阱的相反表现：管理端 `CommentsPanel` 的数组 getter watch 会在**任何**路由查询变化时同步草稿，因此该验收项基线已满足；`UsersPanel` / `PostsPanel` / `SensitiveWordsPanel` 用标量 getter，切状态时草稿不会被清，属白名单外真问题。
- 拦截的 P2/P3（不返修）：搜索页在热门标签未返回时会把短 UUID 写进 `tagNames`（仅影响展示文案）；手改非法 URL 且数量巧合相等时可能错配显示名；`interaction/queries.ts` 的 `context` 防御式写法（已核实 SPA 未启用 hydrate/resumePausedMutations，`onMutate` 同步返回对象不会抛错）；同帖举报在途期间切换目标共用 `reportPending`；编辑器测试样本未覆盖 `\n`。

## 管理端筛选草稿（范围扩大）

- `CommentsPanel`（评论管理）：基线已满足（watch 的数组 getter 在任何路由查询变化时都会同步草稿），**不改生产代码**，只保留回归用例。
- `UsersPanel` / `PostsPanel` / `SensitiveWordsPanel`：watch 用标量 getter，切状态/形态/级别/启用状态时草稿不会被清，属真问题，本 Issue 一并修复：各加 `discardKeywordDraft()`，在即时筛选入口先恢复为当前生效的 `filters.keyword`。
- 红灯复现（生产代码回退）：3 个面板均 `expected '未提交关键词' to be '已生效'`；修复后 `web-admin` 13 文件 80 用例全绿。

## 验证（已实跑）

- `make check` exit=0；`make backend-it` exit=0（220 tests，BUILD SUCCESS）；`make verify` exit=0（76/76 PASS，含 `--require-hls`）。
- 连续两次 `make seed`：第二次 `新建 0 / 复用 5`、`新建 0 篇 / 复用 21 篇`、上传 0、评论 `新建 0 / 复用 7`；重复标题 0 行、重复评论 0 行。
- 中断恢复：软删 1 篇作品 + 1 条根评论后重跑 → `新建 1 篇 / 复用 20 篇`（上传 1）、`新建 3 条 / 复用 4 条`；重复标题仍 0 行，可见评论 7 条（另有 2 条挂在已删根评论下的历史回复，按「保留历史行并按规格重建」约定留存）。
- 遗留环境问题：主项目卷 `landfall_landfall_pg_data` 里的 V013 校验和是 2026-12-20 的旧版本，与已合入的 #154 迁移不一致，在主 checkout 跑 `make up` 会 Flyway 校验失败；本次验收改用独立项目名 `COMPOSE_PROJECT_NAME=issue157`（新卷，不动旧数据）。

## 与已合入 PR 的关系（以本分支实现为准）

- 本分支开工期间，dev 合入了两个同范围 PR：#164（`scripts/seed.py` 逐实体幂等）与 #166（`CommentPanel.vue`、`rating-comment.spec.ts`、`mock-interaction.ts`）。本 PR 在这 4 个文件上**以本分支实现覆盖**它们：
  - 评论：#166 的 `viewerReady = viewerId !== null` 会让**游客看不到举报按钮**（基线是显示、点击拉登录框）；且无世代隔离、未改 `interaction/queries.ts`（切帖后旧请求仍失效新帖缓存）。本实现保留 `isViewerResolved = !token || me.isSuccess`、世代 + `Symbol` 令牌隔离与 `onMutate` 捕获。
  - 种子：#164 不处理 `DELETED` 评论、无重复标题冲突报错、敏感词只补缺不纠偏；本实现按「作品 + 作者 + 正文 + `rootId`」对账，`DELETED` 视为不可用并按规格重建，重复标题直接报错。
  - `mock-interaction.ts`：保留 #166 对 `mockToggleCommentLike` 的嵌套 `replies` 查找修复。
- #167 仍为 open，范围与本 PR 重叠（播放器、AI、标签、搜索页、评论筛选草稿）；本 PR 不依赖它，合入后应以其为待决项处理。

## 明确不做

- 不新增 HLS 重试策略层、不做公开标签 ID 解析接口、不引入通用异步状态库、不新增种子状态文件、不改后端评论逻辑、不做历史数据去重或硬删除。
- `ActionBar` / `RatingBox` 同样存在完成时读响应式 `postId` 的相邻模式，本 Issue 不顺手扩大白名单，另立 Issue 登记。
