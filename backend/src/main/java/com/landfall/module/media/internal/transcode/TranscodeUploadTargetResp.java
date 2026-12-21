package com.landfall.module.media.internal.transcode;

import java.util.Map;

/** stream.ts 的限时直传凭证；{@code headers} 必须原样携带，缺失任一个都会导致对象存储拒绝。 */
record TranscodeUploadTargetResp(
        String key, String method, String url, Map<String, String> headers, String expiresAt) {}
