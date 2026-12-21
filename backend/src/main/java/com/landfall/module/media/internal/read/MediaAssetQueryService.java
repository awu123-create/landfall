package com.landfall.module.media.internal.read;

import com.landfall.module.media.BoundPostPlayabilityLookup;
import com.landfall.module.media.MediaAssetView;
import com.landfall.storage.StorageAdapter;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;

/**
 * 作品模块批量读取媒体封面与明细的模块内查询服务：单条批量 SQL 零 N+1，
 * URL 经 {@link StorageAdapter#presignGet} 本地离线签发。
 */
@Service
class MediaAssetQueryService {

    private static final String COVER_SQL =
            """
            SELECT DISTINCT ON (post_id)
                   post_id, media_type, object_key, thumbnail_key, cover_key
              FROM media_assets
             WHERE post_id = ANY(?::uuid[])
             ORDER BY post_id, sort_order, created_at, id
            """;

    private static final String POST_MEDIA_SQL =
            """
            SELECT id, media_type, object_key, thumbnail_key, cover_key, hls_key, play_mode,
                   (metadata ->> 'playlist') IS NOT NULL AS has_playlist,
                   metadata ->> 'width' AS width,
                   metadata ->> 'height' AS height,
                   metadata ->> 'durationSeconds' AS duration_seconds
              FROM media_assets
             WHERE post_id = ?::uuid
             ORDER BY sort_order, created_at, id
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaPlaylistSigner mediaPlaylistSigner;
    private final BoundPostPlayabilityLookup boundPostPlayabilityLookup;

    MediaAssetQueryService(
            JdbcTemplate jdbcTemplate,
            StorageAdapter storageAdapter,
            MediaPlaylistSigner mediaPlaylistSigner,
            BoundPostPlayabilityLookup boundPostPlayabilityLookup) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.mediaPlaylistSigner = mediaPlaylistSigner;
        this.boundPostPlayabilityLookup = boundPostPlayabilityLookup;
    }

    /**
     * 批量读取每篇作品首条素材的限时封面 URL。
     *
     * <p>封面规则：IMAGE 优先缩略图、无缩略图回退原图；VIDEO 只取封面，视频无封面时不返回条目
     * （绝不把 {@code .mp4} 对象当 {@code <img>} 封面返回）。
     */
    Map<UUID, String> findCoverUrlsByPostIds(Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> covers = new HashMap<>();
        jdbcTemplate.query(
                COVER_SQL,
                (PreparedStatementSetter) statement -> {
                    Array array = statement.getConnection().createArrayOf("uuid", postIds.toArray());
                    statement.setArray(1, array);
                },
                (RowCallbackHandler) resultSet -> {
                    UUID postId = resultSet.getObject("post_id", UUID.class);
                    String coverKey = coverKeyOf(
                            resultSet.getString("media_type"),
                            resultSet.getString("thumbnail_key"),
                            resultSet.getString("cover_key"),
                            resultSet.getString("object_key"));
                    if (coverKey != null) {
                        covers.put(postId, storageAdapter.presignGet(coverKey).url());
                    }
                });
        return Map.copyOf(covers);
    }

    /** 按展示顺序返回作品已绑定素材明细，全部 URL 已本地签发为限时预签名读取地址。 */
    List<MediaAssetView> findByPostId(UUID postId) {
        boolean playable = boundPostPlayabilityLookup.isPlayable(postId);
        List<MediaAssetView> views = new ArrayList<>();
        jdbcTemplate.query(
                POST_MEDIA_SQL,
                (RowCallbackHandler) resultSet -> {
                    views.add(new MediaAssetView(
                            resultSet.getObject("id", UUID.class),
                            resultSet.getString("media_type"),
                            presignedUrl(resultSet.getString("object_key")),
                            coverUrlOfView(resultSet),
                            hlsUrlOfView(resultSet, playable),
                            resultSet.getString("play_mode"),
                            parseInteger(resultSet.getString("width")),
                            parseInteger(resultSet.getString("height")),
                            parseInteger(resultSet.getString("duration_seconds"))));
                },
                postId.toString());
        return List.copyOf(views);
    }

    private String coverKeyOf(String mediaType, String thumbnailKey, String coverKey, String objectKey) {
        if ("VIDEO".equals(mediaType)) {
            return coverKey;
        }
        return thumbnailKey != null ? thumbnailKey : objectKey;
    }

    private String coverUrlOfView(ResultSet resultSet) throws SQLException {
        if ("VIDEO".equals(resultSet.getString("media_type"))) {
            return presignedUrl(resultSet.getString("cover_key"));
        }
        // 图片详情与编辑九宫格优先轻量缩略图，无缩略图时前端回退 rawUrl
        return presignedUrl(resultSet.getString("thumbnail_key"));
    }

    /**
     * HLS 就绪且关联作品仍可播放时下发「签名播放列表地址」而不是切片直链：m3u8 里的 stream.ts
     * 需要服务端改写为预签名地址。作品下架/软删时 {@code hlsUrl} 恒为 null。
     */
    private String hlsUrlOfView(ResultSet resultSet, boolean playable) throws SQLException {
        if (!playable || !"HLS".equals(resultSet.getString("play_mode")) || !resultSet.getBoolean("has_playlist")) {
            return null;
        }
        return mediaPlaylistSigner
                .signedPlaylistPath(resultSet.getObject("id", UUID.class))
                .orElse(null);
    }

    private String presignedUrl(String objectKey) {
        return objectKey == null ? null : storageAdapter.presignGet(objectKey).url();
    }

    /** metadata 由服务端写入；有限范围校验失败时返回 null，防脏元数据导致详情接口 500。 */
    private static Integer parseInteger(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            double value = Double.parseDouble(raw.strip());
            if (!Double.isFinite(value)) {
                return null;
            }
            long rounded = Math.round(value);
            if (rounded < Integer.MIN_VALUE || rounded > Integer.MAX_VALUE) {
                return null;
            }
            return (int) rounded;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
