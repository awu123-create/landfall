package com.landfall.module.media;

/**
 * media-worker 转码完成后请求输出切片上传凭证；同时携带 {@code attempt} 世代号与 {@code stream.ts} 小写十六进制 SHA-256。
 */
public record TranscodeUploadTargetReq(int attempt, String sha256) {}
