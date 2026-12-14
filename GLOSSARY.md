# Landfall（见屿）领域词表

Landfall（见屿）作为单一限界上下文运作，用户端与管理后台共享同一套模块化单体后端、关系型数据模型、会话权限底座与内容治理状态机。

## Content & Media（内容与媒体）

- **Post（作品）**：创作者发布的单篇内容聚合根，形态由绑定素材自动推导为纯文本（`TEXT`）、多图图文（`IMAGE`，1~9 张）或单视频（`VIDEO`），禁止图文与视频混排。_Avoid_: `Note`, `Article`, `Topic`, `Moment`。
- **MediaAsset（媒体素材）**：经两步预签名直传进入对象存储的图片或视频实体。完成 `HEAD` 与首部魔数核验后处于未绑定态（`post_id IS NULL AND uploaded_at IS NOT NULL`），随作品发布/编辑绑定，读取时按需离线签发限时预签名 `GET` URL（播放模式 `IMAGE` / `RANGE` / `HLS`）。_Avoid_: `PostMedia`, `Attachment`, `UploadFile`。
- **Visibility（可见性）**：作者对 `Post` 设定的公开范围（`PUBLIC` 公开、`FRIENDS` 仅互关好友可见、`PRIVATE` 仅作者本人可见），与平台治理状态正交，下架与恢复不改写该字段。_Avoid_: `Scope`, `PrivacyLevel`。
- **PostStatus / CommentStatus（展示生命周期）**：`PostStatus` 取 `PUBLISHED` / `TAKEDOWN` / `DELETED`；`CommentStatus` 取 `NORMAL` / `SHADOW_HIDDEN` / `TAKEDOWN` / `DELETED`。`PRIVATE` 作品及其下属评论完全隔离于管理后台视野之外，不支持后台检索、复审或下架；作品与评论通过 6 态 `audit_status` 与 `audit_records` 串联 DFA、异步 AI 合规复查与人工复审，并与 `visibility` 正交。_Avoid_: `Banned`, `Blocked`, `Offline`。
- **Tag（标签）**：经去首尾空白、剥离前导 `#`、英文转小写及敏感词校验归一化后的作品主题词，后台仅支持按非私密有效作品口径检索与删除，不支持后台改名。_Avoid_: `Label`, `Category`, `Hashtag`。

## Governance & Moderation（内容治理与敏感词）

- **ShadowHidden（影子隐藏）**：评论命中一般级（`NORMAL`）敏感词后进入的阿瓦隆展示态（`CommentStatus.SHADOW_HIDDEN`）——提交接口正常返回成功，查询时仅评论作者本人与管理员可见，不计入作品公开 `commentCount`。_Avoid_: `Folded`, `Muted`, `GhostDeleted`。
- **SensitiveWord（敏感词）**：后台维护并经 Redis 版本号（`landfall:moderation:words:version`）同步热更新的 DFA 前缀树词条，分为高危硬拦截（`HIGH`，返回 `30004`）与一般敏感词（`NORMAL`）。_Avoid_: `BadWord`, `StopWord`。

## Interaction & Social（互动与社交）

- **Comment（评论）**：挂接在 `Post` 下的两级平铺回复。一级评论 `rootId` 与 `parentId` 均为 `null`；子回复统一归属对应一级评论的 `rootId`，并通过 `parentId` 与 `replyToUserId` 标识回复对象。_Avoid_: 独立 `Reply` 表或哨兵值 `0`。
- **Collect（收藏）**：登录用户将可见 `Post` 加入个人收藏列表的幂等行为；当作品后续变为不可见时保留收藏槽位并以 `available = false` 脱敏占位。_Avoid_: `Bookmark`, `Favorite`, `Star`。
- **Rating（评分）**：登录用户对他人可见 `Post` 提交的 1~5 星整数打分（单用户单作品唯一，可改分，禁止作者自评 `40001`）；公开 `TOP_RATED` 榜单要求 `ratingCount >= 3`。_Avoid_: `Score`（保留给推荐综合得分）, `Vote`。
- **Follow & MutualFollow（单向关注与互关好友）**：用户间的单向关注记录（`followerId -> followeeId`）；双方同时存在单向记录时实时构成 `MutualFollow`，作为解锁 `FRIENDS` 作品的唯一依据，库表不存 `is_mutual` 冗余列。_Avoid_: `Subscribe`, 独立 `Friendship` 表。
- **ActivityLog（活跃行为日志）**：记录登录、发帖与互动事件的行为流水（`user_activity_logs`），支撑后台 DAU 聚合与个性化推荐近期标签偏好计算。_Avoid_: `AuditLog`, `AccessLog`。

## Identity & Access（身份与权限）

- **OpaqueToken（不透明会话令牌）**：登录后签发的随机会话凭据，经 `Authorization: Bearer <token>` 传递并由 Redis 维护会话与在线令牌集合，支持封禁、改密、重置密码与软删后即时踢下线。_Avoid_: 无状态 `JwtToken`。
- **PermissionCode（权限点编码）**：5 表树形 RBAC 模型中的细粒度后台权限标识（`admin:access` 后台准入及 `admin:{user,role,post,comment,tag,word}:manage`、`admin:audit:review`、`admin:stat:view`），配合 `sys_user.rbac_version` 单调版本号消除撤权并发回填窗口。
- **AccessPolicy（数据访问策略）**：集中判定当前访问者对目标资源读写资格的领域组件（`PostAccessPolicy`、`CommentAccessPolicy`），统一收口作者本人、互关好友、下架态与后台隐私隔离规则。

## AI & Compliance Audit（AI 创作辅助与合规复审）

- **AuditStatus（6 态审核生命周期）**：`posts.audit_status` 与 `comments.audit_status` 共用的审核状态枚举：`PENDING_AI`（待异步 AI 复查）、`AI_PASSED`（AI 初审通过）、`MANUAL_REVIEW`（转人工复审，含灰色敏感词影子隐藏或 AI 存疑/降级兜底）、`AI_REJECTED`（AI 拦截下架）、`MANUAL_PASSED`（人工复审通过）、`MANUAL_REJECTED`（人工复审驳回下架）。下架与恢复均不覆盖 `posts.visibility`。
- **AuditRecord（审核留痕）**：`audit_records` 持久化每次 DFA、AI 合规、人工复审（`admin:audit:review`）或系统超时补偿的状态流转轨迹与理由，同样对 `PRIVATE` 作品及其评论实施后台隔离。
- **DualQuotaIsolation（AI 双配额隔离）**：Redis 按自然日分别统计用户交互配额（`landfall:ai:quota:user:{yyyyMMdd}:{userId}`，触发 `429 / 60001`）与系统异步审校配额（`landfall:ai:quota:system:{yyyyMMdd}`），防止发帖/评论高峰挤占个人 AI 创作与总结额度；AI 服务未配置或不可用时用户端返回 `503 / 60002` 并降级放行人工复审队列。
