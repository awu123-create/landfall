package com.landfall.storage;

/**
 * 对象存储 HEAD 元数据摘要。
 *
 * @param checksumSha256Hex 对象存储回传的对象 SHA-256（64 位小写十六进制）；对象未带摘要上传时为 {@code null}
 */
public record ObjectInfo(long sizeBytes, String contentType, String checksumSha256Hex) {

    /** 兼容只关心大小与类型的调用方（此时摘要不可用，上传完成对账会拒绝）。 */
    public ObjectInfo(long sizeBytes, String contentType) {
        this(sizeBytes, contentType, null);
    }
}
