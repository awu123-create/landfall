package com.landfall.module.post.internal;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.media.MediaAssetBinder;
import com.landfall.module.media.MediaSelection;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.post.PostVisibility;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PostCommandService {

    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_LENGTH = 50;

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveWordGuard sensitiveWordGuard;
    private final ActivityLogRecorder activityLogRecorder;
    private final MediaAssetBinder mediaAssetBinder;

    public PostCommandService(
            JdbcTemplate jdbcTemplate,
            SensitiveWordGuard sensitiveWordGuard,
            ActivityLogRecorder activityLogRecorder,
            MediaAssetBinder mediaAssetBinder) {
        this.jdbcTemplate = jdbcTemplate;
        this.sensitiveWordGuard = sensitiveWordGuard;
        this.activityLogRecorder = activityLogRecorder;
        this.mediaAssetBinder = mediaAssetBinder;
    }

    /**
     * 发布作品：纯文本（无素材）、1~9 图图文或单视频，作品形态由素材集合推导。
     *
     * <p>素材归属/未绑定校验与作品写入在同一事务内完成，任一素材不可绑定都会整体回滚。
     */
    @Transactional
    public UUID createPost(UUID authorId, CreatePostReq req) {
        String title = req.title().strip();
        String content = req.content().strip();
        List<String> normalizedTags = normalizeTags(req.tagNames());
        MediaSelection media = mediaAssetBinder.inspect(authorId, req.assetIds());

        List<String> textsToCheck = new ArrayList<>(3 + normalizedTags.size());
        textsToCheck.add(title);
        textsToCheck.add(content);
        textsToCheck.addAll(normalizedTags);
        sensitiveWordGuard.assertClean(textsToCheck);

        String postType =
                switch (media.kind()) {
                    case NONE -> "TEXT";
                    case IMAGE -> "IMAGE";
                    case VIDEO -> "VIDEO";
                };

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
        attachTags(postId, normalizedTags);

        activityLogRecorder.record(authorId, ActivityAction.POST_CREATE, postId);

        return postId;
    }

    private void attachTags(UUID postId, List<String> normalizedTags) {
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
            String cleaned = tagName.strip().replaceFirst("^#", "").strip().toLowerCase(Locale.ROOT);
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
