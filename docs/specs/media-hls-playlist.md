# HLS 播放列表接口与详情下发约定（包 2 · 视频转码）

> 重构后 `docs/standards/api-contract.md` 已并入 `AGENTS.md` 的「代码即事实」原则；本文件承载**无法用 `openapi.json` 表达**的两个流式端点约定（m3u8 文本与内部转码接口），与 `ARCHITECTURE.md` 的不变量第 6 条互为引用。

## 一、详情里的 `hlsUrl`

`GET /api/v1/public/posts/{postId}` → `data.media[].hlsUrl` 的取值规则：

| 条件 | `hlsUrl` |
| :--- | :--- |
| 关联作品处于 `PUBLISHED` 且 `media_type = 'VIDEO'`、`play_mode = 'HLS'`、`transcode_status = 'READY'`、`hls_key` 与 `metadata.playlist` 非空 | `/api/v1/public/media/{assetId}/index.m3u8?exp={epoch秒}&sig={64位小写hex}` |
| 其余情况（`RANGE` 回退、未转码完成、作品 `TAKEDOWN` / `DELETED`、图片） | `null` |

- 地址为**相对路径**，由前端（或 hls.js）直接消费；`exp` 由 `landfall.media.transcode.playlist-ttl-minutes`（默认 10 分钟）决定。
- 签名 = `HMAC-SHA256(key = MEDIA_PLAYLIST_SECRET 或启动期 256-bit SecureRandom 内存密钥, message = "{assetId}|{exp}")`，与 `MEDIA_WORKER_TOKEN` 完全解耦，密钥不下发、不进前端产物。
- **可见性由详情接口与播放列表端点双层把关**：详情聚合先过 `PostAccessPolicy`；播放列表端点额外要求 `media_assets.post_id IS NOT NULL` 且关联作品仍处于 `PUBLISHED`，作品下架或软删后旧签名在 TTL 内即刻返回 `404 / 30115`。

## 二、`GET /api/v1/public/media/{assetId}/index.m3u8`

| 项 | 约定 |
| :--- | :--- |
| 鉴权 | **不校验登录态**（原生 `<video>` 与 hls.js 无法附加请求头），凭 `exp + sig` 防伪造 |
| 查询参数 | `exp`（epoch 秒，必填）、`sig`（64 位小写十六进制 HMAC，必填） |
| 成功 | `200`，`Content-Type: application/vnd.apple.mpegurl; charset=UTF-8`，`Cache-Control: max-age=max(0, min(exp - now, readUrlTtl - 5s)), private` |
| 响应体 | 经 `HlsPlaylistParser` 逐行白名单校验后的 m3u8 文本；仅精确 URI 行 `stream.ts` 被改写为当前世代 `media/{assetId}/attempts/{attempt}/stream.ts` 对象的限时预签名 GET 地址 |
| 签名非法 / 篡改 / 过期 / 缺参 | `404` + `30116`（与素材不存在同响应，防枚举） |
| 未绑定作品、作品已下架/软删、素材非 HLS、`hls_key` 为空、`playlist` 缺失 | `404` + `30115` |
| 契约可见性 | `@Hidden`：响应体是文本而非 `ApiResponse` 信封，不参与 `openapi.json` 生成；语义以本文件为准 |

## 三、内部长轮询与世代围栏（`/api/v1/internal/media/jobs/**`）

- 前端 Nginx 显式拦截 `/api/v1/internal/` 返回 `404`，后端仅凭 `X-Worker-Token` 放行。
- `POST /api/v1/internal/media/jobs/claim?waitSeconds=15`（钳位 `0..15`）：无任务时挂起 `DeferredResult(waitSeconds * 1000L, 204)` 释放线程与数据库连接；新视频 `completeUpload` 落库后内存瞬时唤醒（`<10ms`），停机 `@PreDestroy` 立即以 `204` 排空。
- 每次领单递增 `transcode_attempt` 并设置 `transcode_lease_until`（默认 2 分钟），worker 处理期间每 20 秒调 `POST /api/v1/internal/media/jobs/{assetId}/renew?attempt={n}` 心跳续租；切片键按 `media/{assetId}/attempts/{attempt}/stream.ts` 世代隔离；`renew`、`upload-target`（续租并绑定输出摘要）、`complete`（相同已完成 `attempt` 幂等成功）、`fail` 均校验当前世代，旧 Worker 迟到回报统一返回 `404 / 30114`。

## 四、错误码

| 码 | HTTP | 语义 | 抛出点 |
| :--- | :--- | :--- | :--- |
| `30114` | 404 | 转码任务不存在、不在处理中或 `attempt` 世代已过期 | `renew` / `upload-target` / `complete` / `fail` |
| `30115` | 404 | 播放列表尚未就绪或关联作品已不可播放 | `index.m3u8` |
| `30116` | 404 | 播放列表签名无效或已过期 | `index.m3u8` |
| `30117` | 400 | m3u8 文本超过 64KB 上限 | `complete` |
| `30118` | 403 | worker 凭据无效或服务端未配置密钥 | `/internal/media/jobs/**` |

## 五、验证落点

- `MediaPlaylistSignerTest`（7）：签发与验签、篡改签名、换素材、过期与畸形输入、独立密钥、留空随机密钥、URI 改写。
- `MediaPlaylistControllerTest`（6）：`200` 改写响应、`Cache-Control` 钳位、`30116`（篡改 / 缺参）、`30115`、`@Hidden` 契约可见性。
- `HlsPlaylistParserTest`（5）：多字节 Range 单文件播放列表、禁用标签与 `URI=` 参数、缺 `#EXTM3U` / `ENDLIST` / 切片引用、64KB 上限 `30117`。
- `MediaPlaylistIT`（6）：真实 PG + MinIO 的详情下发与切片真取、篡改 / 过期签名、未就绪 `30115`、未授权观众不下发、下架与软删后签名即刻失效、Range 视频不下发 `hlsUrl`。
