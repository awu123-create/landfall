# Landfall media-worker（视频转码，包 2）

按需启动的独立容器：从后端内部接口领单 → 容器内 FFmpeg 切单文件 HLS → 直传切片到 MinIO → 回报结果。

## 本地使用

```bash
# 1) .env 里配置与后端一致的共享密钥（留空则 worker 拒绝启动、后端拒绝领单）
MEDIA_WORKER_TOKEN=dev-worker-token

# 2) 启动（worker 在 profiles: ["worker"] 下，默认 make up 不会拉起）
docker compose --profile worker up -d --build media-worker
docker compose --profile worker logs -f media-worker

# 3) 停止
docker compose --profile worker stop media-worker
```

## 契约

| 接口 | 用途 |
| :--- | :--- |
| `POST /api/v1/internal/media/jobs/claim` | 领单；204 = 无任务，200 = 任务（源片预签名地址 + `streamKey`） |
| `POST /api/v1/internal/media/jobs/{assetId}/upload-target` | 凭 `stream.ts` 的 SHA-256 换预签名 PUT（不随领单下发，保住摘要绑定） |
| `POST /api/v1/internal/media/jobs/{assetId}/complete` | 回报 m3u8 文本、切片大小/摘要、时长与宽高 |
| `POST /api/v1/internal/media/jobs/{assetId}/fail` | 回报失败原因；是否回退或判死由后端按 attempts 决定 |

所有请求都带 `X-Worker-Token`，与后端 `MEDIA_WORKER_TOKEN` 一致；worker 不持有数据库、Redis 或对象存储凭据。
后端在容器网络内签发地址时使用内网端点（`presignGetInternal` / `presignPutInternal`），因此源片与切片地址在容器里可直接访问。

## 失败语义

- 单任务最多尝试 **2 次**（首跑 + 1 次重试），都失败才回报 `fail`；
- 重试会重新下载、重新转码并重新换取上传凭证，重复 PUT 同一 Key 是幂等覆盖；
- **worker 从不修改 `play_mode`**：失败后是否回退 `RANGE`、何时判 `FAILED`，由后端状态机决定。

## 环境变量

| 变量 | 默认 | 说明 |
| :--- | :--- | :--- |
| `BACKEND_URL` | `http://backend:8080` | 容器网络内的后端地址 |
| `MEDIA_WORKER_TOKEN` | 空 | 与后端一致的共享密钥；空则拒绝启动 |
| `POLL_SECONDS` | `5` | 领单轮询间隔 |
| `HTTP_TIMEOUT_SECONDS` | `60` | 单次 HTTP 超时（下载/上传） |
| `FFMPEG_TIMEOUT_SECONDS` | `120` | 单次转码超时 |
| `HLS_SEGMENT_SECONDS` | `6` | 切片时长；60 秒视频约 10 段，单文件 byterange |
| `WORK_DIR` | `/tmp/media-worker` | 临时目录；每任务一个子目录，结束即清理 |