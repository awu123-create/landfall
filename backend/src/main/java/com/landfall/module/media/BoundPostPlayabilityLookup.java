package com.landfall.module.media;

import java.util.UUID;

/**
 * 已绑定作品的可播放状态反查端口：由 {@code module.post} 实现并注入，保持 {@code post -> media} 单向无环依赖，
 * 确保作品下架（{@code TAKEDOWN}）或软删（{@code DELETED}）后，尚在有效期内的签名播放列表即时失效。
 */
@FunctionalInterface
public interface BoundPostPlayabilityLookup {

    boolean isPlayable(UUID postId);
}
