package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 评论记录：一级评论 {@code rootId} / {@code parentId} 为 NULL；回复统一挂 {@code rootId}。
 */
@TableName("comments")
class CommentEntity {

    private UUID id;
    private UUID postId;
    private UUID userId;
    private UUID rootId;
    private UUID parentId;
    private UUID replyToUserId;
    private String content;
    private String status;
    private Instant createdAt;

    static CommentEntity root(UUID postId, UUID userId, String content) {
        CommentEntity comment = new CommentEntity();
        comment.postId = Objects.requireNonNull(postId, "postId must not be null");
        comment.userId = Objects.requireNonNull(userId, "userId must not be null");
        comment.content = Objects.requireNonNull(content, "content must not be null");
        comment.status = "NORMAL";
        return comment;
    }

    static CommentEntity reply(
            UUID postId, UUID userId, UUID rootId, UUID parentId, UUID replyToUserId, String content) {
        CommentEntity comment = root(postId, userId, content);
        comment.rootId = rootId;
        comment.parentId = parentId;
        comment.replyToUserId = replyToUserId;
        return comment;
    }

    void markDeleted() {
        this.status = "DELETED";
    }

    void markRestored() {
        this.status = "NORMAL";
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

    Instant getCreatedAt() {
        return createdAt;
    }
}
