package com.landfall.module.media;

/**
 * media-worker 转码失败回报：携带 {@code attempt} 世代号防旧租约迟到覆盖新任务。
 */
public record TranscodeFailReq(int attempt, String reason) {}
