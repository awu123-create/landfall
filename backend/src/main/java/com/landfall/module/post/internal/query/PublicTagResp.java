package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * 公开热门标签行：{@code postCount} 只统计关联的**已发布且公开**作品数量。
 *
 * <p>私密、仅好友可见、已下架与已删除作品上的标签引用不计入，避免通过标签暴露非公开内容。
 */
@Schema(description = "公开热门标签")
record PublicTagResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID tagId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "关联的已发布公开作品数") long postCount) {}
