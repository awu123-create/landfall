package com.landfall.module.media.internal.transcode;

/** worker 转码完成后请求输出对象上传凭证；{@code sha256} 为 stream.ts 的小写十六进制摘要。 */
record TranscodeUploadTargetReq(String sha256) {}
