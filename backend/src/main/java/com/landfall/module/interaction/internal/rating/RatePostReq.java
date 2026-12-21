package com.landfall.module.interaction.internal.rating;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * 打分/改分请求：1~5 星，同一用户重复提交只更新原记录。
 *
 * <p>越界检查交给 {@link PostRatingService}，由它抛 {@code 40002}。这里不能加
 * {@code @Min/@Max}：参数校验会先于业务层执行，把越界请求拦成通用 {@code 10400}，
 * 让契约登记的 {@code 40002} 永远不可达。范围提示通过 {@code @Schema} 保留在接口文档里。
 */
record RatePostReq(
        @NotNull @Schema(
                        description = "1~5 星；越界由业务层返回 40002",
                        minimum = "1",
                        maximum = "5",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                Integer score) {}
