package com.landfall.module.interaction.internal.comment;

import com.landfall.module.interaction.CommentAiContentQuery;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** {@link CommentAiContentQuery} 内部实现：仅按访问者可见口径采样评论纯文本。 */
@Component
class CommentAiContentQueryImpl implements CommentAiContentQuery {

    private static final int MAX_COMMENT_LIMIT = 50;

    private static final String SELECT_VISIBLE_COMMENTS_SQL =
            """
            SELECT c.content
              FROM comments c
              LEFT JOIN comments r ON r.id = c.root_id
             WHERE c.post_id = ?::uuid
               AND (c.status = 'NORMAL'
                    OR (?::uuid IS NOT NULL AND c.user_id = ?::uuid AND c.status = 'SHADOW_HIDDEN'))
               AND (c.root_id IS NULL
                    OR r.status = 'NORMAL'
                    OR (?::uuid IS NOT NULL AND r.user_id = ?::uuid AND r.status = 'SHADOW_HIDDEN'))
             ORDER BY c.created_at DESC, c.id DESC
             LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;

    CommentAiContentQueryImpl(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> listVisibleCommentContents(UUID viewerId, UUID postId, int limit) {
        Objects.requireNonNull(postId, "postId must not be null");
        if (limit <= 0) {
            return List.of();
        }
        int effectiveLimit = Math.min(limit, MAX_COMMENT_LIMIT);
        String viewerParam = viewerId == null ? null : viewerId.toString();
        return jdbcTemplate.query(
                SELECT_VISIBLE_COMMENTS_SQL,
                (rs, rowNum) -> rs.getString("content"),
                postId.toString(),
                viewerParam,
                viewerParam,
                viewerParam,
                viewerParam,
                effectiveLimit);
    }
}
