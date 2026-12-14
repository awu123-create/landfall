package com.landfall.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * 回归守护 {@code backend/mvnw} 发行版拉取重试、HTTP 429 备用镜像回退，以及 CI / Docker 构建镜像源与缓存隔离配置。
 */
@DisabledOnOs(OS.WINDOWS)
class MvnwWrapperResilienceTest {

    private static final Path BACKEND_ROOT = Path.of("").toAbsolutePath();
    private static final Path REPO_ROOT = BACKEND_ROOT.getParent();
    private static final Path MVNW_SCRIPT = BACKEND_ROOT.resolve("mvnw");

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
            ProcessResult result = runMvnw(tempM2, "http://127.0.0.1:" + port, "", 4);
            assertEquals(0, result.exitCode(), "Expected mvnw to recover on 3rd attempt, stderr=" + result.stderr());
            assertTrue(result.stdout().contains("FAKE_MVN_3_9_9_OK"), "stdout=" + result.stdout());
            assertTrue(requests.get() >= 3, "Expected at least 3 HTTP requests, got " + requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mvnwFallsBackToMirrorWhenPrimaryReturnsHttp429(@TempDir Path tempM2) throws Exception {
        byte[] fakeMavenZip = buildFakeMavenDistributionZip(tempM2.resolve("fake-maven.zip"));
        AtomicInteger primaryRequests = new AtomicInteger();
        AtomicInteger mirrorRequests = new AtomicInteger();

        HttpServer primary = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        primary.createContext("/", exchange -> {
            primaryRequests.incrementAndGet();
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });

        HttpServer mirror = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mirror.createContext("/", exchange -> {
            mirrorRequests.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, fakeMavenZip.length);
            exchange.getResponseBody().write(fakeMavenZip);
            exchange.close();
        });

        primary.start();
        mirror.start();
        try {
            String primaryUrl = "http://127.0.0.1:" + primary.getAddress().getPort();
            String mirrorUrl = "http://127.0.0.1:" + mirror.getAddress().getPort();
            ProcessResult result = runMvnw(tempM2, primaryUrl, mirrorUrl, 2);
            assertEquals(
                    0,
                    result.exitCode(),
                    "Expected mvnw to fall back to MVNW_FALLBACK_REPOURL on HTTP 429, stderr=" + result.stderr());
            assertTrue(result.stdout().contains("FAKE_MVN_3_9_9_OK"), "stdout=" + result.stdout());
            assertTrue(primaryRequests.get() >= 1, "Expected primary to be attempted first");
            assertEquals(1, mirrorRequests.get(), "Expected fallback mirror to serve distribution on first fallback");
        } finally {
            primary.stop(0);
            mirror.stop(0);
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
            ProcessResult result = runMvnw(tempM2, "http://127.0.0.1:" + port, "", 2);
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

    @Test
    void ciAndDockerBuildWireMavenCentralMirrorAndIsolateJobCaches() throws IOException {
        String ciYaml = Files.readString(REPO_ROOT.resolve(".github/workflows/ci.yml"), StandardCharsets.UTF_8);
        String composeYaml = Files.readString(REPO_ROOT.resolve("docker-compose.yml"), StandardCharsets.UTF_8);
        String dockerfile = Files.readString(BACKEND_ROOT.resolve("Dockerfile"), StandardCharsets.UTF_8);

        assertFalse(
                isCiAndDockerMirrorHealthy("jobs:\n  verify:\n    cache: maven\n", "services: {}\n", "RUN ./mvnw\n"),
                "Validator must reject unconfigured CI/Docker definitions");
        assertTrue(
                isCiAndDockerMirrorHealthy(ciYaml, composeYaml, dockerfile),
                "ci.yml, docker-compose.yml, and backend/Dockerfile must wire MVNW_REPOURL + MAVEN_MIRROR_URL "
                        + "and avoid shared setup-java cache poisoning across verify and integration-test jobs");
    }

    private static boolean isCiAndDockerMirrorHealthy(String ciYaml, String composeYaml, String dockerfile) {
        boolean ciHasMirrorEnv = ciYaml.contains("MVNW_REPOURL:")
                && ciYaml.contains("MAVEN_MIRROR_URL:")
                && ciYaml.contains("maven-central.storage-download.googleapis.com/maven2")
                && ciYaml.contains("<mirrorOf>central</mirrorOf>");
        boolean ciAvoidsSharedSetupJavaCache = !ciYaml.contains("cache: maven")
                && ciYaml.contains("maven-repo-${{ runner.os }}-verify-")
                && ciYaml.contains("maven-repo-${{ runner.os }}-it-")
                && ciYaml.contains("maven-wrapper-${{ runner.os }}-gcs-");
        boolean composeForwardsArgs =
                composeYaml.contains("MVNW_REPOURL:") && composeYaml.contains("MAVEN_MIRROR_URL:");
        boolean dockerfileConfiguresMirror = dockerfile.contains("ARG MVNW_REPOURL")
                && dockerfile.contains("ARG MAVEN_MIRROR_URL")
                && dockerfile.contains("<mirrorOf>central</mirrorOf>");
        return ciHasMirrorEnv && ciAvoidsSharedSetupJavaCache && composeForwardsArgs && dockerfileConfiguresMirror;
    }

    private static ProcessResult runMvnw(Path tempM2, String repoUrl, String fallbackRepoUrl, int maxRetries)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("sh", MVNW_SCRIPT.toString(), "--version");
        pb.directory(MVNW_SCRIPT.getParent().toFile());
        Map<String, String> env = pb.environment();
        env.put("MAVEN_USER_HOME", tempM2.toString());
        env.put("MVNW_REPOURL", repoUrl);
        env.put("MVNW_FALLBACK_REPOURL", fallbackRepoUrl);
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
