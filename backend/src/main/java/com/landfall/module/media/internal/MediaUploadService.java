package com.landfall.module.media.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.MediaProperties;
import com.landfall.storage.StorageAdapter;
import com.landfall.storage.StorageProperties;
import com.landfall.storage.StorageResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 媒体先传后绑的上传链路：校验 -> 落盘 -> 缩略图 -> 记 media_assets（UNBOUND）。
 *
 * <p>流程内不做长事务、不调用 FFmpeg 等外部进程；落库失败时补偿删除已落盘文件，避免孤儿文件。
 */
@Service
class MediaUploadService {

    private static final List<String> IMAGE_EXTENSIONS = List.of("jpg", "jpeg", "png");
    private static final List<String> VIDEO_EXTENSIONS = List.of("mp4");
    private static final Map<String, String> MIME_TYPES = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "mp4", "video/mp4");
    private static final String MEDIA_TYPE_IMAGE = "IMAGE";
    private static final String MEDIA_TYPE_VIDEO = "VIDEO";
    private static final String FOLDER_IMAGES = "images";
    private static final String FOLDER_VIDEOS = "videos";
    private static final String FOLDER_THUMBS = "thumbs";

    private final StorageAdapter storageAdapter;
    private final StorageProperties storageProperties;
    private final MediaProperties mediaProperties;
    private final MediaThumbnailer thumbnailer;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    MediaUploadService(
            StorageAdapter storageAdapter,
            StorageProperties storageProperties,
            MediaProperties mediaProperties,
            MediaThumbnailer thumbnailer,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper) {
        this.storageAdapter = storageAdapter;
        this.storageProperties = storageProperties;
        this.mediaProperties = mediaProperties;
        this.thumbnailer = thumbnailer;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    MediaUploadResp upload(UUID uploaderId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.FILE_EMPTY);
        }
        String extension = extensionOf(file.getOriginalFilename());
        if (!storageProperties.allowedExtensions().contains(extension)) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }

        boolean isImage = IMAGE_EXTENSIONS.contains(extension);
        // 存储层负责大小/扩展名/魔数校验与落盘
        StorageResponse stored = storageAdapter.upload(file, isImage ? FOLDER_IMAGES : FOLDER_VIDEOS);

        String thumbUrl = null;
        Integer width = null;
        Integer height = null;
        try {
            // createThumbnail 只吞解码 IOException；像素超限等 BusinessException 继续上抛触发补偿。
            MediaThumbnailer.Thumbnail thumbnail = isImage ? createThumbnail(file) : null;
            if (thumbnail != null) {
                thumbUrl = storageAdapter
                        .store(thumbnail.content(), "jpg", FOLDER_THUMBS)
                        .url();
                width = thumbnail.sourceWidth();
                height = thumbnail.sourceHeight();
            }

            String mediaType = isImage ? MEDIA_TYPE_IMAGE : MEDIA_TYPE_VIDEO;
            // 视频默认以 HTTP Range(206) 播放；FFmpeg 转码成功后才切到 HLS
            String playMode = isImage ? MEDIA_TYPE_IMAGE : "RANGE";
            String transcodeStatus = isImage ? "READY" : "FALLBACK_READY";
            insertUnboundAsset(
                    UUID.fromString(stored.assetId()),
                    uploaderId,
                    mediaType,
                    stored.url(),
                    thumbUrl,
                    playMode,
                    transcodeStatus,
                    MIME_TYPES.get(extension),
                    file.getSize(),
                    width,
                    height);
        } catch (RuntimeException ex) {
            // 落库或缩略图链路失败时补偿删除已落盘文件；删除失败仅挂到原异常上，不遮蔽也不跳过。
            compensateDelete(stored.url(), ex);
            if (thumbUrl != null) {
                compensateDelete(thumbUrl, ex);
            }
            throw ex;
        }

        return new MediaUploadResp(
                UUID.fromString(stored.assetId()),
                isImage ? MEDIA_TYPE_IMAGE : MEDIA_TYPE_VIDEO,
                stored.url(),
                thumbUrl,
                null,
                isImage ? MEDIA_TYPE_IMAGE : "RANGE",
                width,
                height,
                null,
                file.getSize());
    }

    MediaUploadConfigResp uploadConfig() {
        long maxBytes = storageProperties.maxFileSize().toBytes();
        List<String> allowedExtensions = storageProperties.allowedExtensions();
        return new MediaUploadConfigResp(
                maxBytes,
                maxBytes,
                mediaProperties.maxImagesPerPost(),
                mimeTypesOf(IMAGE_EXTENSIONS, allowedExtensions),
                mimeTypesOf(VIDEO_EXTENSIONS, allowedExtensions),
                mediaProperties.maxVideoDurationSeconds());
    }

    private void insertUnboundAsset(
            UUID assetId,
            UUID uploaderId,
            String mediaType,
            String rawUrl,
            String thumbUrl,
            String playMode,
            String transcodeStatus,
            String mimeType,
            long sizeBytes,
            Integer width,
            Integer height) {
        jdbcTemplate.update(
                """
                INSERT INTO media_assets
                    (id, uploader_id, media_type, raw_url, thumb_url, play_mode, transcode_status, metadata, sort_order)
                VALUES (?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?::jsonb, 0)
                """,
                assetId.toString(),
                uploaderId.toString(),
                mediaType,
                rawUrl,
                thumbUrl,
                playMode,
                transcodeStatus,
                metadataJson(mimeType, sizeBytes, width, height));
    }

    private String metadataJson(String mimeType, long sizeBytes, Integer width, Integer height) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("mimeType", mimeType);
        metadata.put("sizeBytes", sizeBytes);
        metadata.put("width", width);
        metadata.put("height", height);
        metadata.put("durationSeconds", null);
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "媒体元数据序列化失败");
        }
    }

    private void compensateDelete(String url, RuntimeException failure) {
        try {
            storageAdapter.delete(url);
        } catch (RuntimeException deleteEx) {
            failure.addSuppressed(deleteEx);
        }
    }

    private MediaThumbnailer.Thumbnail createThumbnail(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            return thumbnailer.generate(input, mediaProperties.thumbnailMaxEdge());
        } catch (IOException e) {
            return null;
        }
    }

    private static List<String> mimeTypesOf(List<String> extensions, List<String> allowedExtensions) {
        List<String> types = new ArrayList<>();
        for (String extension : extensions) {
            if (!allowedExtensions.contains(extension)) {
                continue;
            }
            String mimeType = MIME_TYPES.get(extension);
            if (mimeType != null && !types.contains(mimeType)) {
                types.add(mimeType);
            }
        }
        return List.copyOf(types);
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }
        int dotIndex = filename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == filename.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_FILE_EXTENSION);
        }
        return filename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    }
}
