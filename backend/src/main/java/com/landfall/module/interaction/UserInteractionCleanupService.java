package com.landfall.module.interaction;

import com.landfall.module.post.PostInteractionSupport;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户逻辑软删时的互动数据清理门面：在软删同事务内删除该用户的赞、藏、评分明细，
 * 将其未删评论置为 {@code DELETED} 终态，并按作品精确回退聚合计数。
 *
 * <p>必须运行在软删用户的写事务内（{@code Propagation.MANDATORY}）：先按 UUID 升序锁住全部受影响
 * {@code posts} 行，避免与其他在途互动形成锁环；软删操作者已持有 {@code sys_user FOR UPDATE}，
 * 该用户的在途写请求（关注/发帖/点赞）会被 {@code UserWriteGuard} 的共享锁阻断，不再产生新明细。
 */
@Service
public class UserInteractionCleanupService {

    private final JdbcTemplate jdbcTemplate;
    private final PostInteractionSupport postInteractionSupport;

    public UserInteractionCleanupService(JdbcTemplate jdbcTemplate, PostInteractionSupport postInteractionSupport) {
        this.jdbcTemplate = jdbcTemplate;
        this.postInteractionSupport = postInteractionSupport;
    }

    /** 查询指定用户产生过互动（赞、藏、评分、未删评论）的全部作品 ID，供级联前一次性统一升序加锁。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public Set<UUID> findAffectedPostIds(UUID userId) {
        Set<UUID> affected = new LinkedHashSet<>();
        affected.addAll(distinctPostIds("post_likes", userId));
        affected.addAll(distinctPostIds("post_collects", userId));
        affected.addAll(distinctPostIds("post_ratings", userId));
        affected.addAll(selectPostIds(
                "SELECT DISTINCT post_id FROM comments WHERE user_id = ?::uuid AND status <> 'DELETED'", userId));
        // 评论点赞/举报虽然不改 posts 计数，但会影响评论所属作品的评论可见性，一并纳入加锁范围。
        affected.addAll(selectPostIds(
                "SELECT DISTINCT c.post_id FROM comment_likes l JOIN comments c ON c.id = l.comment_id"
                        + " WHERE l.user_id = ?::uuid",
                userId));
        affected.addAll(selectPostIds(
                "SELECT DISTINCT c.post_id FROM comment_reports r JOIN comments c ON c.id = r.comment_id"
                        + " WHERE r.reporter_id = ?::uuid",
                userId));
        return Set.copyOf(affected);
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void removeAllForUser(UUID userId) {
        Map<UUID, Long> likeCounts = countPerPost("post_likes", userId);
        Map<UUID, Long> collectCounts = countPerPost("post_collects", userId);
        Set<UUID> ratedPostIds = distinctPostIds("post_ratings", userId);
        // 已删评论不再变动；未删评论（含其作为根评论的）统一转 DELETED 终态。
        Set<UUID> commentedPostIds = selectPostIds(
                "SELECT DISTINCT post_id FROM comments WHERE user_id = ?::uuid AND status <> 'DELETED'", userId);
        Set<UUID> likedCommentPostIds = selectPostIds(
                "SELECT DISTINCT c.post_id FROM comment_likes l JOIN comments c ON c.id = l.comment_id"
                        + " WHERE l.user_id = ?::uuid",
                userId);
        Set<UUID> reportedCommentPostIds = selectPostIds(
                "SELECT DISTINCT c.post_id FROM comment_reports r JOIN comments c ON c.id = r.comment_id"
                        + " WHERE r.reporter_id = ?::uuid",
                userId);

        Set<UUID> affectedPostIds = new LinkedHashSet<>();
        affectedPostIds.addAll(likeCounts.keySet());
        affectedPostIds.addAll(collectCounts.keySet());
        affectedPostIds.addAll(ratedPostIds);
        affectedPostIds.addAll(commentedPostIds);
        affectedPostIds.addAll(likedCommentPostIds);
        affectedPostIds.addAll(reportedCommentPostIds);
        if (affectedPostIds.isEmpty()) {
            return;
        }
        // 单一确定锁序（posts 按 UUID 升序 FOR NO KEY UPDATE），多作品清理与回算零死锁环。
        postInteractionSupport.lockPostsInOrder(affectedPostIds);

        jdbcTemplate.update("DELETE FROM post_likes WHERE user_id = ?::uuid", userId.toString());
        jdbcTemplate.update("DELETE FROM post_collects WHERE user_id = ?::uuid", userId.toString());
        jdbcTemplate.update("DELETE FROM post_ratings WHERE user_id = ?::uuid", userId.toString());
        jdbcTemplate.update(
                "UPDATE comments SET status = 'DELETED' WHERE user_id = ?::uuid AND status <> 'DELETED'",
                userId.toString());

        // 删号时扣回该用户点过的评论赞与提过的举报，并删除明细，避免评论计数残留幽灵数字。
        jdbcTemplate.update(
                "UPDATE comments c SET like_count = GREATEST(c.like_count - s.cnt, 0)"
                        + " FROM (SELECT comment_id, COUNT(*) AS cnt FROM comment_likes"
                        + "       WHERE user_id = ?::uuid GROUP BY comment_id) s"
                        + " WHERE c.id = s.comment_id",
                userId.toString());
        jdbcTemplate.update("DELETE FROM comment_likes WHERE user_id = ?::uuid", userId.toString());
        jdbcTemplate.update(
                "UPDATE comments c SET report_count = GREATEST(c.report_count - s.cnt, 0)"
                        + " FROM (SELECT comment_id, COUNT(*) AS cnt FROM comment_reports"
                        + "       WHERE reporter_id = ?::uuid GROUP BY comment_id) s"
                        + " WHERE c.id = s.comment_id",
                userId.toString());
        jdbcTemplate.update("DELETE FROM comment_reports WHERE reporter_id = ?::uuid", userId.toString());

        for (Map.Entry<UUID, Long> entry : likeCounts.entrySet()) {
            postInteractionSupport.addLikeCount(
                    entry.getKey(), -entry.getValue().intValue());
        }
        for (Map.Entry<UUID, Long> entry : collectCounts.entrySet()) {
            postInteractionSupport.addCollectCount(
                    entry.getKey(), -entry.getValue().intValue());
        }
        for (UUID postId : ratedPostIds) {
            Map<String, Object> aggregate = jdbcTemplate.queryForMap(
                    "SELECT COALESCE(SUM(score), 0) AS sum_score, COUNT(*) AS cnt FROM post_ratings WHERE post_id = ?::uuid",
                    postId.toString());
            postInteractionSupport.setRatingAggregate(
                    postId,
                    ((Number) aggregate.get("sum_score")).longValue(),
                    ((Number) aggregate.get("cnt")).longValue());
        }
        for (UUID postId : commentedPostIds) {
            Long counted = jdbcTemplate.queryForObject(
                    CommentModerationService.EXACT_PUBLIC_COUNT_SQL, Long.class, postId.toString());
            postInteractionSupport.setCommentCount(postId, counted == null ? 0 : counted.intValue());
        }
    }

    private Map<UUID, Long> countPerPost(String table, UUID userId) {
        Map<UUID, Long> counts = new LinkedHashMap<>();
        jdbcTemplate.query(
                con -> {
                    var ps = con.prepareStatement("SELECT post_id, COUNT(*) AS cnt FROM " + table
                            + " WHERE user_id = ?::uuid GROUP BY post_id");
                    ps.setString(1, userId.toString());
                    return ps;
                },
                rs -> {
                    counts.put(rs.getObject("post_id", UUID.class), rs.getLong("cnt"));
                });
        return counts;
    }

    private Set<UUID> distinctPostIds(String table, UUID userId) {
        return selectPostIds("SELECT DISTINCT post_id FROM " + table + " WHERE user_id = ?::uuid", userId);
    }

    private Set<UUID> selectPostIds(String sql, UUID userId) {
        Set<UUID> postIds = new LinkedHashSet<>();
        jdbcTemplate.query(
                con -> {
                    var ps = con.prepareStatement(sql);
                    ps.setString(1, userId.toString());
                    return ps;
                },
                rs -> {
                    postIds.add(rs.getObject("post_id", UUID.class));
                });
        return postIds;
    }
}
