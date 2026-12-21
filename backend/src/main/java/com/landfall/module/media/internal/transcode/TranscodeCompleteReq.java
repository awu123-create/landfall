package com.landfall.module.media.internal.transcode;

/**
 * media-worker 转码成功回报：m3u8 索引文本、切片对象实际大小与摘要，以及 ffprobe 测得的展示元数据。
 *
 * <p>{@code playlist} 由服务端写入 {@code media_assets.metadata}，不单独落对象存储——
 * 单文件切片只有一条 {@code EXT-X-BYTERANGE}，文本远小于 64KB 上限。
 */
record TranscodeCompleteReq(
        String playlist, long sizeBytes, String sha256, Double durationSeconds, Integer width, Integer height) {}
