package com.landfall.storage;

import java.util.Optional;

/**
 * 纯净对象存储端口：仅承载预签名直传/直读、元数据探测、头部魔数抽样与幂等删除，不依赖任何 Web 框架或本地文件系统类型。
 */
public interface StorageAdapter {

    int HEADER_INSPECT_BYTES = 32;

    /**
     * 签发限时直传 PUT 请求，将 {@code contentType} 与文件 SHA-256 摘要（64 位小写十六进制）绑定进签名请求头。
     */
    PresignedRequest presignPut(String objectKey, String contentType, String sha256Hex);

    /**
     * 纯本地离线计算限时直读 GET 请求（零网络开销）。
     */
    PresignedRequest presignGet(String objectKey);

    /**
     * 供<strong>容器内服务</strong>（如 media-worker）直读的预签名地址：Host 用内网 {@code endpoint} 签名。
     *
     * <p>浏览器可达的 {@code publicEndpoint} 在容器里往往解析到容器自身（如 {@code localhost:9000}），
     * 不能给同网络内的服务使用；默认实现退化为 {@link #presignGet}，仅对象存储在实现内网端点时覆盖。
     */
    default PresignedRequest presignGetInternal(String objectKey) {
        return presignGet(objectKey);
    }

    /**
     * 供<strong>容器内服务</strong>直传的预签名 PUT：语义与 {@link #presignPut} 完全一致（仍绑定摘要），
     * 只是 Host 用内网 {@code endpoint} 签名。
     */
    default PresignedRequest presignPutInternal(String objectKey, String contentType, String sha256Hex) {
        return presignPut(objectKey, contentType, sha256Hex);
    }

    /**
     * HEAD 查询对象元数据；对象不存在时返回 {@link Optional#empty()}，权限/网络/超时故障按异常抛出。
     */
    Optional<ObjectInfo> inspect(String objectKey);

    /**
     * 通过 HTTP Range 仅读取对象前 {@link #HEADER_INSPECT_BYTES} 字节（对象不足 32 字节时返回实际字节），供魔数核验。
     */
    byte[] readHeader(String objectKey);

    /**
     * 幂等删除对象；目标对象不存在时视为成功返回。
     */
    void delete(String objectKey);
}
