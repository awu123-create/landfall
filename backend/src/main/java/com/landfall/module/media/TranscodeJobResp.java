package com.landfall.module.media;

import java.util.UUID;

/**
 * media-worker 领取到的转码任务：包含世代围栏令牌 {@code attempt}、原片限时下载地址与按世代隔离的输出对象 Key。
 */
public record TranscodeJobResp(UUID assetId, int attempt, String sourceUrl, String sourceExpiresAt, String streamKey) {}
