package com.landfall.module.interaction.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.interaction.CommentAdminSummary;
import com.landfall.module.interaction.CommentModerationFacade;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 评论治理门面实现：包 6 后台评论管理页与待复审队列通过 {@link CommentModerationFacade} 调用，
 * 不感知本模块 Mapper/Entity。
 */
@Component
class CommentModerationFacadeImpl implements CommentModerationFacade {

    private final CommentMapper commentMapper;
    private final PostCounterMapper postCounterMapper;
    private final UserDirectory userDirectory;
    private final PaginationProperties paginationProperties;
    private final TransactionTemplate transactionTemplate;

    CommentModerationFacadeImpl(
            CommentMapper commentMapper,
            PostCounterMapper postCounterMapper,
            UserDirectory userDirectory,
            PaginationProperties paginationProperties,
            TransactionTemplate transactionTemplate) {
        this.commentMapper = commentMapper;
        this.postCounterMapper = postCounterMapper;
        this.userDirectory = userDirectory;
        this.paginationProperties = paginationProperties;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public PageResult<CommentAdminSummary> page(UUID postId, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long total = commentMapper.countAdmin(postId);
        List<CommentAdminSummary> items =
                commentMapper.selectAdminPage(postId, query.offset(), query.pageSize()).stream()
                        .map(comment -> {
                            UserSummary author =
                                    userDirectory.findById(comment.getUserId()).orElse(null);
                            return new CommentAdminSummary(
                                    comment.getId(),
                                    comment.getPostId(),
                                    comment.getUserId(),
                                    author == null ? "未知用户" : author.nickname(),
                                    comment.getContent(),
                                    comment.getStatus(),
                                    comment.getRootId(),
                                    comment.getCreatedAt());
                        })
                        .toList();
        return PageResult.of(items, query, total);
    }

    @Override
    public void takedown(UUID commentId) {
        CommentEntity comment = commentMapper.selectById(commentId);
        if (comment == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (comment.isDeleted()) {
            return;
        }
        transactionTemplate.executeWithoutResult(status -> {
            comment.markDeleted();
            commentMapper.updateById(comment);
            postCounterMapper.addCommentCount(comment.getPostId(), -1);
        });
    }

    @Override
    public void restore(UUID commentId) {
        CommentEntity comment = commentMapper.selectById(commentId);
        if (comment == null || !comment.isDeleted()) {
            return;
        }
        transactionTemplate.executeWithoutResult(status -> {
            comment.markRestored();
            commentMapper.updateById(comment);
            postCounterMapper.addCommentCount(comment.getPostId(), 1);
        });
    }
}
