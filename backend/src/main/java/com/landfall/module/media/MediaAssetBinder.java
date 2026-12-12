package com.landfall.module.media;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 媒体先传后绑的跨模块公开门面：作品模块在发帖/编辑事务内调用。
 *
 * <p>职责边界：归属、数量与形态组合校验在 {@link #inspect} 完成；真正写 {@code post_id} 与 {@code sort_order}
 * 在 {@link #bind}，两步共用调用方的事务，任一步失败都由外层事务整体回滚。
 *
 * <p>与 {@code V010} 的 {@code chk_media_assets_bound_uploaded} 约束闭环：未完成直传确认
 * （{@code uploaded_at IS NULL}）的素材既不能通过 {@link #inspect}，也无法命中 {@link #bind} 的 UPDATE。
 */
@Service
public class MediaAssetBinder {

    private static final String LOAD_ROWS_SQL =
            """
            SELECT id, uploader_id, media_type, post_id, uploaded_at
              FROM media_assets
             WHERE id IN (%s)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final MediaProperties mediaProperties;

    public MediaAssetBinder(JdbcTemplate jdbcTemplate, MediaProperties mediaProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.mediaProperties = mediaProperties;
    }

    /**
     * 校验素材可被当前用户绑定到新作品，并推导作品的素材形态。
     *
     * <p>失败语义：素材不存在 {@code 30105}、不属于当前用户 {@code 30106}、已绑定其他作品 {@code 30107}、
     * 数量非法 {@code 30108}、图文混排等形态冲突 {@code 30109}、未完成直传确认 {@code 30112}。
     */
    public MediaSelection inspect(UUID uploaderId, List<UUID> assetIds) {
        List<UUID> ordered = distinct(assetIds);
        if (ordered.isEmpty()) {
            return MediaSelection.none();
        }
        // 拼接 IN 查询前先拒绝超量列表，防止把无上限的客户端列表直接打进 SQL。
        if (ordered.size() > Math.max(1, mediaProperties.maxImagesPerPost())) {
            throw new BusinessException(
                    ErrorCode.MEDIA_COUNT_INVALID, "单个作品最多 " + mediaProperties.maxImagesPerPost() + " 张图片");
        }

        Map<UUID, AssetRow> rows = loadRows(ordered);
        int imageCount = 0;
        int videoCount = 0;
        for (UUID assetId : ordered) {
            AssetRow row = rows.get(assetId);
            if (row == null) {
                throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_FOUND);
            }
            if (!row.uploaderId().equals(uploaderId)) {
                throw new BusinessException(ErrorCode.MEDIA_ASSET_NOT_OWNED);
            }
            if (row.postId() != null) {
                throw new BusinessException(ErrorCode.MEDIA_ASSET_ALREADY_BOUND);
            }
            if (row.uploadedAt() == null) {
                throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE);
            }
            if ("VIDEO".equals(row.mediaType())) {
                videoCount++;
            } else {
                imageCount++;
            }
        }

        if (imageCount > 0 && videoCount > 0) {
            throw new BusinessException(ErrorCode.MEDIA_TYPE_MISMATCH, "图文与视频不能混排在同一作品");
        }
        if (videoCount > 1) {
            throw new BusinessException(ErrorCode.MEDIA_COUNT_INVALID, "单个作品只能包含 1 个视频");
        }
        return new MediaSelection(videoCount == 1 ? MediaKind.VIDEO : MediaKind.IMAGE, ordered);
    }

    /** 按传入顺序绑定素材；调用前必须已通过 {@link #inspect}。 */
    public void bind(UUID uploaderId, UUID postId, List<UUID> orderedAssetIds) {
        for (int index = 0; index < orderedAssetIds.size(); index++) {
            int updated = jdbcTemplate.update(
                    """
                    UPDATE media_assets
                    SET post_id = ?::uuid, sort_order = ?, updated_at = now()
                    WHERE id = ?::uuid AND uploader_id = ?::uuid
                      AND post_id IS NULL AND uploaded_at IS NOT NULL
                    """,
                    postId.toString(),
                    (short) index,
                    orderedAssetIds.get(index).toString(),
                    uploaderId.toString());
            // inspect 与 bind 之间被并发抢占时，影响行数会不足 1
            if (updated != 1) {
                throw new BusinessException(ErrorCode.MEDIA_ASSET_ALREADY_BOUND);
            }
        }
    }

    /** 按展示顺序读取作品已绑定素材 ID，供编辑草稿回显。 */
    public List<UUID> orderedAssetIds(UUID postId) {
        return jdbcTemplate.query(
                "SELECT id FROM media_assets WHERE post_id = ?::uuid ORDER BY sort_order, created_at, id",
                (resultSet, rowNum) -> UUID.fromString(resultSet.getString("id")),
                postId.toString());
    }

    /** 解绑作品当前全部素材（回到 UNBOUND），由调用方事务保证原子性。 */
    public void unbindAll(UUID postId) {
        jdbcTemplate.update(
                "UPDATE media_assets SET post_id = NULL, sort_order = 0, updated_at = now() WHERE post_id = ?::uuid",
                postId.toString());
    }

    /**
     * 编辑时整体替换素材集合：先解绑旧素材，再按新顺序校验并绑定。
     *
     * <p>先解绑使旧素材重新满足 {@link #inspect} 的“未绑定”前提，因此无需逐条做增删 diff；
     * 任一步失败都由调用方事务回滚，旧绑定关系原样恢复。
     */
    public MediaSelection replaceBinding(UUID uploaderId, UUID postId, List<UUID> assetIds) {
        unbindAll(postId);
        MediaSelection selection = inspect(uploaderId, assetIds);
        bind(uploaderId, postId, selection.assetIds());
        return selection;
    }

    private Map<UUID, AssetRow> loadRows(List<UUID> ordered) {
        String placeholders = String.join(", ", java.util.Collections.nCopies(ordered.size(), "?::uuid"));
        Object[] arguments = ordered.stream().map(UUID::toString).toArray();
        String sql = LOAD_ROWS_SQL.formatted(placeholders);
        Map<UUID, AssetRow> rows = new HashMap<>();
        jdbcTemplate.query(
                sql,
                resultSet -> {
                    UUID id = UUID.fromString(resultSet.getString("id"));
                    String postId = resultSet.getString("post_id");
                    Timestamp uploadedAt = resultSet.getTimestamp("uploaded_at");
                    rows.put(
                            id,
                            new AssetRow(
                                    id,
                                    UUID.fromString(resultSet.getString("uploader_id")),
                                    resultSet.getString("media_type"),
                                    postId == null ? null : UUID.fromString(postId),
                                    uploadedAt == null ? null : uploadedAt.toInstant()));
                },
                arguments);
        return rows;
    }

    private static List<UUID> distinct(List<UUID> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<UUID> ordered = new LinkedHashSet<>(assetIds.size());
        for (UUID assetId : assetIds) {
            if (assetId == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "素材 ID 不能为空");
            }
            ordered.add(assetId);
        }
        return new ArrayList<>(ordered);
    }

    private record AssetRow(UUID id, UUID uploaderId, String mediaType, UUID postId, java.time.Instant uploadedAt) {}
}
