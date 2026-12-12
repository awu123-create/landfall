package com.landfall.storage;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * 对象存储预签名 HTTP 请求凭证（直传 PUT 或直读 GET）。
 *
 * <p>{@code headers} 为客户端发起请求时必须原样携带的已签名请求头键值；修改或遗漏任一签名头会导致对象存储拒绝请求。
 */
public record PresignedRequest(String method, String url, Map<String, String> headers, Instant expiresAt) {

    public PresignedRequest {
        Objects.requireNonNull(method, "method must not be null");
        Objects.requireNonNull(url, "url must not be null");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }
}
