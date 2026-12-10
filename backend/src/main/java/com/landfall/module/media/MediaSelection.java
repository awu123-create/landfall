package com.landfall.module.media;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 发帖前的素材校验结果：形态组合 + 按请求顺序去重后的素材 ID。
 *
 * @param kind     素材形态组合
 * @param assetIds 按请求顺序排列、已去重的素材 ID；{@link MediaKind#NONE} 时为空列表
 */
public record MediaSelection(MediaKind kind, List<UUID> assetIds) {

    public MediaSelection {
        Objects.requireNonNull(kind, "kind must not be null");
        assetIds = assetIds == null ? List.of() : List.copyOf(assetIds);
    }

    public static MediaSelection none() {
        return new MediaSelection(MediaKind.NONE, List.of());
    }
}
