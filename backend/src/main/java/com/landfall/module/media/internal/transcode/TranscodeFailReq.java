package com.landfall.module.media.internal.transcode;

/** media-worker 转码失败回报；{@code reason} 截断后写入 {@code metadata.transcodeError} 便于排障。 */
record TranscodeFailReq(String reason) {}
