package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.util.Optional;

/**
 * 单个 HTTP Range 请求区间（闭区间），只支持单区间 `bytes=` 形式。
 *
 * <p>纯函数实现，不做 I/O：解析失败、区间越界或非法一律抛 {@link ErrorCode#RANGE_NOT_SATISFIABLE}（416）。
 */
record MediaRange(long start, long end, long totalSize) {

    static Optional<MediaRange> parse(String headerValue, long totalSize) {
        if (headerValue == null || headerValue.isBlank()) {
            return Optional.empty();
        }
        if (totalSize <= 0) {
            throw unsatisfiable();
        }

        String value = headerValue.trim();
        if (!value.regionMatches(true, 0, "bytes=", 0, 6)) {
            throw unsatisfiable();
        }

        String spec = value.substring(6).trim();
        // 多区间（bytes=0-1,5-6）需要 multipart/byteranges 响应，本接口不提供
        if (spec.indexOf(',') >= 0) {
            throw unsatisfiable();
        }

        int dashIndex = spec.indexOf('-');
        if (dashIndex < 0) {
            throw unsatisfiable();
        }

        String startPart = spec.substring(0, dashIndex).trim();
        String endPart = spec.substring(dashIndex + 1).trim();

        if (startPart.isEmpty()) {
            // 后缀形式 bytes=-N：取末尾 N 字节
            long suffixLength = parseLong(endPart);
            if (suffixLength <= 0) {
                throw unsatisfiable();
            }
            long start = Math.max(0, totalSize - suffixLength);
            return Optional.of(new MediaRange(start, totalSize - 1, totalSize));
        }

        long start = parseLong(startPart);
        if (start < 0 || start >= totalSize) {
            throw unsatisfiable();
        }
        if (endPart.isEmpty()) {
            return Optional.of(new MediaRange(start, totalSize - 1, totalSize));
        }

        long end = parseLong(endPart);
        if (end < start) {
            throw unsatisfiable();
        }
        // RFC 9110：end 超出文件大小时按文件末尾截断，而不是拒绝
        return Optional.of(new MediaRange(start, Math.min(end, totalSize - 1), totalSize));
    }

    long length() {
        return end - start + 1;
    }

    String contentRangeHeader() {
        return "bytes " + start + "-" + end + "/" + totalSize;
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw unsatisfiable();
        }
    }

    private static BusinessException unsatisfiable() {
        return new BusinessException(ErrorCode.RANGE_NOT_SATISFIABLE);
    }
}
