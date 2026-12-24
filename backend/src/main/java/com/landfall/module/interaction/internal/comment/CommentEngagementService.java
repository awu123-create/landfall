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
 * 评论点赞、取消赞与举报：写明细并同步维护 {@code comments.like_count / report_count}。
 *
 * <p>三个写入口统一经 {@link #lockInteractableComment} 准入：先锁活跃操作者（{@code sys_user FOR SHARE}），
 * 不锁行初读目标评论取得所属作品，再加作品行锁（{@code posts FOR NO KEY UPDATE}）并要求作品可互动，
 * 持作品锁重读目标评论与所属根评论，要求二者均 {@code NORMAL} 且根评论属于同一作品、本身是一级评论。
 * 任何不存在、无权访问或不可互动场景统一返回 {@code 404 / 30001}；重复点赞、取消赞与举报保持幂等。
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

    /** 举报评论：同一用户对同一评论只记一次，自己的正常评论不允许举报（{@code 40004}）。 */
    void report(UUID userId, UUID commentId, String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "举报原因不能为空");
        }
        if (trimmed.length() > 200) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "举报原因不能超过 200 字");
        }
        transactionTemplate.executeWithoutResult(status -> {
            VisibleComment target = lockInteractableComment(userId, commentId);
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
            lockInteractableComment(userId, commentId);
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

    /**
     * 统一互动写入门面：活跃操作者共享锁 -> 无锁初读评论取作品 -> 作品可互动行锁 -> 持锁重读目标与根评论。
     * 评论不存在、作品无权互动或目标/根评论非 {@code NORMAL} 一律 {@code 404 / 30001}。
     */
    private VisibleComment lockInteractableComment(UUID userId, UUID commentId) {
        userWriteGuard.lockActiveActor(userId);
        VisibleComment initial = findComment(commentId);
        if (initial == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        postInteractionSupport.lockInteractablePost(userId, initial.postId());
        VisibleComment locked = findComment(commentId);
        if (locked == null
                || !locked.postId().equals(initial.postId())
                || !commentAccessPolicy.canInteract(locked.status())) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        if (locked.rootId() != null) {
            VisibleComment root = findComment(locked.rootId());
            if (root == null
                    || !root.postId().equals(locked.postId())
                    || root.rootId() != null
                    || !commentAccessPolicy.canInteract(root.status())) {
                throw new BusinessException(ErrorCode.POST_NOT_FOUND);
            }
        }
        return locked;
    }

    private VisibleComment findComment(UUID commentId) {
        List<VisibleComment> rows = jdbcTemplate.query(
                SELECT_COMMENT_SQL,
                (rs, rowNum) -> new VisibleComment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("root_id", UUID.class),
                        rs.getString("status")),
                commentId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private record VisibleComment(UUID id, UUID postId, UUID authorId, UUID rootId, String status) {}
}
