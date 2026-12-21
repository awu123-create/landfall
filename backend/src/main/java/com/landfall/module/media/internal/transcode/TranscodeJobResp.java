package com.landfall.module.media.internal.transcode;

import java.util.UUID;

/**
 * media-worker 领取到的转码任务：原片限时下载地址、过期时间，以及转码完成后应上传的对象 Key。
 *
 * <p>输出文件的上传凭证不在这里下发：{@code StorageAdapter.presignPut} 要求把文件 SHA-256 绑进签名，
 * 而 worker 转码前拿不到输出摘要；worker 需在切片完成后调用 upload-target 换取 PUT 地址。
 */
record TranscodeJobResp(UUID assetId, String sourceUrl, String sourceExpiresAt, String streamKey) {}
