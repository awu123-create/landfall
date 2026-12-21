package com.landfall.storage;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * S3 兼容对象存储连接、桶、凭据与预签名时效配置（{@code landfall.storage.*}）。
 *
 * <p>{@code endpoint} 供后端控制面（HEAD / Range / Delete）调用；{@code publicEndpoint} 供浏览器直连的预签名 URL
 * 计算 {@code Host} 签名，避免容器内网地址与浏览器访问地址不一致导致 SigV4 验签失败。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.storage")
public record StorageProperties(
        @NotNull URI endpoint,
        @NotNull URI publicEndpoint,
        @NotBlank String region,
        @NotBlank String bucket,
        @NotBlank String accessKey,
        @NotBlank String secretKey,
        @DefaultValue("true") boolean pathStyleAccess,
        @DefaultValue("true") boolean autoCreateBucket,
        @NotNull Duration uploadUrlTtl,
        @NotNull Duration readUrlTtl) {

    public StorageProperties {
        endpoint = endpoint == null ? URI.create("http://localhost:9000") : endpoint;
        publicEndpoint = publicEndpoint == null ? endpoint : publicEndpoint;
        region = (region == null || region.isBlank()) ? "us-east-1" : region.strip();
        bucket = (bucket == null || bucket.isBlank()) ? "landfall-media" : bucket.strip();
    }

    @AssertTrue(message = "landfall.storage.upload-url-ttl and read-url-ttl must be positive") public boolean isTtlPositive() {
        return uploadUrlTtl != null
                && !uploadUrlTtl.isNegative()
                && !uploadUrlTtl.isZero()
                && readUrlTtl != null
                && !readUrlTtl.isNegative()
                && !readUrlTtl.isZero();
    }
}
