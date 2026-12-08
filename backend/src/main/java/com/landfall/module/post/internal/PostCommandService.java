package com.landfall.module.post.internal;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.post.PostVisibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PostCommandService {

    private final JdbcTemplate jdbcTemplate;
    private final SensitiveWordGuard sensitiveWordGuard;
    private final ActivityLogRecorder activityLogRecorder;

    public PostCommandService(
            JdbcTemplate jdbcTemplate, SensitiveWordGuard sensitiveWordGuard, ActivityLogRecorder activityLogRecorder) {
        this.jdbcTemplate = jdbcTemplate;
        this.sensitiveWordGuard = sensitiveWordGuard;
        this.activityLogRecorder = activityLogRecorder;
    }

    @Transactional
    public UUID createTextPost(UUID authorId, CreatePostReq req) {
        String title = req.title().strip();
        String content = req.content().strip();
        List<String> normalizedTags = normalizeTags(req.tagNames());

        List<String> textsToCheck = new ArrayList<>(2 + normalizedTags.size());
        textsToCheck.add(title);
        textsToCheck.add(content);
        textsToCheck.addAll(normalizedTags);
        sensitiveWordGuard.assertClean(textsToCheck);

        UUID postId = UuidV7Generator.generate();
        PostVisibility visibility = req.visibility() == null ? PostVisibility.PUBLIC : req.visibility();

        // 1. 插入作品
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, 'PUBLISHED', 'PENDING_AI')
                """,
                postId.toString(),
                authorId.toString(),
                title,
                content,
                visibility.name());

        // 2. 处理标签 (满足调用方原则，真实读写 tags 和 post_tags)
        for (String normalizedName : normalizedTags) {
            // 插入标签表，如果名称冲突则忽略，并直接返回现有的 tagId
            String tagIdStr = jdbcTemplate.queryForObject(
                    "INSERT INTO tags (id, name) VALUES (?::uuid, ?) ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id::text",
                    String.class,
                    UuidV7Generator.generate().toString(),
                    normalizedName);

            // 写入作品与标签的关联表，冲突不报错
            jdbcTemplate.update(
                    "INSERT INTO post_tags (id, post_id, tag_id) VALUES (?::uuid, ?::uuid, ?::uuid) ON CONFLICT DO NOTHING",
                    UuidV7Generator.generate().toString(),
                    postId.toString(),
                    tagIdStr);
        }

        activityLogRecorder.record(authorId, ActivityAction.POST_CREATE, postId);

        return postId;
    }

    private static List<String> normalizeTags(List<String> rawTagNames) {
        if (rawTagNames == null || rawTagNames.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>(rawTagNames.size());
        for (String tagName : rawTagNames) {
            if (tagName == null) {
                continue;
            }
            String cleaned = tagName.strip().replaceFirst("^#", "").toLowerCase(Locale.ROOT);
            if (!cleaned.isEmpty()) {
                normalized.add(cleaned);
            }
        }
        return normalized;
    }
}
