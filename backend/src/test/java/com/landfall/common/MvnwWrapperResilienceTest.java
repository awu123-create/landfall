package com.landfall.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * 回归守护 {@code backend/mvnw} 发行版拉取重试：模拟 Maven Central 瞬时 503 抖动恢复与重试耗尽失败。
 */
@DisabledOnOs(OS.WINDOWS)
class MvnwWrapperResilienceTest {

    private static final Path MVNW_SCRIPT = Path.of("mvnw").toAbsolutePath();

    @Test
    void mvnwRecoversAfterTransientHttp503Failures(@TempDir Path tempM2) throws Exception {
        byte[] fakeMavenZip = buildFakeMavenDistributionZip(tempM2.resolve("fake-maven.zip"));
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            int attempt = requests.incrementAndGet();
            if (attempt <= 2) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, fakeMavenZip.length);
            exchange.getResponseBody().write(fakeMavenZip);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            ProcessResult result = runMvnw(tempM2, "http://127.0.0.1:" + port, 4);
            assertEquals(0, result.exitCode(), "Expected mvnw to recover on 3rd attempt, stderr=" + result.stderr());
            assertTrue(result.stdout().contains("FAKE_MVN_3_9_9_OK"), "stdout=" + result.stdout());
            assertTrue(requests.get() >= 3, "Expected at least 3 HTTP requests, got " + requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mvnwFailsCleanlyWhenAllRetryAttemptsAreExhausted(@TempDir Path tempM2) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            ProcessResult result = runMvnw(tempM2, "http://127.0.0.1:" + port, 2);
            assertNotEquals(0, result.exitCode(), "Expected mvnw to fail when all retries return 503");
            assertTrue(
                    result.stderr().contains("Failed to fetch")
                            && result.stderr().contains("after 2 attempts"),
                    "stderr=" + result.stderr());
            assertTrue(requests.get() >= 2, "Expected at least 2 HTTP requests, got " + requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static ProcessResult runMvnw(Path tempM2, String repoUrl, int maxRetries)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("sh", MVNW_SCRIPT.toString(), "--version");
        pb.directory(MVNW_SCRIPT.getParent().toFile());
        Map<String, String> env = pb.environment();
        env.put("MAVEN_USER_HOME", tempM2.toString());
        env.put("MVNW_REPOURL", repoUrl);
        env.put("MVNW_DOWNLOAD_RETRIES", Integer.toString(maxRetries));
        env.put("MVNW_DOWNLOAD_RETRY_DELAY", "0");
        Process process = pb.start();
        byte[] stdoutBytes = process.getInputStream().readAllBytes();
        byte[] stderrBytes = process.getErrorStream().readAllBytes();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "mvnw subprocess timed out");
        return new ProcessResult(
                process.exitValue(),
                new String(stdoutBytes, StandardCharsets.UTF_8),
                new String(stderrBytes, StandardCharsets.UTF_8));
    }

    private static byte[] buildFakeMavenDistributionZip(Path zipPath) throws IOException {
        try (FileSystem zipFs = FileSystems.newFileSystem(zipPath, Map.of("create", "true"))) {
            Path binDir = zipFs.getPath("apache-maven-3.9.9", "bin");
            Files.createDirectories(binDir);
            Path mvnScript = binDir.resolve("mvn");
            Files.writeString(mvnScript, "#!/bin/sh\necho FAKE_MVN_3_9_9_OK\n", StandardCharsets.UTF_8);
            Files.setAttribute(mvnScript, "zip:permissions", PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        byte[] bytes = Files.readAllBytes(zipPath);
        Files.delete(zipPath);
        return bytes;
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {}
}
