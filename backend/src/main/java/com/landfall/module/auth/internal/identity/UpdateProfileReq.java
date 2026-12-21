package com.landfall.module.auth.internal.identity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 修改个人资料请求：昵称必填，简介可空。
 */
@Schema(description = "修改个人资料请求")
record UpdateProfileReq(
        @Schema(description = "昵称", requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 20)
                @NotBlank(message = "昵称不能为空") @Size(max = 20, message = "昵称最多 20 个字符") String nickname,
        @Schema(description = "个人简介（可空）", maxLength = 200) @Size(max = 200, message = "个人简介最多 200 个字符") String bio) {}
