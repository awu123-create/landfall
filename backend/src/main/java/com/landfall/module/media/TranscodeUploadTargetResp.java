package com.landfall.module.media;

import java.util.Map;

/**
 * 按世代隔离的 {@code stream.ts} 限时直传凭证；{@code headers} 必须原样携带。
 */
public record TranscodeUploadTargetResp(
        String key, String method, String url, Map<String, String> headers, String expiresAt) {}
