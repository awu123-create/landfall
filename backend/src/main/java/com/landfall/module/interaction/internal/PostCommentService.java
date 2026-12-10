package com.landfall.module.interaction.internal;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 两级平铺评论：一级评论分页 + 按 root 展开回复；发表/删除同事务维护 posts.comment_count。
 */
@Service
class PostCommentService {

    private static final int PREVIEW_REPLIES = 2;

    private final CommentMapper commentMapper;
    private final PostCounterMapper postCounterMapper;
    private final ActivityLogRecorder activityLogRecorder;
    private final UserDirectory userDirectory;
    private final PaginationProperties paginationProperties;
    private final TransactionTemplate transactionTemplate;

    PostCommentService(
            CommentMapper commentMapper,
            PostCounterMapper postCounterMapper,
            ActivityLogRecorder activityLogRecorder,
            UserDirectory userDirectory,
            PaginationProperties paginationProperties,
            TransactionTemplate transactionTemplate) {
        this.commentMapper = commentMapper;
        this.postCounterMapper = postCounterMapper;
        this.activityLogRecorder = activityLogRecorder;
        this.userDirectory = userDirectory;
        this.paginationProperties = paginationProperties;
        this.transactionTemplate = transactionTemplate;
    }

    CommentItemResp create(UUID userId, UUID postId, CreateCommentReq req) {
        if (postCounterMapper.selectInteractableAuthorId(postId) == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        CommentEntity parent = null;
        if (req.parentId() != null) {
            parent = commentMapper.selectById(req.parentId());
            if (parent == null || !parent.getPostId().equals(postId) || "DELETED".equals(parent.getStatus())) {
                throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
            }
        }
        CommentEntity parentComment = parent;
        UUID commentId = transactionTemplate.execute(status -> {
            String content = req.content().trim();
            CommentEntity entity = parentComment == null
                    ? CommentEntity.root(postId, userId, content)
                    : CommentEntity.reply(
                            postId,
                            userId,
                            parentComment.getRootId() != null ? parentComment.getRootId() : parentComment.getId(),
                            parentComment.getId(),
                            parentComment.getUserId(),
                            content);
            commentMapper.insert(entity);
            postCounterMapper.addCommentCount(postId, 1);
            activityLogRecorder.record(userId, ActivityAction.COMMENT_CREATE, postId);
            return entity.getId();
        });
        return toItem(commentMapper.selectById(commentId));
    }

    /** 游客可读：一级评论分页并带前 2 条回复预览；传 rootId 时按该一级评论展开回复。 */
    PageResult<CommentItemResp> list(UUID postId, UUID rootId, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long offset = (long) (query.page() - 1) * query.pageSize();
        if (rootId == null) {
            long total = commentMapper.countRoots(postId);
            List<CommentEntity> roots = commentMapper.selectRoots(postId, offset, query.pageSize());
            Map<UUID, Long> replyCounts = commentMapper.replyCounts(
                    roots.stream().map(CommentEntity::getId).toList());
            List<CommentItemResp> items = new ArrayList<>(roots.size());
            for (CommentEntity root : roots) {
                List<CommentItemResp> preview =
                        commentMapper.repliesOfRootPreview(root.getId(), PREVIEW_REPLIES).stream()
                                .map(this::toItem)
                                .toList();
                items.add(toItem(root, replyCounts.getOrDefault(root.getId(), 0L), preview));
            }
            return PageResult.of(items, query, total);
        }
        long total = commentMapper.countReplies(rootId);
        List<CommentItemResp> items = commentMapper.selectReplies(rootId, offset, query.pageSize()).stream()
                .map(this::toItem)
                .toList();
        return PageResult.of(items, query, total);
    }

    void delete(UUID userId, UUID commentId, boolean isAdmin) {
        CommentEntity comment = commentMapper.selectById(commentId);
        if (comment == null || "DELETED".equals(comment.getStatus())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (!isAdmin && !comment.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(status -> {
            comment.markDeleted();
            commentMapper.updateById(comment);
            postCounterMapper.addCommentCount(comment.getPostId(), -1);
        });
    }

    private CommentItemResp toItem(CommentEntity comment) {
        return toItem(comment, null, List.of());
    }

    private CommentItemResp toItem(CommentEntity comment, Long replyCount, List<CommentItemResp> replies) {
        UserSummary author = userDirectory.findById(comment.getUserId()).orElse(null);
        String replyToNickname = Optional.ofNullable(comment.getReplyToUserId())
                .flatMap(userDirectory::findById)
                .map(UserSummary::nickname)
                .orElse(null);
        return new CommentItemResp(
                comment.getId(),
                comment.getPostId(),
                comment.getUserId(),
                author == null ? "未知用户" : author.nickname(),
                author == null ? null : author.avatarUrl(),
                comment.getContent(),
                comment.getCreatedAt(),
                comment.getRootId(),
                replyToNickname,
                replyCount,
                replies);
    }
}
