package com.landfall.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.module.media.TranscodeFailReq;
import com.landfall.module.media.TranscodeJobResp;
import com.landfall.module.media.TranscodeUploadTargetReq;
import com.landfall.module.media.TranscodeUploadTargetResp;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * media-worker 的纯 JDK {@link HttpClient} 客户端：长轮询领单、流式下载/上传文件、回报完成与失败。
 */
public class WorkerHttpClient {

    private static final String WORKER_TOKEN_HEADER = "X-Worker-Token";
    private static final String JOBS_PATH = "/api/v1/internal/media/jobs";
    private static final int STREAM_BUFFER_BYTES = 8192;
    /** 续租请求的独立超时上限：远小于默认 2 分钟租约，保证卡死时还能在租约内重试。 */
    private static final int RENEW_TIMEOUT_SECONDS = 10;

    private final WorkerConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WorkerHttpClient(WorkerConfig config) {
        this(
                config,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                        .build());
    }

    public WorkerHttpClient(WorkerConfig config, HttpClient httpClient) {
        this.config = config;
        this.httpClient = httpClient;
    }

    /** 长轮询领单：204 返回 empty，200 反序列化任务，其他状态码抛 {@link WorkerHttpException}。 */
    public Optional<TranscodeJobResp> claim(int waitSeconds) {
        long timeoutSeconds = Math.max(config.httpTimeoutSeconds(), (long) Math.max(0, waitSeconds) + 15L);
        String url = config.backendUrl() + JOBS_PATH + "/claim?waitSeconds=" + waitSeconds;
        HttpRequest request = baseRequest(url)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 204) {
            return Optional.empty();
        }
        if (response.statusCode() == 200) {
            return Optional.of(readJson(response.body(), TranscodeJobResp.class));
        }
        throw httpException(response);
    }

    /** 流式下载原片到本地文件，JVM 堆占用恒定。 */
    public void downloadToFile(String sourceUrl, Path inputPath) {
        try {
            Path parent = inputPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to create download directory for " + inputPath, ex);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(sourceUrl))
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .GET()
                .build();
        HttpResponse<Path> response = send(request, HttpResponse.BodyHandlers.ofFile(inputPath));
        if (response.statusCode() != 200) {
            try {
                Files.deleteIfExists(inputPath);
            } catch (IOException ignored) {
                // 清理失败不覆盖原始 HTTP 错误
            }
            throw new WorkerHttpException(response.statusCode(), "download failed: " + sourceUrl);
        }
    }

    /** 心跳续租：超时必须远小于租约时长，否则一次卡死的请求就会让租约在等待中过期。 */
    public void renewLease(UUID assetId, int attempt) {
        String url = config.backendUrl() + JOBS_PATH + "/" + assetId + "/renew?attempt=" + attempt;
        HttpRequest request = baseRequest(url)
                .timeout(Duration.ofSeconds(Math.min(Math.max(1, config.httpTimeoutSeconds()), RENEW_TIMEOUT_SECONDS)))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 204) {
            throw httpException(response);
        }
    }

    /** 申请当前世代的 stream.ts 直传凭证。 */
    public TranscodeUploadTargetResp requestUploadTarget(UUID assetId, int attempt, String sha256) {
        String url = config.backendUrl() + JOBS_PATH + "/" + assetId + "/upload-target";
        byte[] body = writeJson(new TranscodeUploadTargetReq(attempt, sha256));
        HttpRequest request = baseRequest(url)
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw httpException(response);
        }
        return readJson(response.body(), TranscodeUploadTargetResp.class);
    }

    /** 使用预签名 PUT 流式上传 stream.ts，自动跳过 HTTP 客户端受限的 Host / Content-Length 头。 */
    public void uploadFromFile(TranscodeUploadTargetResp target, Path segmentPath) {
        HttpRequest.BodyPublisher bodyPublisher;
        try {
            bodyPublisher = HttpRequest.BodyPublishers.ofFile(segmentPath);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to open stream file " + segmentPath, ex);
        }
        String method = target.method() == null || target.method().isBlank() ? "PUT" : target.method();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(target.url()))
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .method(method, bodyPublisher);
        if (target.headers() != null) {
            for (Map.Entry<String, String> header : target.headers().entrySet()) {
                String name = header.getKey();
                String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
                if ("host".equals(lower) || "content-length".equals(lower)) {
                    continue;
                }
                builder.header(name, header.getValue());
            }
        }
        HttpResponse<byte[]> response = send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw httpException(response);
        }
    }

    /** 回报转码成功（服务端 204）。 */
    public void reportComplete(UUID assetId, TranscodeCompleteReq req) {
        String url = config.backendUrl() + JOBS_PATH + "/" + assetId + "/complete";
        byte[] body = writeJson(req);
        HttpRequest request = baseRequest(url)
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw httpException(response);
        }
    }

    /** 回报转码失败（服务端 204）。 */
    public void reportFail(UUID assetId, TranscodeFailReq req) {
        String url = config.backendUrl() + JOBS_PATH + "/" + assetId + "/fail";
        byte[] body = writeJson(req);
        HttpRequest request = baseRequest(url)
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw httpException(response);
        }
    }

    /** 启动探活：仅 HTTP 200 视为健康。 */
    public boolean probeHealth() {
        HttpRequest request = HttpRequest.newBuilder(URI.create(config.backendUrl() + "/api/v1/public/health"))
                .timeout(Duration.ofSeconds(Math.max(1, config.httpTimeoutSeconds())))
                .GET()
                .build();
        try {
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() == 200;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 流式计算文件 SHA-256 小写十六进制摘要：8192 字节缓冲，JVM 堆占用 O(1)。 */
    public static String sha256Hex(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
                byte[] buffer = new byte[STREAM_BUFFER_BYTES];
                while (in.read(buffer) >= 0) {
                    // DigestInputStream 在读取时增量更新摘要，堆上只保留固定缓冲。
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to hash file " + file, ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private HttpRequest.Builder baseRequest(String url) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));
        String token = config.workerToken() == null ? "" : config.workerToken();
        return builder.header(WORKER_TOKEN_HEADER, token);
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return httpClient.send(request, handler);
        } catch (IOException ex) {
            throw new UncheckedIOException("HTTP request failed: " + request.uri(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP request interrupted: " + request.uri(), ex);
        }
    }

    private byte[] writeJson(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to serialize worker request", ex);
        }
    }

    private <T> T readJson(byte[] body, Class<T> type) {
        try {
            return objectMapper.readValue(body, type);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to parse backend response as " + type.getSimpleName(), ex);
        }
    }

    private static WorkerHttpException httpException(HttpResponse<?> response) {
        String body = "";
        if (response.body() instanceof byte[] bytes) {
            body = new String(bytes, StandardCharsets.UTF_8);
        }
        return new WorkerHttpException(response.statusCode(), body);
    }
}
