package com.landfall.module.interaction.internal.comment;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.post.PostInteractionSupport;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 评论点赞与举报：写明细并同步维护 {@code comments.like_count / report_count}。
 *
 * <p>写入口先锁活跃用户（防与后台删号并发撞车），再校验作品可见性（不可见统一 {@code 30001}）
 * 与评论可见性（不可见统一 {@code 40003}）；重复点赞/举报由唯一约束兜底，只有实际插入才加计数。
 */
@Service
class CommentEngagementService {

    private static final String SELECT_COMMENT_SQL =
            "SELECT id, post_id, user_id, root_id, status FROM comments WHERE id = ?::uuid";

    private final JdbcTemplate jdbcTemplate;
    private final UserWriteGuard userWriteGuard;
    private final PostInteractionSupport postInteractionSupport;
    private final CommentAccessPolicy commentAccessPolicy;
    private final TransactionTemplate transactionTemplate;

    CommentEngagementService(
            JdbcTemplate jdbcTemplate,
            UserWriteGuard userWriteGuard,
            PostInteractionSupport postInteractionSupport,
            CommentAccessPolicy commentAccessPolicy,
            TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.userWriteGuard = userWriteGuard;
        this.postInteractionSupport = postInteractionSupport;
        this.commentAccessPolicy = commentAccessPolicy;
        this.transactionTemplate = transactionTemplate;
    }

    /** 点赞评论（幂等）：返回最新点赞数与当前用户是否已赞。 */
    CommentLikeStateResp like(UUID userId, UUID commentId) {
        return toggleLike(userId, commentId, true);
    }

    /** 取消点赞（幂等）：未点赞时同样返回成功与当前状态。 */
    CommentLikeStateResp unlike(UUID userId, UUID commentId) {
        return toggleLike(userId, commentId, false);
    }

    /** 举报评论：同一用户对同一评论只记一次，自己的评论不允许举报（{@code 40004}）。 */
    void report(UUID userId, UUID commentId, String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "举报原因不能为空");
        }
        if (trimmed.length() > 200) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "举报原因不能超过 200 字");
        }
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            VisibleComment target = requireVisibleComment(userId, commentId);
            if (target.authorId().equals(userId)) {
                throw new BusinessException(ErrorCode.CANNOT_REPORT_OWN_COMMENT);
            }
            int inserted = jdbcTemplate.update(
                    "INSERT INTO comment_reports (id, comment_id, reporter_id, reason)"
                            + " VALUES (?::uuid, ?::uuid, ?::uuid, ?) ON CONFLICT (comment_id, reporter_id) DO NOTHING",
                    UuidV7Generator.generate().toString(),
                    commentId.toString(),
                    userId.toString(),
                    trimmed);
            if (inserted > 0) {
                jdbcTemplate.update(
                        "UPDATE comments SET report_count = report_count + 1 WHERE id = ?::uuid", commentId.toString());
            }
        });
    }

    private CommentLikeStateResp toggleLike(UUID userId, UUID commentId, boolean like) {
        return transactionTemplate.execute(status -> {
            userWriteGuard.lockActiveActor(userId);
            requireVisibleComment(userId, commentId);
            if (like) {
                int inserted = jdbcTemplate.update(
                        "INSERT INTO comment_likes (id, comment_id, user_id) VALUES (?::uuid, ?::uuid, ?::uuid)"
                                + " ON CONFLICT (comment_id, user_id) DO NOTHING",
                        UuidV7Generator.generate().toString(),
                        commentId.toString(),
                        userId.toString());
                if (inserted > 0) {
                    jdbcTemplate.update(
                            "UPDATE comments SET like_count = like_count + 1 WHERE id = ?::uuid", commentId.toString());
                }
            } else {
                int deleted = jdbcTemplate.update(
                        "DELETE FROM comment_likes WHERE comment_id = ?::uuid AND user_id = ?::uuid",
                        commentId.toString(),
                        userId.toString());
                if (deleted > 0) {
                    jdbcTemplate.update(
                            "UPDATE comments SET like_count = GREATEST(like_count - 1, 0) WHERE id = ?::uuid",
                            commentId.toString());
                }
            }
            Long count = jdbcTemplate.queryForObject(
                    "SELECT like_count FROM comments WHERE id = ?::uuid", Long.class, commentId.toString());
            Boolean liked = jdbcTemplate.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM comment_likes WHERE comment_id = ?::uuid AND user_id = ?::uuid)",
                    Boolean.class,
                    commentId.toString(),
                    userId.toString());
            return new CommentLikeStateResp(count == null ? 0L : count, Boolean.TRUE.equals(liked));
        });
    }

    /** 作品与评论都必须对当前访问者可见：作品不可见 {@code 30001}，评论不存在或不可见 {@code 40003}。 */
    private VisibleComment requireVisibleComment(UUID viewerId, UUID commentId) {
        List<VisibleComment> rows = jdbcTemplate.query(
                SELECT_COMMENT_SQL,
                (rs, rowNum) -> new VisibleComment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("root_id", UUID.class),
                        rs.getString("status")),
                commentId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
        }
        VisibleComment comment = rows.get(0);
        postInteractionSupport.requireViewableCounts(viewerId, comment.postId());
        if (!commentAccessPolicy.isVisibleTo(viewerId, comment.authorId(), comment.status())) {
            throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
        }
        if (comment.rootId() != null && !rootVisible(viewerId, comment.rootId())) {
            throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
        }
        return comment;
    }

    private boolean rootVisible(UUID viewerId, UUID rootId) {
        List<VisibleComment> rows = jdbcTemplate.query(
                SELECT_COMMENT_SQL,
                (rs, rowNum) -> new VisibleComment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("root_id", UUID.class),
                        rs.getString("status")),
                rootId.toString());
        return !rows.isEmpty()
                && commentAccessPolicy.isVisibleTo(
                        viewerId, rows.get(0).authorId(), rows.get(0).status());
    }

    private record VisibleComment(UUID id, UUID postId, UUID authorId, UUID rootId, String status) {}
}
