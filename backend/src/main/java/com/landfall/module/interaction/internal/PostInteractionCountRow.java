package com.landfall.module.interaction.internal;

import java.util.UUID;

/** 作品互动计数快照行：批量状态接口一次查出多作品的点赞/收藏总数。 */
record PostInteractionCountRow(UUID postId, int likeCount, int collectCount) {}
