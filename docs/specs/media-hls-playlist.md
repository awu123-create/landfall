# HLS 播放列表接口与详情下发约定（包 2 · 视频转码）

> 重构后 `docs/standards/api-contract.md` 已并入 `AGENTS.md` 的「代码即事实」原则；本文件承载**无法用 `openapi.json` 表达**的两个流式端点约定（m3u8 文本与内部转码接口），与 `ARCHITECTURE.md` 的不变量第 6 条互为引用。

## 一、详情里的 `hlsUrl`

`GET /api/v1/public/posts/{postId}` → `data.media[].hlsUrl` 的取值规则：

| 条件 | `hlsUrl` |
| :--- | :--- |
| `media_type = 'VIDEO'` 且 `play_mode = 'HLS'` 且 `metadata.playlist` 非空 | `/api/v1/public/media/{assetId}/index.m3u8?exp={epoch秒}&sig={64位小写hex}` |
| 其余情况（`RANGE` 回退、未转码完成、图片） | `null` |

- 地址为**相对路径**，由前端（或 hls.js）直接消费；`exp` 由 `landfall.media.transcode.playlist-ttl-minutes`（默认 10 分钟）决定。
- 签名 = `HMAC-SHA256(key = worker 共享密钥, message = "{assetId}|{exp}")`，密钥不下发、不进前端产物。
- **可见性由详情接口把关**：详情聚合先过 `PostAccessPolicy`；游客/非互关/下架/已删除/私密作品不会拿到 `hlsUrl`（作品不存在与无权查看统一 `404 / 30001`）。未转码完成的视频 `hlsUrl` 恒为 `null`，前端据此回退原生 Range 播放。

## 二、`GET /api/v1/public/media/{assetId}/index.m3u8`

| 项 | 约定 |
| :--- | :--- |
| 鉴权 | **不校验登录态**（原生 `<video>` 与 hls.js 无法附加请求头），凭 `exp + sig` 防伪造 |
| 查询参数 | `exp`（epoch 秒，必填）、`sig`（64 位小写十六进制 HMAC，必填） |
| 成功 | `200`，`Content-Type: application/vnd.apple.mpegurl; charset=UTF-8`，`Cache-Control: max-age={剩余 TTL}, private` |
| 响应体 | m3u8 文本；其中 `stream.ts` URI 已被改写为 `stream.ts` 对象的限时预签名 GET 地址，其余行原样保留 |
| 签名非法 / 篡改 / 过期 / 缺参 | `404` + `30116`（与素材不存在同响应，防枚举） |
| 素材非 HLS、`hls_key` 为空、`playlist` 缺失 | `404` + `30115` |
| 契约可见性 | `@Hidden`：响应体是文本而非 `ApiResponse` 信封，不参与 `openapi.json` 生成；语义以本文件为准 |

## 三、错误码

| 码 | HTTP | 语义 | 抛出点 |
| :--- | :--- | :--- | :--- |
| `30114` | 404 | 转码任务不存在或不在处理中（重复/迟到回报） | `complete` / `fail` |
| `30115` | 404 | 播放列表尚未就绪（未转码完成 / 非 HLS / 缺 playlist） | `index.m3u8` |
| `30116` | 404 | 播放列表签名无效或已过期 | `index.m3u8` |
| `30117` | 400 | m3u8 文本超过 64KB 上限 | `complete` |
| `30118` | 403 | worker 凭据无效或服务端未配置密钥 | `/internal/media/jobs/**` |

## 四、验证落点

- `MediaPlaylistSignerTest`（6）：签发/验签、篡改、换素材、过期、禁用、URI 改写。
- `MediaPlaylistControllerTest`（5）：200 改写响应、`30116`、`30115`、`@Hidden`。
- `MediaPlaylistIT`（6）：真实 PG + MinIO 的详情下发、切片真取、篡改/过期/缺参、未就绪、`PRIVATE`/`TAKEDOWN`/`DELETED` 不下发。