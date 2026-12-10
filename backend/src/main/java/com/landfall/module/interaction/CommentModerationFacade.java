package com.landfall.module.interaction;

import com.landfall.common.api.PageResult;
import java.util.UUID;

/**
 * 跨模块评论治理公开门面：包 6 后台「评论管理页」与后续「待复审队列」通过本接口调用，
 * 不直接依赖 {@code module.interaction.internal} 的 Mapper/Entity。
 */
public interface CommentModerationFacade {

    /** 评论治理分页：可按作品过滤，包含已被软删的记录，时间倒序。 */
    PageResult<CommentAdminSummary> page(UUID postId, Integer page, Integer pageSize);

    /** 下架评论（软删）：计数同事务回减，前台立即不可见。 */
    void takedown(UUID commentId);

    /** 恢复评论（复审放行）：仅对已软删记录生效。 */
    void restore(UUID commentId);
}
