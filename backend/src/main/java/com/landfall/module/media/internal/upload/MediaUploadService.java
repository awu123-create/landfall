package com.landfall.module.media.internal.upload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.media.MediaLimits;
import com.landfall.module.media.internal.MediaProperties;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 媒体对象存储两步直传（先传后绑）：签发预签名 PUT 授权，确认时核验大小、MIME 与头部魔数。
 *
 * <p>对象 Key 全部由服务端生成（客户端零控制权）；意向行 {@code metadata} 记录声明值供
 * {@code completeUpload} 精确对账。核验对象存储发生在数据库事务之外——本服务没有任何
 * {@code @Transactional}，每条 SQL 独立提交，避免在事务内做 S3 I/O 耗尽数据库连接。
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

    private static final String INSERT_INTENT_SQL =
            """
            INSERT INTO media_assets
                (id, uploader_id, media_type, object_key, thumbnail_key, cover_key,
                 play_mode, transcode_status, sort_order, metadata)
            VALUES (?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?, 0, ?::jsonb)
            """;

    private static final String SELECT_ROW_SQL =
            """
            SELECT id, uploader_id, media_type, play_mode, object_key, thumbnail_key, cover_key, hls_key,
                   uploaded_at, metadata::text AS metadata
              FROM media_assets
             WHERE id = ?::uuid
            """;

    private static final String COMPLETE_UPDATE_SQL =
            """
            UPDATE media_assets
               SET thumbnail_key = ?, cover_key = ?, metadata = ?::jsonb,
                   uploaded_at = now(), updated_at = now()
             WHERE id = ?::uuid AND uploader_id = ?::uuid
               AND post_id IS NULL AND uploaded_at IS NULL
            RETURNING id, uploader_id, media_type, play_mode, object_key, thumbnail_key, cover_key, hls_key,
                      uploaded_at, metadata::text AS metadata
            """;

    private static final String DISCARD_INTENT_SQL =
            "DELETE FROM media_assets WHERE id = ?::uuid AND uploaded_at IS NULL AND post_id IS NULL";

    private final MediaProperties mediaProperties;
    private final StorageAdapter storageAdapter;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    MediaUploadService(
            MediaProperties mediaProperties,
            StorageAdapter storageAdapter,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper) {
        this.mediaProperties = mediaProperties;
        this.storageAdapter = storageAdapter;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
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
        UUID assetId = UuidV7Generator.generate();
        String extensionOfFile = isImage && "jpeg".equals(extension) ? "jpg" : extension;
        String objectKey = "media/" + assetId + "/original." + extensionOfFile;
        String derivedKey =
                req.derived() == null ? null : "media/" + assetId + "/" + (isImage ? "thumbnail.jpg" : "cover.jpg");

        PresignedRequest originalUpload = storageAdapter.presignPut(objectKey, mimeType, req.sha256());
        PresignedRequest derivedUpload = derivedKey == null
                ? null
                : storageAdapter.presignPut(
                        derivedKey, MediaFormat.JPEG.mimeType(), req.derived().sha256());

        insertIntentRow(uploaderId, assetId, isImage, objectKey, derivedKey, mimeType, req);

        return new CreateMediaUploadResp(
                assetId,
                isImage ? "IMAGE" : "VIDEO",
                toTarget(originalUpload),
                derivedUpload == null ? null : toTarget(derivedUpload));
    }

    MediaUploadResp completeUpload(UUID uploaderId, UUID assetId, CompleteMediaUploadReq req) {
        AssetRow row = loadRow(assetId);
        if (row == null) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
        }
        if (!row.uploaderId().equals(uploaderId)) {
            throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_OWNED);
        }
        // 幂等重放：已完成确认的素材直接用当前行数据重签限时 GET，不重复核验改写。
        if (row.uploadedAt() != null) {
            return toResp(row);
        }

        ObjectInfo actual = inspectOriginal(assetId, row);
        verifyOriginalHeader(assetId, row);
        boolean keepDerived = false;
        String derivedKey = row.derivedKey();
        if (derivedKey != null && req.derivedUploaded()) {
            verifyDerived(assetId, row, derivedKey);
            keepDerived = true;
        }

        boolean isImage = "IMAGE".equals(row.mediaType());
        String thumbnailKey = isImage && keepDerived ? row.thumbnailKey() : null;
        String coverKey = !isImage && keepDerived ? row.coverKey() : null;
        String metadata = completionMetadata(row.metadata(), actual, req, isImage);

        List<AssetRow> completedRows = jdbcTemplate.query(
                COMPLETE_UPDATE_SQL,
                (resultSet, rowNum) -> mapRow(resultSet),
                thumbnailKey,
                coverKey,
                metadata,
                assetId.toString(),
                uploaderId.toString());
        if (completedRows.isEmpty()) {
            // 并发已完成则幂等返回既有完成行；已被孤儿清理删掉则按不存在拒绝。
            AssetRow fresh = loadRow(assetId);
            if (fresh == null) {
                throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
            }
            return toResp(fresh);
        }
        if (derivedKey != null && !keepDerived) {
            // 仅在原子抢占完成态成功后清理未直传的预留派生对象，避免并发误删已提交缩略图或封面。
            storageAdapter.delete(derivedKey);
        }
        return toResp(completedRows.get(0));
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

    /** 核验原始对象：缺失、空文件、超限与声明不符各自独立错误码；超限违规对象与意向行立即幂等清除。 */
    private ObjectInfo inspectOriginal(UUID assetId, AssetRow row) {
        Optional<ObjectInfo> info = storageAdapter.inspect(row.objectKey());
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE);
        }
        ObjectInfo actual = info.get();
        if (actual.sizeBytes() <= 0) {
            throw new BusinessException(ErrorCode.FILE_EMPTY);
        }
        if (actual.sizeBytes() > mediaProperties.maxFileSize().toBytes()) {
            discardIntent(assetId, row);
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        long declaredSize = row.metadata().path("sizeBytes").asLong(-1);
        String declaredMime = row.metadata().path("mimeType").asText(null);
        if (actual.sizeBytes() != declaredSize
                || declaredMime == null
                || !declaredMime.equalsIgnoreCase(baseContentType(actual.contentType()))) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        return actual;
    }

    private void verifyOriginalHeader(UUID assetId, AssetRow row) {
        byte[] header = storageAdapter.readHeader(row.objectKey());
        String declaredMime = row.metadata().path("mimeType").asText("");
        MediaFormat format = MediaFormat.fromMime(declaredMime);
        if (format == null) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        if (!format.matchesMagic(header)) {
            discardIntent(assetId, row);
            throw new BusinessException(ErrorCode.INVALID_FILE_HEADER);
        }
        if (format == MediaFormat.PNG && pngPixelBomb(header)) {
            discardIntent(assetId, row);
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "图片像素超出上限");
        }
    }

    private void verifyDerived(UUID assetId, AssetRow row, String derivedKey) {
        JsonNode declared = row.metadata();
        Optional<ObjectInfo> info = storageAdapter.inspect(derivedKey);
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE);
        }
        ObjectInfo actual = info.get();
        if (!declared.hasNonNull("derivedSizeBytes")
                || actual.sizeBytes() != declared.path("derivedSizeBytes").asLong()
                || !MediaFormat.JPEG.mimeType().equalsIgnoreCase(baseContentType(actual.contentType()))) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        if (!isJpeg(storageAdapter.readHeader(derivedKey))) {
            discardIntent(assetId, row);
            throw new BusinessException(ErrorCode.INVALID_FILE_HEADER);
        }
    }

    private void insertIntentRow(
            UUID uploaderId,
            UUID assetId,
            boolean isImage,
            String objectKey,
            String derivedKey,
            String mimeType,
            CreateMediaUploadReq req) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("mimeType", mimeType);
        metadata.put("sizeBytes", req.sizeBytes());
        metadata.put("sha256", req.sha256());
        if (req.derived() != null) {
            metadata.put("derivedSizeBytes", req.derived().sizeBytes());
            metadata.put("derivedSha256", req.derived().sha256());
        }
        jdbcTemplate.update(
                INSERT_INTENT_SQL,
                assetId.toString(),
                uploaderId.toString(),
                isImage ? "IMAGE" : "VIDEO",
                objectKey,
                isImage ? derivedKey : null,
                isImage ? null : derivedKey,
                isImage ? "IMAGE" : "RANGE",
                isImage ? "READY" : "FALLBACK_READY",
                writeJson(metadata));
    }

    private AssetRow loadRow(UUID assetId) {
        List<AssetRow> rows =
                jdbcTemplate.query(SELECT_ROW_SQL, (resultSet, rowNum) -> mapRow(resultSet), assetId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private AssetRow mapRow(ResultSet resultSet) throws SQLException {
        Timestamp uploadedAt = resultSet.getTimestamp("uploaded_at");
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
                uploadedAt == null ? null : uploadedAt.toInstant(),
                metadata);
    }

    /** 完成态 metadata：以核验过的实际大小为准，补齐展示元数据；纯图片无时长。 */
    private String completionMetadata(
            JsonNode declaredMetadata, ObjectInfo actual, CompleteMediaUploadReq req, boolean isImage) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("mimeType", declaredMetadata.path("mimeType").asText());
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

    /** 幂等清除违规素材：先按未完成态 CAS 删数据库意向行，抢占成功后再删除对象存储文件，防并发误删已完成对象。 */
    private void discardIntent(UUID assetId, AssetRow row) {
        int deleted = jdbcTemplate.update(DISCARD_INTENT_SQL, assetId.toString());
        if (deleted != 1) {
            return;
        }
        storageAdapter.delete(row.objectKey());
        if (row.thumbnailKey() != null) {
            storageAdapter.delete(row.thumbnailKey());
        }
        if (row.coverKey() != null) {
            storageAdapter.delete(row.coverKey());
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

    private record AssetRow(
            UUID id,
            UUID uploaderId,
            String mediaType,
            String playMode,
            String objectKey,
            String thumbnailKey,
            String coverKey,
            String hlsKey,
            Instant uploadedAt,
            JsonNode metadata) {

        String derivedKey() {
            return thumbnailKey != null ? thumbnailKey : coverKey;
        }
    }
}
