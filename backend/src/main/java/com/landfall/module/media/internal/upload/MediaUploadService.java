package com.landfall.module.media.internal.upload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.media.MediaLimits;
import com.landfall.module.media.internal.MediaProperties;
import com.landfall.module.media.internal.transcode.MediaTranscodeCoordinator;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 媒体对象存储两步直传（双表模型）：{@code createUpload} 仅写入 {@code media_upload_sessions} 意向会话，
 * {@code completeUpload} 在数据库事务外核验对象存储中的实际大小、MIME 与头部魔数，通过后在短事务内把会话置为
 * {@code COMMITTED} 并首次写入 {@code media_assets} 正式素材。
 *
 * <p>对象 Key 全部由服务端生成（客户端零控制权）；S3 I/O 始终发生在数据库事务之外，避免耗尽数据库连接。
 */
@Service
class MediaUploadService {

    /** 受支持媒体格式的单一代码真源：MIME、形态与头部魔数校验合并在同一枚举中。 */
    private enum MediaFormat {
        JPEG("image/jpeg", true, MediaUploadService::isJpeg),
        PNG("image/png", true, MediaUploadService::isPng),
        MP4("video/mp4", false, MediaUploadService::isMp4);

        private final String mimeType;
        private final boolean image;
        private final java.util.function.Predicate<byte[]> magicValidator;

        MediaFormat(String mimeType, boolean image, java.util.function.Predicate<byte[]> magicValidator) {
            this.mimeType = mimeType;
            this.image = image;
            this.magicValidator = magicValidator;
        }

        String mimeType() {
            return mimeType;
        }

        boolean isImage() {
            return image;
        }

        boolean matchesMagic(byte[] header) {
            return magicValidator.test(header);
        }

        static MediaFormat fromMime(String mimeType) {
            for (MediaFormat format : values()) {
                if (format.mimeType.equalsIgnoreCase(mimeType)) {
                    return format;
                }
            }
            return null;
        }
    }

    /** 扩展名 → 媒体格式（唯一扩展名清单；jpeg 与 jpg 同属 image/jpeg）。 */
    private static final Map<String, MediaFormat> EXTENSION_FORMAT = createExtensionFormat();

    private static final long MAX_DERIVED_BYTES = 5L * 1024 * 1024;
    /** 延续 Slice 1 的像素炸弹防护：PNG IHDR 宽高乘积上限。 */
    private static final long MAX_IMAGE_PIXELS = 80_000_000L;

    private static final String INSERT_SESSION_SQL =
            """
            INSERT INTO media_upload_sessions
                (id, uploader_id, target_asset_id, media_type, mime_type, declared_size_bytes, sha256,
                 object_key, derived_key, derived_size_bytes, derived_sha256, status, created_at)
            VALUES (?::uuid, ?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', now())
            """;

    private static final String SELECT_SESSION_SQL =
            """
            SELECT id, uploader_id, target_asset_id, media_type, mime_type, declared_size_bytes, sha256,
                   object_key, derived_key, derived_size_bytes, derived_sha256, status
              FROM media_upload_sessions
             WHERE id = ?::uuid
            """;

    private static final String COMMIT_SESSION_SQL =
            """
            UPDATE media_upload_sessions
               SET status = 'COMMITTED', committed_at = now()
             WHERE id = ?::uuid AND uploader_id = ?::uuid AND status = 'PENDING'
            """;

    private static final String DELETE_PENDING_SESSION_SQL =
            "DELETE FROM media_upload_sessions WHERE id = ?::uuid AND status = 'PENDING'";

    private static final String INSERT_ASSET_SQL =
            """
            INSERT INTO media_assets
                (id, uploader_id, media_type, object_key, thumbnail_key, cover_key,
                 play_mode, transcode_status, sort_order, metadata)
            VALUES (?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?, 0, ?::jsonb)
            """;

    private static final String SELECT_ASSET_SQL =
            """
            SELECT id, uploader_id, media_type, play_mode, object_key, thumbnail_key, cover_key, hls_key,
                   metadata::text AS metadata
              FROM media_assets
             WHERE id = ?::uuid
            """;

    private final MediaProperties mediaProperties;
    private final StorageAdapter storageAdapter;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final MediaTranscodeCoordinator mediaTranscodeCoordinator;

    MediaUploadService(
            MediaProperties mediaProperties,
            StorageAdapter storageAdapter,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            MediaTranscodeCoordinator mediaTranscodeCoordinator) {
        this.mediaProperties = mediaProperties;
        this.storageAdapter = storageAdapter;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.mediaTranscodeCoordinator = mediaTranscodeCoordinator;
    }

    CreateMediaUploadResp createUpload(UUID uploaderId, CreateMediaUploadReq req) {
        String extension = extensionOf(req.fileName());
        MediaFormat format = EXTENSION_FORMAT.get(extension);
        if (format == null) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION, "不支持的文件扩展名: " + extension);
        }
        String mimeType = format.mimeType();
        if (!mimeType.equalsIgnoreCase(baseContentType(req.contentType()))) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION, "MIME 类型与扩展名不符: " + req.contentType());
        }
        if (req.sizeBytes() > mediaProperties.maxFileSize().toBytes()) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        boolean isImage = format.isImage();

        if (req.derived() != null) {
            if (!MediaFormat.JPEG
                    .mimeType()
                    .equalsIgnoreCase(baseContentType(req.derived().contentType()))) {
                throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION, "派生文件必须是 JPEG 缩略图或封面");
            }
            if (req.derived().sizeBytes()
                    > Math.min(MAX_DERIVED_BYTES, mediaProperties.maxFileSize().toBytes())) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "派生文件超出大小限制");
            }
        }

        // 对象 Key 由服务端生成，客户端零控制权；jpeg 归一化为 jpg 保持全库一致。
        UUID sessionId = UuidV7Generator.generate();
        UUID targetAssetId = UuidV7Generator.generate();
        String extensionOfFile = isImage && "jpeg".equals(extension) ? "jpg" : extension;
        String objectKey = "media/" + targetAssetId + "/original." + extensionOfFile;
        String derivedKey = req.derived() == null
                ? null
                : "media/" + targetAssetId + "/" + (isImage ? "thumbnail.jpg" : "cover.jpg");

        PresignedRequest originalUpload = storageAdapter.presignPut(objectKey, mimeType, req.sha256());
        PresignedRequest derivedUpload = derivedKey == null
                ? null
                : storageAdapter.presignPut(
                        derivedKey, MediaFormat.JPEG.mimeType(), req.derived().sha256());

        jdbcTemplate.update(
                INSERT_SESSION_SQL,
                sessionId.toString(),
                uploaderId.toString(),
                targetAssetId.toString(),
                isImage ? "IMAGE" : "VIDEO",
                mimeType,
                req.sizeBytes(),
                req.sha256(),
                objectKey,
                derivedKey,
                req.derived() == null ? null : req.derived().sizeBytes(),
                req.derived() == null ? null : req.derived().sha256());

        return new CreateMediaUploadResp(
                sessionId,
                isImage ? "IMAGE" : "VIDEO",
                toTarget(originalUpload),
                derivedUpload == null ? null : toTarget(derivedUpload));
    }

    MediaUploadResp completeUpload(UUID uploaderId, UUID sessionId, CompleteMediaUploadReq req) {
        UploadSession session = loadSession(sessionId);
        if (session == null) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
        if (!session.uploaderId().equals(uploaderId)) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_OWNED);
        }
        // 幂等重放：已提交会话直接按预分配 targetAssetId 重签限时 GET，不重复核验改写。
        if ("COMMITTED".equals(session.status())) {
            return toResp(requireAsset(session.targetAssetId()));
        }

        ObjectInfo actual = inspectOriginal(session);
        verifyOriginalHeader(session);
        boolean keepDerived = false;
        String derivedKey = session.derivedKey();
        if (derivedKey != null && req.derivedUploaded()) {
            verifyDerived(session, derivedKey);
            keepDerived = true;
        }

        boolean isImage = "IMAGE".equals(session.mediaType());
        String thumbnailKey = isImage && keepDerived ? derivedKey : null;
        String coverKey = !isImage && keepDerived ? derivedKey : null;
        String metadata = completionMetadata(session, actual, req, isImage);

        Boolean committed = transactionTemplate.execute(status -> {
            int updated = jdbcTemplate.update(COMMIT_SESSION_SQL, sessionId.toString(), uploaderId.toString());
            if (updated != 1) {
                return false;
            }
            jdbcTemplate.update(
                    INSERT_ASSET_SQL,
                    session.targetAssetId().toString(),
                    uploaderId.toString(),
                    session.mediaType(),
                    session.objectKey(),
                    thumbnailKey,
                    coverKey,
                    isImage ? "IMAGE" : "RANGE",
                    isImage ? "READY" : "FALLBACK_READY",
                    metadata);
            return true;
        });

        if (Boolean.TRUE.equals(committed)) {
            if (derivedKey != null && !keepDerived) {
                // 仅在原子抢占完成态成功后清理未直传的预留派生对象，避免并发误删已提交缩略图或封面。
                storageAdapter.delete(derivedKey);
            }
            if (!isImage) {
                mediaTranscodeCoordinator.onVideoAvailable();
            }
            return toResp(requireAsset(session.targetAssetId()));
        }

        // 并发请求已抢先 commit 或会话已被清理：存在正式素材则幂等返回，否则按不存在拒绝。
        AssetRow fresh = loadAsset(session.targetAssetId());
        if (fresh == null) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
        return toResp(fresh);
    }

    MediaUploadConfigResp uploadConfig() {
        long maxBytes = mediaProperties.maxFileSize().toBytes();
        return new MediaUploadConfigResp(
                maxBytes,
                maxBytes,
                MediaLimits.MAX_IMAGES_PER_POST,
                allowedMimeTypes(true),
                allowedMimeTypes(false),
                MediaLimits.MAX_VIDEO_DURATION_SECONDS);
    }

    /** 核验原始对象：缺失、空文件、超限与声明不符各自独立错误码；超限违规对象与会话立即幂等清除。 */
    private ObjectInfo inspectOriginal(UploadSession session) {
        Optional<ObjectInfo> info = storageAdapter.inspect(session.objectKey());
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE);
        }
        ObjectInfo actual = info.get();
        if (actual.sizeBytes() <= 0) {
            throw new BusinessException(ErrorCode.FILE_EMPTY);
        }
        if (actual.sizeBytes() > mediaProperties.maxFileSize().toBytes()) {
            discardSession(session);
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        if (actual.sizeBytes() != session.declaredSizeBytes()
                || !session.mimeType().equalsIgnoreCase(baseContentType(actual.contentType()))) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        verifyChecksum(session, actual.checksumSha256Hex(), session.sha256(), "原始文件");
        return actual;
    }

    private void verifyOriginalHeader(UploadSession session) {
        byte[] header = storageAdapter.readHeader(session.objectKey());
        MediaFormat format = MediaFormat.fromMime(session.mimeType());
        if (format == null) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        if (!format.matchesMagic(header)) {
            discardSession(session);
            throw new BusinessException(ErrorCode.INVALID_FILE_HEADER);
        }
        if (format == MediaFormat.PNG && pngPixelBomb(header)) {
            discardSession(session);
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "图片像素超出上限");
        }
    }

    private void verifyDerived(UploadSession session, String derivedKey) {
        Optional<ObjectInfo> info = storageAdapter.inspect(derivedKey);
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE);
        }
        ObjectInfo actual = info.get();
        if (session.derivedSizeBytes() == null
                || actual.sizeBytes() != session.derivedSizeBytes()
                || !MediaFormat.JPEG.mimeType().equalsIgnoreCase(baseContentType(actual.contentType()))) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        verifyChecksum(session, actual.checksumSha256Hex(), session.derivedSha256(), "派生文件");
        if (!isJpeg(storageAdapter.readHeader(derivedKey))) {
            discardSession(session);
            throw new BusinessException(ErrorCode.INVALID_FILE_HEADER);
        }
    }

    /**
     * 摘要对账：对象存储 HEAD 必须回传与声明一致的 SHA-256；拿不到摘要一律拒绝，不静默放行。
     *
     * <p>完整性由预签名 PUT 绑定的 {@code checksumSHA256} 在存储层强制，这里再对一次账，防止对象被绕过签名链路替换。
     */
    private void verifyChecksum(UploadSession session, String actualHex, String declaredHex, String label) {
        if (actualHex == null || !actualHex.equalsIgnoreCase(declaredHex)) {
            discardSession(session);
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH, label + "摘要与声明不符，或对象存储未回传摘要");
        }
    }

    private UploadSession loadSession(UUID sessionId) {
        List<UploadSession> rows = jdbcTemplate.query(
                SELECT_SESSION_SQL, (resultSet, rowNum) -> mapSession(resultSet), sessionId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private UploadSession mapSession(ResultSet resultSet) throws SQLException {
        long derivedSize = resultSet.getLong("derived_size_bytes");
        Long derivedSizeBytes = resultSet.wasNull() ? null : derivedSize;
        return new UploadSession(
                resultSet.getObject("id", UUID.class),
                resultSet.getObject("uploader_id", UUID.class),
                resultSet.getObject("target_asset_id", UUID.class),
                resultSet.getString("media_type"),
                resultSet.getString("mime_type"),
                resultSet.getLong("declared_size_bytes"),
                resultSet.getString("sha256"),
                resultSet.getString("object_key"),
                resultSet.getString("derived_key"),
                derivedSizeBytes,
                resultSet.getString("derived_sha256"),
                resultSet.getString("status"));
    }

    private AssetRow requireAsset(UUID assetId) {
        AssetRow row = loadAsset(assetId);
        if (row == null) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
        return row;
    }

    private AssetRow loadAsset(UUID assetId) {
        List<AssetRow> rows =
                jdbcTemplate.query(SELECT_ASSET_SQL, (resultSet, rowNum) -> mapAssetRow(resultSet), assetId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private AssetRow mapAssetRow(ResultSet resultSet) throws SQLException {
        JsonNode metadata;
        try {
            metadata = objectMapper.readTree(resultSet.getString("metadata"));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to parse media_assets metadata", ex);
        }
        return new AssetRow(
                UUID.fromString(resultSet.getString("id")),
                UUID.fromString(resultSet.getString("uploader_id")),
                resultSet.getString("media_type"),
                resultSet.getString("play_mode"),
                resultSet.getString("object_key"),
                resultSet.getString("thumbnail_key"),
                resultSet.getString("cover_key"),
                resultSet.getString("hls_key"),
                metadata);
    }

    /** 完成态 metadata：以核验过的实际大小为准，补齐展示元数据；纯图片无时长。 */
    private String completionMetadata(
            UploadSession session, ObjectInfo actual, CompleteMediaUploadReq req, boolean isImage) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("mimeType", session.mimeType());
        metadata.put("sizeBytes", actual.sizeBytes());
        if (req.width() != null) {
            metadata.put("width", req.width());
        }
        if (req.height() != null) {
            metadata.put("height", req.height());
        }
        if (!isImage && req.durationSeconds() != null) {
            metadata.put("durationSeconds", req.durationSeconds());
        }
        return writeJson(metadata);
    }

    private MediaUploadResp toResp(AssetRow row) {
        JsonNode metadata = row.metadata();
        return new MediaUploadResp(
                row.id(),
                row.mediaType(),
                presignedGetUrl(row.objectKey()),
                presignedGetUrl(row.thumbnailKey()),
                presignedGetUrl(row.coverKey()),
                row.playMode(),
                integerOrNull(metadata, "width"),
                integerOrNull(metadata, "height"),
                metadata.path("durationSeconds").isNumber()
                        ? metadata.path("durationSeconds").asDouble()
                        : null,
                metadata.path("sizeBytes").asLong());
    }

    private String presignedGetUrl(String objectKey) {
        return objectKey == null ? null : storageAdapter.presignGet(objectKey).url();
    }

    /** 幂等清除违规会话：先按 PENDING 条件 CAS 删会话行，抢占成功后再删除对象存储文件，防并发误删已提交对象。 */
    private void discardSession(UploadSession session) {
        int deleted =
                jdbcTemplate.update(DELETE_PENDING_SESSION_SQL, session.id().toString());
        if (deleted != 1) {
            return;
        }
        storageAdapter.delete(session.objectKey());
        if (session.derivedKey() != null) {
            storageAdapter.delete(session.derivedKey());
        }
    }

    private PresignedUploadTargetResp toTarget(PresignedRequest presigned) {
        return new PresignedUploadTargetResp(
                presigned.method(),
                presigned.url(),
                presigned.headers(),
                presigned.expiresAt().toString());
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize media metadata JSON", ex);
        }
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION, "文件名缺少扩展名: " + fileName);
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 去掉 MIME 参数后的主类型（如 {@code image/jpeg; charset=x} → {@code image/jpeg}）。 */
    private static String baseContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon))
                .strip()
                .toLowerCase(Locale.ROOT);
    }

    private static Integer integerOrNull(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        return value == null || value.isNull() ? null : value.asInt();
    }

    private static boolean isJpeg(byte[] header) {
        return header.length >= 3
                && (header[0] & 0xFF) == 0xFF
                && (header[1] & 0xFF) == 0xD8
                && (header[2] & 0xFF) == 0xFF;
    }

    private static boolean isPng(byte[] header) {
        return header.length >= 8
                && (header[0] & 0xFF) == 0x89
                && header[1] == 0x50
                && header[2] == 0x4E
                && header[3] == 0x47
                && header[4] == 0x0D
                && header[5] == 0x0A
                && header[6] == 0x1A
                && header[7] == 0x0A;
    }

    /** PNG IHDR 宽高位于第 16..23 字节（big-endian）；不足 24 字节时按无法判定放行。 */
    private static boolean pngPixelBomb(byte[] header) {
        if (header.length < 24) {
            return false;
        }
        long width = (header[16] & 0xFFL) << 24
                | (header[17] & 0xFFL) << 16
                | (header[18] & 0xFFL) << 8
                | (header[19] & 0xFFL);
        long height = (header[20] & 0xFFL) << 24
                | (header[21] & 0xFFL) << 16
                | (header[22] & 0xFFL) << 8
                | (header[23] & 0xFFL);
        return width <= 0 || height <= 0 || width > MAX_IMAGE_PIXELS / height;
    }

    private static Map<String, MediaFormat> createExtensionFormat() {
        Map<String, MediaFormat> formats = new java.util.LinkedHashMap<>();
        formats.put("jpg", MediaFormat.JPEG);
        formats.put("jpeg", MediaFormat.JPEG);
        formats.put("png", MediaFormat.PNG);
        formats.put("mp4", MediaFormat.MP4);
        return java.util.Collections.unmodifiableMap(formats);
    }

    private static List<String> allowedMimeTypes(boolean image) {
        List<String> types = new ArrayList<>();
        for (MediaFormat format : EXTENSION_FORMAT.values()) {
            if (format.isImage() == image && !types.contains(format.mimeType())) {
                types.add(format.mimeType());
            }
        }
        return List.copyOf(types);
    }

    private static boolean isMp4(byte[] header) {
        return header.length >= 12 && header[4] == 'f' && header[5] == 't' && header[6] == 'y' && header[7] == 'p';
    }

    private record UploadSession(
            UUID id,
            UUID uploaderId,
            UUID targetAssetId,
            String mediaType,
            String mimeType,
            long declaredSizeBytes,
            String sha256,
            String objectKey,
            String derivedKey,
            Long derivedSizeBytes,
            String derivedSha256,
            String status) {}

    private record AssetRow(
            UUID id,
            UUID uploaderId,
            String mediaType,
            String playMode,
            String objectKey,
            String thumbnailKey,
            String coverKey,
            String hlsKey,
            JsonNode metadata) {}
}
