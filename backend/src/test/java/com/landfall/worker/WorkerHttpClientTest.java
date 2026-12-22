package com.landfall.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.module.media.TranscodeFailReq;
import com.landfall.module.media.TranscodeJobResp;
import com.landfall.module.media.TranscodeUploadTargetResp;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkerHttpClientTest {

    private static final String TOKEN = "worker-token";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID ASSET_ID = UUID.fromString("01900000-0000-7000-8000-000000000009");

    private HttpServer server;
    private WorkerConfig config;
    private WorkerHttpClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        config = new WorkerConfig(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                TOKEN,
                15,
                10,
                "ffmpeg",
                "ffprobe",
                30,
                6,
                "/tmp/test-worker",
                65536);
        client = new WorkerHttpClient(config);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void claim_204ReturnsEmptyAndSendsWorkerTokenAndWaitSeconds() throws Exception {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> query = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        server.createContext("/api/v1/internal/media/jobs/claim", exchange -> {
            method.set(exchange.getRequestMethod());
            query.set(exchange.getRequestURI().getQuery());
            token.set(exchange.getRequestHeaders().getFirst("X-Worker-Token"));
            send(exchange, 204, "");
        });

        Optional<TranscodeJobResp> result = client.claim(15);

        assertTrue(result.isEmpty());
        assertEquals("POST", method.get());
        assertEquals("waitSeconds=15", query.get());
        assertEquals(TOKEN, token.get());
    }

    @Test
    void renewLease_204SucceedsAndSendsAttempt() {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> query = new AtomicReference<>();
        server.createContext("/api/v1/internal/media/jobs/" + ASSET_ID + "/renew", exchange -> {
            method.set(exchange.getRequestMethod());
            query.set(exchange.getRequestURI().getQuery());
            send(exchange, 204, "");
        });

        client.renewLease(ASSET_ID, 3);

        assertEquals("POST", method.get());
        assertEquals("attempt=3", query.get());
    }

    @Test
    void renewLease_404ThrowsStatusAwareException() {
        server.createContext(
                "/api/v1/internal/media/jobs/" + ASSET_ID + "/renew",
                exchange -> send(exchange, 404, "{\"code\":30114}"));

        WorkerHttpException ex = assertThrows(WorkerHttpException.class, () -> client.renewLease(ASSET_ID, 3));
        assertTrue(ex.isNotFound());
    }

    @Test
    void claim_200DeserializesGenerationJob() throws Exception {
        server.createContext("/api/v1/internal/media/jobs/claim", exchange -> {
            String body = MAPPER.writeValueAsString(new TranscodeJobResp(
                    ASSET_ID,
                    3,
                    "http://minio/source.mp4",
                    "2026-12-17T06:00:00Z",
                    "media/" + ASSET_ID + "/attempts/3/stream.ts"));
            send(exchange, 200, body);
        });

        TranscodeJobResp job = client.claim(0).orElseThrow();

        assertEquals(ASSET_ID, job.assetId());
        assertEquals(3, job.attempt());
        assertEquals("media/" + ASSET_ID + "/attempts/3/stream.ts", job.streamKey());
    }

    @Test
    void claim_404ThrowsStatusAwareException() {
        server.createContext("/api/v1/internal/media/jobs/claim", exchange -> send(exchange, 404, "{\"code\":30114}"));

        WorkerHttpException ex = assertThrows(WorkerHttpException.class, () -> client.claim(0));

        assertEquals(404, ex.statusCode());
        assertTrue(ex.isNotFound());
    }

    @Test
    void downloadToFile_streamsBodyToDisk(@TempDir Path tempDir) throws Exception {
        byte[] content = new byte[64 * 1024];
        for (int index = 0; index < content.length; index++) {
            content[index] = (byte) (index * 31);
        }
        server.createContext("/source.mp4", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "video/mp4");
            exchange.sendResponseHeaders(200, content.length);
            try (var out = exchange.getResponseBody()) {
                out.write(content);
            }
        });
        Path target = tempDir.resolve("nested/source.mp4");

        client.downloadToFile(config.backendUrl() + "/source.mp4", target);

        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void downloadToFile_non200ThrowsAndDeletesPartialFile(@TempDir Path tempDir) throws Exception {
        server.createContext("/missing.mp4", exchange -> send(exchange, 404, "not found"));
        Path target = tempDir.resolve("source.mp4");

        WorkerHttpException ex = assertThrows(
                WorkerHttpException.class, () -> client.downloadToFile(config.backendUrl() + "/missing.mp4", target));

        assertEquals(404, ex.statusCode());
        assertFalse(Files.exists(target));
    }

    @Test
    void requestUploadTargetThenUploadFromFile_skipsRestrictedHeaders(@TempDir Path tempDir) throws Exception {
        byte[] segment = "hls-segment-bytes".getBytes(StandardCharsets.UTF_8);
        Path segmentPath = tempDir.resolve("stream.ts");
        Files.write(segmentPath, segment);
        String segmentDigest = sha256Hex(segment);
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedContentType = new AtomicReference<>();
        AtomicReference<String> receivedMethod = new AtomicReference<>();
        AtomicReference<JsonNode> targetRequest = new AtomicReference<>();

        server.createContext("/api/v1/internal/media/jobs/" + ASSET_ID + "/upload-target", exchange -> {
            targetRequest.set(MAPPER.readTree(exchange.getRequestBody()));
            String url = config.backendUrl() + "/upload?target=1";
            Map<String, String> headers = new HashMap<>();
            headers.put("Host", "should-be-skipped");
            headers.put("Content-Length", "999999");
            headers.put("Content-Type", "video/mp2t");
            String body = MAPPER.writeValueAsString(new TranscodeUploadTargetResp(
                    "media/" + ASSET_ID + "/attempts/2/stream.ts", "PUT", url, headers, "2026-12-17T06:00:00Z"));
            send(exchange, 200, body);
        });
        server.createContext("/upload", exchange -> {
            receivedMethod.set(exchange.getRequestMethod());
            receivedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            send(exchange, 200, "");
        });

        TranscodeUploadTargetResp target = client.requestUploadTarget(ASSET_ID, 2, segmentDigest);
        client.uploadFromFile(target, segmentPath);

        assertEquals(2, targetRequest.get().path("attempt").asInt());
        assertEquals(segmentDigest, targetRequest.get().path("sha256").asText());
        assertEquals("PUT", receivedMethod.get());
        assertEquals("video/mp2t", receivedContentType.get());
        assertEquals(new String(segment, StandardCharsets.UTF_8), receivedBody.get());
    }

    @Test
    void uploadFromFile_non2xxThrowsStatusException(@TempDir Path tempDir) throws Exception {
        Path segmentPath = tempDir.resolve("stream.ts");
        Files.writeString(segmentPath, "x");
        server.createContext("/upload-fail", exchange -> send(exchange, 404, "gone"));
        TranscodeUploadTargetResp target = new TranscodeUploadTargetResp(
                "media/k", "PUT", config.backendUrl() + "/upload-fail", Map.of(), "2026-12-17T06:00:00Z");

        WorkerHttpException ex =
                assertThrows(WorkerHttpException.class, () -> client.uploadFromFile(target, segmentPath));

        assertEquals(404, ex.statusCode());
    }

    @Test
    void reportCompleteAndFail_postExpectedPayloads() throws Exception {
        AtomicReference<JsonNode> completeBody = new AtomicReference<>();
        AtomicReference<JsonNode> failBody = new AtomicReference<>();
        server.createContext("/api/v1/internal/media/jobs/" + ASSET_ID + "/complete", exchange -> {
            completeBody.set(MAPPER.readTree(exchange.getRequestBody()));
            send(exchange, 204, "");
        });
        server.createContext("/api/v1/internal/media/jobs/" + ASSET_ID + "/fail", exchange -> {
            failBody.set(MAPPER.readTree(exchange.getRequestBody()));
            send(exchange, 204, "");
        });
        String digest = "b".repeat(64);

        client.reportComplete(
                ASSET_ID,
                new TranscodeCompleteReq(4, "#EXTM3U\nstream.ts\n#EXT-X-ENDLIST\n", 2048, digest, 6.5, 1280, 720));
        client.reportFail(ASSET_ID, new TranscodeFailReq(4, "ffmpeg failed"));

        assertEquals(4, completeBody.get().path("attempt").asInt());
        assertEquals(2048, completeBody.get().path("sizeBytes").asLong());
        assertEquals(1280, completeBody.get().path("width").asInt());
        assertEquals(4, failBody.get().path("attempt").asInt());
        assertEquals("ffmpeg failed", failBody.get().path("reason").asText());
    }

    @Test
    void probeHealth_returnsTrueOnlyOn200() throws Exception {
        server.createContext("/api/v1/public/health", exchange -> send(exchange, 200, "{\"code\":0}"));
        assertTrue(client.probeHealth());

        server.removeContext("/api/v1/public/health");
        server.createContext("/api/v1/public/health", exchange -> send(exchange, 503, "down"));
        assertFalse(client.probeHealth());
    }

    @Test
    void sha256Hex_streamsFileAndMatchesDigest(@TempDir Path tempDir) throws Exception {
        byte[] content = new byte[200_000];
        new java.util.Random(7L).nextBytes(content);
        Path file = tempDir.resolve("large.bin");
        Files.write(file, content);

        String actual = WorkerHttpClient.sha256Hex(file);

        String expected =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        assertEquals(expected, actual);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (status != 204) {
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } else {
            exchange.close();
        }
    }

    private static String sha256Hex(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
