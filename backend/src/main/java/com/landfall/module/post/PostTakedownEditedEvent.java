package com.landfall.module.post;

import java.util.UUID;

/**
 * 已下架作品被作者编辑后转入人工复审队列的同事务留痕事件。
 */
public record PostTakedownEditedEvent(UUID postId, String fromAuditStatus) {}
