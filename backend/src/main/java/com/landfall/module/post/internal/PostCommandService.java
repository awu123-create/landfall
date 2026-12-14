package com.landfall.module.post.internal;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.media.MediaAssetBinder;
import com.landfall.module.media.MediaAssetQuery;
import com.landfall.module.media.MediaSelection;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.post.PostAuditRequestedEvent;
import com.landfall.module.post.PostTakedownEditedEvent;
import com.landfall.module.post.PostVisibility;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PostCommandService {

    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_LENGTH = 50;
    private static final String STATUS_TAKEDOWN = "TAKEDOWN";
    private static final String STATUS_DELETED = "DELETED";

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveWordGuard sensitiveWordGuard;
    private final ActivityLogRecorder activityLogRecorder;
    private final MediaAssetBinder mediaAssetBinder;
    private final MediaAssetQuery mediaAssetQuery;
    private final UserWriteGuard userWriteGuard;
    private final ApplicationEventPublisher eventPublisher;

    public PostCommandService(
            JdbcTemplate jdbcTemplate,
            SensitiveWordGuard sensitiveWordGuard,
            ActivityLogRecorder activityLogRecorder,
            MediaAssetBinder mediaAssetBinder,
            MediaAssetQuery mediaAssetQuery,
            UserWriteGuard userWriteGuard,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.sensitiveWordGuard = sensitiveWordGuard;
        this.activityLogRecorder = activityLogRecorder;
        this.mediaAssetBinder = mediaAssetBinder;
        this.mediaAssetQuery = mediaAssetQuery;
        this.userWriteGuard = userWriteGuard;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 发布作品：纯文本（无素材）、1~9 图图文或单视频，作品形态由素材集合推导。
     *
     * <p>素材归属/未绑定校验与作品写入在同一事务内完成，任一素材不可绑定都会整体回滚。
     */
    @Transactional
    public UUID createPost(UUID authorId, CreatePostReq req) {
        // 写事务入口先锁活操作者：与后台软删 FOR UPDATE 互斥，封死软删在途发帖回写孤儿作品。
        userWriteGuard.lockActiveActor(authorId);
        String title = req.title().strip();
        String content = req.content().strip();
        List<String> normalizedTags = normalizeTags(req.tagNames());
        MediaSelection media = mediaAssetBinder.inspect(authorId, req.assetIds());
        assertClean(title, content, normalizedTags);

        String postType = postTypeOf(media);
        UUID postId = UuidV7Generator.generate();
        PostVisibility visibility = req.visibility() == null ? PostVisibility.PUBLIC : req.visibility();

        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, ?, ?, 'PUBLISHED', 'PENDING_AI')
                """,
                postId.toString(),
                authorId.toString(),
                title,
                content,
                postType,
                visibility.name());

        // 先传后绑：素材归属与状态已在 inspect 校验，这里按请求顺序写 post_id 与 sort_order
        mediaAssetBinder.bind(authorId, postId, media.assetIds());
        saveTags(postId, normalizedTags);

        activityLogRecorder.record(authorId, ActivityAction.POST_CREATE, postId);
        if (visibility != PostVisibility.PRIVATE) {
            eventPublisher.publishEvent(new PostAuditRequestedEvent(postId));
        }

        return postId;
    }

    /**
     * 编辑作品：正文、可见性、标签与素材集合整体替换。
     *
     * <p>素材替换先解绑旧素材再绑定新素材，任一步失败由事务回滚，旧绑定原样保留；
     * 已逻辑删除的作品按“不存在”处理（{@code 30001}），避免编辑已删除内容；
     * 已下架作品编辑后维持 {@code TAKEDOWN} 并转 {@code MANUAL_REVIEW}，严禁自动恢复公开。
     */
    @Transactional
    public void updatePost(UUID actorId, UUID postId, UpdatePostReq req) {
        LockedOwnedPost locked = lockActorAndOwnedPost(actorId, postId);
        if (STATUS_DELETED.equals(locked.status())) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        String title = req.title().strip();
        String content = req.content().strip();
        List<String> normalizedTags = normalizeTags(req.tagNames());
        assertClean(title, content, normalizedTags);

        MediaSelection media = mediaAssetBinder.replaceBinding(actorId, postId, req.assetIds());
        PostVisibility visibility = req.visibility() == null ? PostVisibility.PUBLIC : req.visibility();
        boolean wasTakedown = STATUS_TAKEDOWN.equals(locked.status());
        String nextAuditStatus = wasTakedown ? "MANUAL_REVIEW" : "PENDING_AI";

        jdbcTemplate.update(
                """
                UPDATE posts
                SET title = ?, content = ?, post_type = ?, visibility = ?, audit_status = ?, updated_at = now()
                WHERE id = ?::uuid
                """,
                title,
                content,
                postTypeOf(media),
                visibility.name(),
                nextAuditStatus,
                postId.toString());

        replaceTags(postId, normalizedTags);

        if (visibility != PostVisibility.PRIVATE) {
            if (wasTakedown) {
                eventPublisher.publishEvent(new PostTakedownEditedEvent(postId, locked.auditStatus()));
            } else {
                eventPublisher.publishEvent(new PostAuditRequestedEvent(postId));
            }
        }
    }

    /**
     * 逻辑删除作品：只置 {@code status = DELETED}，保留可见性字段；同步解绑媒体素材供孤儿清理任务回收对象存储文件。
     *
     * <p>对同一作者重复删除幂等返回成功；非作者与不存在的作品统一 {@code 30001}。
     */
    @Transactional
    public void deletePost(UUID actorId, UUID postId) {
        LockedOwnedPost locked = lockActorAndOwnedPost(actorId, postId);
        if (STATUS_DELETED.equals(locked.status())) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED', updated_at = now() WHERE id = ?::uuid", postId.toString());
        mediaAssetBinder.unbindAll(postId);
    }

    /** 读取编辑草稿：仅作者可见，已删除作品按不存在处理。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostEditResp getEditDraft(UUID actorId, UUID postId) {
        String status = requireOwnedPost(actorId, postId);
        if (STATUS_DELETED.equals(status)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT title, content, visibility FROM posts WHERE id = ?::uuid", postId.toString());
        List<String> tagNames = jdbcTemplate.query(
                """
                SELECT t.name
                FROM post_tags pt
                JOIN tags t ON t.id = pt.tag_id
                WHERE pt.post_id = ?::uuid
                ORDER BY pt.created_at, t.name
                """,
                (resultSet, rowNum) -> resultSet.getString("name"),
                postId.toString());
        return new PostEditResp(
                postId,
                (String) row.get("title"),
                (String) row.get("content"),
                PostVisibility.valueOf((String) row.get("visibility")),
                tagNames,
                mediaAssetBinder.orderedAssetIds(postId),
                mediaAssetQuery.findByPostId(postId).stream()
                        .map(PostMediaResp::from)
                        .toList());
    }

    /**
     * 写事务内的行锁校验：对目标作品加 {@code FOR NO KEY UPDATE} 行锁并校验归属，
     * 不存在、已软删与非作者统一 {@code 30001}，串行化并发编辑、素材重绑与软删。
     */
    private LockedOwnedPost lockActorAndOwnedPost(UUID actorId, UUID postId) {
        userWriteGuard.lockActiveActor(actorId);
        List<LockedOwnedPost> rows = jdbcTemplate.query(
                "SELECT status, audit_status FROM posts WHERE id = ?::uuid AND author_id = ?::uuid FOR NO KEY UPDATE",
                (rs, rowNum) -> new LockedOwnedPost(rs.getString("status"), rs.getString("audit_status")),
                postId.toString(),
                actorId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return rows.get(0);
    }

    private record LockedOwnedPost(String status, String auditStatus) {}

    /** 作者校验：不存在、已软删与非作者一律同响应，避免借响应差异探测作品存在性。 */
    private String requireOwnedPost(UUID actorId, UUID postId) {
        List<String> rows = jdbcTemplate.query(
                "SELECT status FROM posts WHERE id = ?::uuid AND author_id = ?::uuid",
                (rs, rowNum) -> rs.getString("status"),
                postId.toString(),
                actorId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return rows.get(0);
    }

    private void assertClean(String title, String content, List<String> normalizedTags) {
        List<String> textsToCheck = new ArrayList<>(3 + normalizedTags.size());
        textsToCheck.add(title);
        textsToCheck.add(content);
        textsToCheck.addAll(normalizedTags);
        sensitiveWordGuard.assertClean(textsToCheck);
    }

    private static String postTypeOf(MediaSelection media) {
        return switch (media.kind()) {
            case NONE -> "TEXT";
            case IMAGE -> "IMAGE";
            case VIDEO -> "VIDEO";
        };
    }

    private void replaceTags(UUID postId, List<String> normalizedTags) {
        jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?::uuid", postId.toString());
        saveTags(postId, normalizedTags);
    }

    private void saveTags(UUID postId, List<String> normalizedTags) {
        for (String normalizedName : normalizedTags) {
            // 标签名冲突时直接返回现有 tagId，避免并发重复建标签
            String tagIdStr = jdbcTemplate.queryForObject(
                    "INSERT INTO tags (id, name) VALUES (?::uuid, ?) ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id::text",
                    String.class,
                    UuidV7Generator.generate().toString(),
                    normalizedName);

            jdbcTemplate.update(
                    "INSERT INTO post_tags (id, post_id, tag_id) VALUES (?::uuid, ?::uuid, ?::uuid) ON CONFLICT DO NOTHING",
                    UuidV7Generator.generate().toString(),
                    postId.toString(),
                    tagIdStr);
        }
    }

    private static List<String> normalizeTags(List<String> rawTagNames) {
        if (rawTagNames == null || rawTagNames.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>(rawTagNames.size());
        for (String tagName : rawTagNames) {
            if (tagName == null) {
                continue;
            }
            String cleaned = tagName.strip().replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT);
            if (cleaned.isEmpty()) {
                continue;
            }
            if (cleaned.length() > MAX_TAG_LENGTH) {
                throw new BusinessException(ErrorCode.TAG_TOO_LONG);
            }
            normalized.add(cleaned);
            if (normalized.size() > MAX_TAGS) {
                throw new BusinessException(ErrorCode.TAG_COUNT_EXCEEDED);
            }
        }
        return List.copyOf(normalized);
    }
}
