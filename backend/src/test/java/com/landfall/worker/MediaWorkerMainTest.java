package com.landfall.worker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** worker 编排层的可观测行为：租约续期判定与空领单退避。 */
class MediaWorkerMainTest {

    private static final String TOKEN = "worker-token";
    private static final UUID ASSET_ID = UUID.fromString("01900000-0000-7000-8000-00000000000a");

    private HttpServer server;
    private WorkerConfig config;
    private WorkerHttpClient client;

    @BeforeEach
    void setUp(@TempDir Path workDir) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        config = new WorkerConfig(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                TOKEN,
                15,
                10,
                "ffmpeg",
                "ffprobe",
                5,
                6,
                workDir.toString(),
                65536);
        client = new WorkerHttpClient(config);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void renewOnce_returnsTrueOnSuccess() {
        server.createContext("/api/v1/internal/media/jobs/" + ASSET_ID + "/renew", exchange -> send(exchange, 204, ""));

        assertTrue(MediaWorkerMain.renewOnce(client, ASSET_ID, 2));
    }

    @Test
    void renewOnce_returnsFalseWhenGenerationExpired() {
        server.createContext(
                "/api/v1/internal/media/jobs/" + ASSET_ID + "/renew",
                exchange -> send(exchange, 404, "{\"code\":30114}"));

        assertFalse(MediaWorkerMain.renewOnce(client, ASSET_ID, 2), "世代已变必须立刻放弃本地转码");
    }

    @Test
    void renewOnce_keepsGoingOnTransientServerError() {
        server.createContext(
                "/api/v1/internal/media/jobs/" + ASSET_ID + "/renew", exchange -> send(exchange, 500, "boom"));

        assertTrue(MediaWorkerMain.renewOnce(client, ASSET_ID, 2), "瞬时故障只告警，等下一拍重试");
    }

    @Test
    void idleClaim_backsOffInsteadOfHotLooping() throws Exception {
        AtomicInteger claims = new AtomicInteger();
        server.createContext("/api/v1/public/health", exchange -> send(exchange, 200, ""));
        server.createContext("/api/v1/internal/media/jobs/claim", exchange -> {
            claims.incrementAndGet();
            send(exchange, 204, "");
        });

        Thread runner = new Thread(() -> MediaWorkerMain.run(config, client, new FfmpegRunner(config)));
        runner.start();
        try {
            Thread.sleep(2500L);
        } finally {
            runner.interrupt();
            runner.join(5000L);
        }

        assertTrue(claims.get() >= 1, "至少应发起一次领单");
        assertTrue(claims.get() <= 5, "服务端立即回 204 时必须退避，实际领单次数: " + claims.get());
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (status == 204 || bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
