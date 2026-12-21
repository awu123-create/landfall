package com.landfall.storage;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * S3 兼容对象存储的唯一直传直读实现（生产与 {@code *IT} 共用，MinIO / 云端 S3 通用）。
 *
 * <p>控制面（HEAD / Range / Delete）走 {@code endpoint}；浏览器预签名 URL 一律用 {@code publicEndpoint}
 * 计算 {@code Host} 签名，避免容器内网地址与浏览器可达地址不一致导致 SigV4 验签失败。
 * 所有出站调用设置硬超时并禁用底层隐式重试，重试策略由上层任务决定。
 */
@Component
public class S3StorageAdapter implements StorageAdapter, AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration SOCKET_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration API_CALL_TIMEOUT = Duration.ofSeconds(10);

    private final StorageProperties properties;
    private final SdkHttpClient httpClient;
    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final S3Presigner internalPresigner;

    public S3StorageAdapter(StorageProperties properties) {
        this.properties = properties;
        this.httpClient = UrlConnectionHttpClient.builder()
                .connectionTimeout(CONNECT_TIMEOUT)
                .socketTimeout(SOCKET_TIMEOUT)
                .build();
        this.s3Client = S3Client.builder()
                .endpointOverride(properties.endpoint())
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .httpClient(httpClient)
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(API_CALL_TIMEOUT)
                        .apiCallTimeout(API_CALL_TIMEOUT)
                        .retryPolicy(RetryPolicy.none())
                        .build())
                .forcePathStyle(properties.pathStyleAccess())
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .build();
        // 预签名纯本地离线计算：浏览器用 publicEndpoint，容器内服务（media-worker）按需用内网 endpoint。
        this.presigner = buildPresigner(properties.publicEndpoint());
        this.internalPresigner = buildPresigner(properties.endpoint());
    }

    /**
     * 启动期桶就绪检查；仅在真实装配本 Bean 的上下文执行（免容器单测直接 {@code new} 不触发）。
     * 桶缺失时自动补建；权限/网络故障原样抛出让启动大声失败。
     */
    @PostConstruct
    void ensureBucketExists() {
        if (!properties.autoCreateBucket()) {
            return;
        }
        try {
            s3Client.headBucket(
                    HeadBucketRequest.builder().bucket(properties.bucket()).build());
        } catch (NoSuchBucketException ex) {
            createBucket();
        } catch (S3Exception ex) {
            if (ex.statusCode() != 404) {
                throw ex;
            }
            createBucket();
        }
    }

    private void createBucket() {
        try {
            s3Client.createBucket(
                    CreateBucketRequest.builder().bucket(properties.bucket()).build());
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException alreadyOwned) {
            // 并发建桶视为成功。
        }
    }

    @Override
    @PreDestroy
    public void close() {
        presigner.close();
        internalPresigner.close();
        s3Client.close();
        httpClient.close();
    }

    @Override
    public PresignedRequest presignPut(String objectKey, String contentType, String sha256Hex) {
        return presignPutWith(presigner, objectKey, contentType, sha256Hex);
    }

    private PresignedRequest presignPutWith(
            S3Presigner targetPresigner, String objectKey, String contentType, String sha256Hex) {
        requireValidObjectKey(objectKey);
        if (contentType == null || contentType.isBlank()) {
            throw new IllegalArgumentException("contentType must not be blank");
        }
        String base64Sha256 = Base64.getEncoder().encodeToString(decodeSha256Hex(sha256Hex));
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(properties.bucket())
                .key(objectKey)
                .contentType(contentType)
                .checksumSHA256(base64Sha256)
                .build();
        PresignedPutObjectRequest presigned = targetPresigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(properties.uploadUrlTtl())
                .putObjectRequest(putObjectRequest)
                .build());
        // 客户端自动携带 Host 且禁止脚本 setRequestHeader("Host")，签名头必须剔除 host。
        return new PresignedRequest(
                "PUT",
                presigned.url().toString(),
                flattenSignedHeaders(presigned.signedHeaders()),
                presigned.expiration());
    }

    @Override
    public PresignedRequest presignGet(String objectKey) {
        return presignGetWith(presigner, objectKey);
    }

    @Override
    public PresignedRequest presignGetInternal(String objectKey) {
        return presignGetWith(internalPresignerForWorkspace(), objectKey);
    }

    @Override
    public PresignedRequest presignPutInternal(String objectKey, String contentType, String sha256Hex) {
        return presignPutWith(internalPresignerForWorkspace(), objectKey, contentType, sha256Hex);
    }

    /**
     * 容器内 Worker 的预签名端点选择：仅做词法回环判断（绝不触发 DNS 解析）。若浏览器可达的
     * {@code publicEndpoint} 本身是局域网 IP 或公网域名，则容器内 Worker 也能直接复用同一 Host 签名。
     */
    private S3Presigner internalPresignerForWorkspace() {
        return isLoopbackHost(properties.publicEndpoint().getHost()) ? internalPresigner : presigner;
    }

    static boolean isLoopbackHost(String rawHost) {
        if (rawHost == null) {
            return true;
        }
        String host = rawHost.strip().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        return host.isEmpty()
                || "localhost".equals(host)
                || host.endsWith(".localhost")
                || "::1".equals(host)
                || "0:0:0:0:0:0:0:1".equals(host)
                || host.startsWith("127.");
    }

    private PresignedRequest presignGetWith(S3Presigner targetPresigner, String objectKey) {
        requireValidObjectKey(objectKey);
        PresignedGetObjectRequest presigned = targetPresigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(properties.readUrlTtl())
                .getObjectRequest(GetObjectRequest.builder()
                        .bucket(properties.bucket())
                        .key(objectKey)
                        .build())
                .build());
        return new PresignedRequest(
                "GET",
                presigned.url().toString(),
                flattenSignedHeaders(presigned.signedHeaders()),
                presigned.expiration());
    }

    private S3Presigner buildPresigner(java.net.URI endpoint) {
        return S3Presigner.builder()
                .endpointOverride(endpoint)
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(properties.pathStyleAccess())
                        .checksumValidationEnabled(false)
                        .build())
                .build();
    }

    @Override
    public Optional<ObjectInfo> inspect(String objectKey) {
        requireValidObjectKey(objectKey);
        try {
            HeadObjectResponse response = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(objectKey)
                    .checksumMode(ChecksumMode.ENABLED)
                    .build());
            return Optional.of(
                    new ObjectInfo(response.contentLength(), response.contentType(), toHex(response.checksumSHA256())));
        } catch (NoSuchKeyException missing) {
            return Optional.empty();
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    @Override
    public byte[] readHeader(String objectKey) {
        requireValidObjectKey(objectKey);
        try (ResponseInputStream<GetObjectResponse> stream = s3Client.getObject(
                GetObjectRequest.builder()
                        .bucket(properties.bucket())
                        .key(objectKey)
                        .range("bytes=0-" + (HEADER_INSPECT_BYTES - 1))
                        .build(),
                ResponseTransformer.toInputStream())) {
            return stream.readNBytes(HEADER_INSPECT_BYTES);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException("Failed to read object header bytes: " + objectKey, ex);
        } catch (S3Exception ex) {
            // 空对象 Range 不可满足（416）：对象本身存在，头部字节为零。
            if (ex.statusCode() == 416) {
                return new byte[0];
            }
            throw ex;
        }
    }

    @Override
    public void delete(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(objectKey)
                    .build());
        } catch (NoSuchKeyException missing) {
            // 幂等删除：目标不存在视为成功。
        } catch (S3Exception ex) {
            if (ex.statusCode() != 404) {
                throw ex;
            }
        }
    }

    private static Map<String, String> flattenSignedHeaders(Map<String, java.util.List<String>> signedHeaders) {
        Map<String, String> flattened = new LinkedHashMap<>();
        for (Map.Entry<String, java.util.List<String>> entry : signedHeaders.entrySet()) {
            if ("host".equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            flattened.put(entry.getKey(), String.join(",", entry.getValue()));
        }
        return flattened;
    }

    private static void requireValidObjectKey(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new IllegalArgumentException("objectKey must not be blank");
        }
        if (objectKey.startsWith("/")) {
            throw new IllegalArgumentException("objectKey must not start with '/': " + objectKey);
        }
        if (objectKey.contains("..")) {
            throw new IllegalArgumentException("objectKey must not contain '..': " + objectKey);
        }
        for (int index = 0; index < objectKey.length(); index++) {
            char current = objectKey.charAt(index);
            if (Character.isWhitespace(current) || Character.isISOControl(current)) {
                throw new IllegalArgumentException("objectKey must not contain whitespace or control chars");
            }
        }
    }

    /** HEAD 回传的摘要按 S3 规范是 base64；统一转成 64 位小写十六进制，与库内声明值同形。 */
    private static String toHex(String base64Checksum) {
        if (base64Checksum == null || base64Checksum.isBlank()) {
            return null;
        }
        return java.util.HexFormat.of().formatHex(Base64.getDecoder().decode(base64Checksum));
    }

    private static byte[] decodeSha256Hex(String sha256Hex) {
        if (sha256Hex == null || !sha256Hex.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("sha256Hex must be 64 lowercase hex characters");
        }
        byte[] digest = new byte[32];
        for (int index = 0; index < digest.length; index++) {
            int high = Character.digit(sha256Hex.charAt(index * 2), 16);
            int low = Character.digit(sha256Hex.charAt(index * 2 + 1), 16);
            digest[index] = (byte) ((high << 4) | low);
        }
        return digest;
    }
}
