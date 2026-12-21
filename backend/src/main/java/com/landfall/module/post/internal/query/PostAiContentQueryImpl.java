package com.landfall.module.post.internal.query;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.post.PostAccessPolicy;
import com.landfall.module.post.PostAiContent;
import com.landfall.module.post.PostAiContentQuery;
import com.landfall.module.social.MutualFollowDirectory;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** {@link PostAiContentQuery} 内部实现：先通过 {@link PostAccessPolicy#canView} 鉴权再返回作品文本。 */
@Component
class PostAiContentQueryImpl implements PostAiContentQuery {

    private static final String SELECT_POST_SQL =
            """
            SELECT id, author_id, title, content, visibility, status
              FROM posts
             WHERE id = ?::uuid
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;
    private final MutualFollowDirectory mutualFollowDirectory;

    PostAiContentQueryImpl(
            JdbcTemplate jdbcTemplate, PostAccessPolicy postAccessPolicy, MutualFollowDirectory mutualFollowDirectory) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.postAccessPolicy = Objects.requireNonNull(postAccessPolicy, "postAccessPolicy must not be null");
        this.mutualFollowDirectory =
                Objects.requireNonNull(mutualFollowDirectory, "mutualFollowDirectory must not be null");
    }

    @Override
    @Transactional(readOnly = true)
    public PostAiContent getVisibleContent(UUID viewerId, UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<PostRow> rows = jdbcTemplate.query(
                SELECT_POST_SQL,
                (rs, rowNum) -> new PostRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("visibility"),
                        rs.getString("status")),
                postId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        PostRow row = rows.getFirst();
        boolean mutualFollow = mutualFollowDirectory.isMutualFollow(viewerId, row.authorId());
        String viewerParam = viewerId == null ? null : viewerId.toString();
        if (!postAccessPolicy.canView(
                viewerParam, row.authorId().toString(), row.status(), row.visibility(), mutualFollow)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return new PostAiContent(row.id(), row.title(), row.content() == null ? "" : row.content());
    }

    private record PostRow(UUID id, UUID authorId, String title, String content, String visibility, String status) {}
}
