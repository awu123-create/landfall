package com.landfall.module.media;

/**
 * media-worker 转码成功回报：世代号 {@code attempt}、单文件 HLS m3u8 文本、切片字节数与 SHA-256，以及对输出 {@code stream.ts} 实测的宽高时长。
 */
public record TranscodeCompleteReq(
        int attempt,
        String playlist,
        long sizeBytes,
        String sha256,
        Double durationSeconds,
        Integer width,
        Integer height) {}
