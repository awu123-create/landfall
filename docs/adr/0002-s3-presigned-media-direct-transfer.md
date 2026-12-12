# 0002. 媒体对象存储预签名直传直读架构

- **状态**：Accepted（已采纳，2026-12-12 随 #115 合入 `dev`）
- **日期**：2026-12-12
- **关联**：Issue #115
- **影响工作包**：包 1（`storage` 纯净端口与基础设施）、包 2（`module.media` 两步直传与 `V010` 迁移）、包 3（`module.post` 封面/媒体门面解耦）

## 背景

此前媒体链路采用控制面中转模式：前端通过 `POST /api/v1/media/upload` 将 `multipart/form-data` 二进制流打入 Spring Boot 进程，由后端同步运行 `ImageIO` 生成 JPEG 缩略图、通过 `LocalDiskStorageAdapter` 写入应用本地磁盘目录，并暴露 `/api/v1/public/media/{assetId}/{raw|thumb|cover}` 代理读取与 HTTP `206` Range 分片。

这种做法存在三项硬伤：
1. **控制面与数据面混杂**：最大 50MB 的图片与视频上传、下载流量全部穿过业务 API 进程，且图片解码与缩略图编码抢占业务 CPU 与堆内存；
2. **有状态磁盘阻碍横向扩展**：媒体落在单机文件目录，多实例部署无法共享；
3. **存储端口泄漏 Web 与本地文件类型**：`StorageAdapter` 直接暴露 Spring `MultipartFile`，`StorageProperties` 绑定 `java.nio.file.Path`，`module.post` 还在 SQL 中跨模块直查 `media_assets` 表。

接口与错误码的字段级规范登记在 [docs/standards/api-contract.md](../standards/api-contract.md)，本 ADR 只记录架构取舍。

## 决策

### D1. 纯净 `StorageAdapter` 端口与双端地址分离

`com.landfall.storage.StorageAdapter` 收窄为 5 个无 Web/本地路径耦合的操作（`presignPut`、`presignGet`、`inspect`、`readHeader`、`delete`），由 `ModuleArchitectureTest` 机械拦截 `storage` 包对业务模块、`org.springframework.web`、`jakarta.servlet`、`java.nio.file` 与 `java.io.File` 的依赖。

生产与集成测试统一使用基于 AWS SDK for Java v2 的 `S3StorageAdapter`（兼容 MinIO、AWS S3 及各类 S3 协议对象存储）；免容器单测使用测试树内的内存 `FakeStorageAdapter`，二者共享同一套 `StorageAdapterContract` 契约测试。

`S3Client` 使用服务端可达的 `endpoint` 执行 `HEAD`、`Range 0..31` 与 `DELETE`；`S3Presigner` 直接使用浏览器可达的 `publicEndpoint` 离线计算 SigV4 签名，绝不拿内网地址签发后再替换 `Host` 字符串（`Host` 参与签名计算，事后替换域名会导致 `403 SignatureDoesNotMatch`）。

### D2. 上传意向先行登记 + `SHA-256` 签名头锁死字节（无 `staging/ + CopyObject`）

直传拆为两步控制面调用与一步浏览器直传：
1. `POST /api/v1/media/uploads`：校验扩展名、MIME 与体积上限，服务端分配全新 UUIDv7 `assetId` 与不可变正式 Key（`media/{assetId}/original.{jpg|png|mp4}` 及可选 `thumbnail.jpg` / `cover.jpg`），先写入 `media_assets` 意向行（`post_id IS NULL`、`uploaded_at IS NULL`），再签发限时 `PUT` URL。
2. **客户端 `SHA-256` 绑定**：前端在申请授权前用 Web Crypto 计算文件 64 位小写十六进制 `SHA-256`，后端将其转为 Base64 `checksumSHA256` 连同 `Content-Type` 一并签入 `PUT` 请求头并原样下发（剔除浏览器禁止脚本设置的 `host` 头）。对象存储在接收字节流时直接核对摘要，篡改任意 1 字节或漏传签名头均被对象存储当场拒绝，省去服务端 `staging/ + CopyObject` 二次搬运即可封死签名有效期内的偷换覆盖。
3. `POST /api/v1/media/uploads/{assetId}/complete`：在数据库事务外调用 `inspect`（核对实际大小与 MIME）及 `readHeader`（仅拉取前 32 字节校验 JPEG/PNG/MP4 魔数与 PNG IHDR 像素上限），核验通过后更新 `uploaded_at = now()` 并返回限时预签名 `GET` 地址；超限或伪造魔数的违规对象连同意向行立即幂等清除。若客户端中途关闭页面未调 `complete`，既有孤儿定时清理任务按 `post_id IS NULL` 统一回收意向行与对象存储文件。

### D3. 客户端生成派生图与离线预签名直读

缩略图与视频首帧封面改由浏览器本地 `<canvas>` 生成（长边 `640px`、白底 JPEG `0.82`）随直传一并写入私有桶；生成或上传失败时自动降级，不阻断原文件完成。

删除 `/api/v1/public/media/**` 全部后端字节流路由。桶保持私有，作品列表与详情完成 `PostAccessPolicy` 可见性过滤后，经 `com.landfall.module.media.MediaAssetQuery` 公开门面在内存离线计算限时 `GET` 预签名 URL（零对象存储网络 N+1）；视频 `RANGE` 播放直接由浏览器向预签名 URL 发起 HTTP Range 请求并由对象存储返回 `206 Partial Content`。

### D4. `V010` 表结构正名与表所有权封锁

新增增量迁移 `backend/src/main/resources/db/migration/V010__media_object_storage.sql`，将 `raw_url / thumb_url / cover_url / hls_url` 重命名为 `object_key / thumbnail_key / cover_key / hls_key`，新增 `uploaded_at TIMESTAMPTZ` 与 `CHECK (post_id IS NULL OR uploaded_at IS NOT NULL)` 约束。`PostQueryService` 移除跨表 `LEFT JOIN LATERAL media_assets`，统一走 `MediaAssetQuery`，并在 `ModuleArchitectureTest.EXCLUSIVE_TABLE_OWNERS` 中锁定 `media_assets -> media`。

## 后果

- 后端 API 进程彻底实现媒体零字节过境与零图像编解码开销，无本地状态目录，可直接水平扩展。
- 预签名读取 URL 具备固定时效（默认 15 分钟），前端通过 TanStack Query 按需刷新作品数据获取新签名地址，不将签名 URL 持久化到长期存储。
- 宽高与视频时长由客户端探测作为展示元数据提交；服务端仅对文件真实体积、MIME 与前 32 字节魔数（含 PNG IHDR 像素上限）承担硬安全边界。
