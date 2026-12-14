package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 评论记录：一级评论 {@code rootId} / {@code parentId} 为 NULL；回复统一挂 {@code rootId}。
 *
 * <p>四态生命周期：{@code NORMAL} 公开可见；{@code SHADOW_HIDDEN} 阿瓦隆软隐藏（仅作者本人与后台可见）；
 * {@code TAKEDOWN} 后台下架；{@code DELETED} 用户自删或删号终态，对前台所有人不可见。
 */
@TableName("comments")
class CommentEntity {

    UUID id;
    UUID postId;
    UUID userId;
    UUID rootId;
    UUID parentId;
    UUID replyToUserId;
    String content;
    String status;
    String auditStatus;
    Instant createdAt;

    static CommentEntity root(UUID postId, UUID userId, String content, String status, String auditStatus) {
        CommentEntity comment = new CommentEntity();
        comment.postId = Objects.requireNonNull(postId, "postId must not be null");
        comment.userId = Objects.requireNonNull(userId, "userId must not be null");
        comment.content = Objects.requireNonNull(content, "content must not be null");
        comment.status = Objects.requireNonNull(status, "status must not be null");
        comment.auditStatus = Objects.requireNonNull(auditStatus, "auditStatus must not be null");
        return comment;
    }

    static CommentEntity reply(
            UUID postId,
            UUID userId,
            UUID rootId,
            UUID parentId,
            UUID replyToUserId,
            String content,
            String status,
            String auditStatus) {
        CommentEntity comment = root(postId, userId, content, status, auditStatus);
        comment.rootId = Objects.requireNonNull(rootId, "rootId must not be null");
        comment.parentId = Objects.requireNonNull(parentId, "parentId must not be null");
        comment.replyToUserId = replyToUserId;
        return comment;
    }

    boolean isDeleted() {
        return "DELETED".equals(status);
    }

    UUID getId() {
        return id;
    }

    UUID getPostId() {
        return postId;
    }

    UUID getUserId() {
        return userId;
    }

    UUID getRootId() {
        return rootId;
    }

    UUID getParentId() {
        return parentId;
    }

    UUID getReplyToUserId() {
        return replyToUserId;
    }

    String getContent() {
        return content;
    }

    String getStatus() {
        return status;
    }

    String getAuditStatus() {
        return auditStatus;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
