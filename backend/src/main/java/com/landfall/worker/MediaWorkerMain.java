package com.landfall.worker;

import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.module.media.TranscodeFailReq;
import com.landfall.module.media.TranscodeJobResp;
import com.landfall.module.media.TranscodeUploadTargetResp;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * media-worker 独立进程入口：纯 Java 21 + JDK HttpClient + FFmpeg，不启动 Spring、不接触数据库/Redis/对象存储 SDK。
 *
 * <p>退出码约定：{@code 2} = 未配置 {@code MEDIA_WORKER_TOKEN}；{@code 3} = 启动探活失败；正常停机返回 {@code 0}。
 */
public final class MediaWorkerMain {

    private static final Logger log = LoggerFactory.getLogger(MediaWorkerMain.class);
    private static final int HEALTH_MAX_ATTEMPTS = 30;
    private static final long HEALTH_RETRY_MILLIS = 2000L;
    private static final long HEARTBEAT_INTERVAL_MILLIS = 5000L;
    private static final int MAX_LOCAL_ATTEMPTS = 2;
    private static final long LOCAL_RETRY_DELAY_MILLIS = 2000L;
    private static final long IDLE_BACKOFF_MILLIS = 1000L;
    /** 租约心跳周期：必须显著小于服务端租约时长的三分之一（默认 2 分钟 → 20 秒一拍）。 */
    private static final long LEASE_RENEW_MILLIS = 20_000L;
    /** 任务收尾时等续租线程退出的上限：必须大于单次 renew 的 HTTP 超时（10 秒），确保不会跨任务误杀。 */
    private static final long LEASE_RENEW_JOIN_MILLIS = 15_000L;

    private static final long ERROR_BACKOFF_MILLIS = 2000L;
    private static final int MAX_ERROR_REASON_LENGTH = 500;

    private MediaWorkerMain() {}

    public static void main(String[] args) {
        int exitCode = run(WorkerConfig.fromEnv());
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public static int run(WorkerConfig config) {
        return run(config, new WorkerHttpClient(config), new FfmpegRunner(config));
    }

    public static int run(WorkerConfig config, WorkerHttpClient httpClient, FfmpegRunner ffmpegRunner) {
        if (config.workerToken() == null || config.workerToken().isBlank()) {
            log.error("MEDIA_WORKER_TOKEN 未配置，拒绝启动 media-worker");
            return 2;
        }
        if (!awaitHealthy(httpClient)) {
            log.error("后端健康检查失败（最多 {} 次），退出 media-worker", HEALTH_MAX_ATTEMPTS);
            return 3;
        }

        Path workDir = Path.of(config.workDir());
        try {
            Files.createDirectories(workDir);
        } catch (IOException ex) {
            log.error("无法创建 worker 工作目录 {}", workDir, ex);
            return 1;
        }

        AtomicBoolean running = new AtomicBoolean(true);
        Thread mainThread = Thread.currentThread();
        Thread shutdownHook = new Thread(
                () -> {
                    running.set(false);
                    mainThread.interrupt();
                    ffmpegRunner.killActiveProcess();
                },
                "media-worker-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        Thread heartbeat = startHeartbeat(workDir, running);

        try {
            while (running.get() && !Thread.currentThread().isInterrupted()) {
                try {
                    Optional<TranscodeJobResp> job = httpClient.claim(config.pollWaitSeconds());
                    if (job.isEmpty()) {
                        // 服务端可能立即回 204（停机排空 / 等待者已满），此时长轮询并没有替我们限速，
                        // 必须自己退避；唤醒路径走 200，不进这个分支，不影响 <1s 领单。
                        if (!sleepWhileRunning(running, IDLE_BACKOFF_MILLIS)) {
                            break;
                        }
                        continue;
                    }
                    processJob(config, httpClient, ffmpegRunner, job.get(), running);
                } catch (RuntimeException ex) {
                    log.warn("media-worker 轮询/处理异常: {}", ex.getMessage(), ex);
                    if (!sleepWhileRunning(running, ERROR_BACKOFF_MILLIS)) {
                        break;
                    }
                }
            }
        } finally {
            running.set(false);
            heartbeat.interrupt();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM 已处于停机流程中
            }
        }
        return 0;
    }

    private static boolean awaitHealthy(WorkerHttpClient httpClient) {
        for (int attempt = 1; attempt <= HEALTH_MAX_ATTEMPTS; attempt++) {
            if (httpClient.probeHealth()) {
                return true;
            }
            if (attempt < HEALTH_MAX_ATTEMPTS) {
                try {
                    Thread.sleep(HEALTH_RETRY_MILLIS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    private static Thread startHeartbeat(Path workDir, AtomicBoolean running) {
        Thread heartbeat = new Thread(
                () -> {
                    Path heartbeatFile = workDir.resolve("heartbeat");
                    while (running.get() && !Thread.currentThread().isInterrupted()) {
                        try {
                            Files.createDirectories(workDir);
                            Files.writeString(heartbeatFile, Instant.now().toString() + "\n", StandardCharsets.UTF_8);
                        } catch (IOException ex) {
                            log.warn("刷新 worker 心跳失败: {}", ex.getMessage());
                        }
                        try {
                            Thread.sleep(HEARTBEAT_INTERVAL_MILLIS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                },
                "media-worker-heartbeat");
        heartbeat.setDaemon(true);
        heartbeat.start();
        return heartbeat;
    }

    private static void processJob(
            WorkerConfig config,
            WorkerHttpClient httpClient,
            FfmpegRunner ffmpegRunner,
            TranscodeJobResp job,
            AtomicBoolean running) {
        AtomicBoolean leaseLost = new AtomicBoolean(false);
        AtomicBoolean jobActive = new AtomicBoolean(true);
        Thread renewal = startLeaseRenewal(
                httpClient, ffmpegRunner, job.assetId(), job.attempt(), running, leaseLost, jobActive);
        try {
            runLocalAttempts(config, httpClient, ffmpegRunner, job, running, leaseLost);
        } finally {
            // 顺序固定：先宣告任务结束，再中断并等续租线程退出。
            // FfmpegRunner 是全进程共享的，若不收敛，上一单迟到的 404 会强杀下一单正在跑的 FFmpeg。
            jobActive.set(false);
            renewal.interrupt();
            try {
                renewal.join(LEASE_RENEW_JOIN_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (renewal.isAlive()) {
                log.warn(
                        "续租线程未在 {}ms 内退出 assetId={} attempt={}", LEASE_RENEW_JOIN_MILLIS, job.assetId(), job.attempt());
            }
        }
    }

    /**
     * 续租一次；返回 {@code false} 表示世代已被别的 worker 领走（404），调用方必须立刻停止本地转码。
     * 瞬时故障（网络抖动、5xx）只告警并等下一拍，世代围栏仍会兜住正确性。
     */
    static boolean renewOnce(WorkerHttpClient httpClient, UUID assetId, int attempt) {
        try {
            httpClient.renewLease(assetId, attempt);
            return true;
        } catch (WorkerHttpException ex) {
            if (ex.isNotFound()) {
                return false;
            }
            log.warn("租约续期失败（下一拍重试）assetId={} attempt={} reason={}", assetId, attempt, ex.getMessage());
            return true;
        } catch (RuntimeException ex) {
            log.warn("租约续期异常（下一拍重试）assetId={} attempt={} reason={}", assetId, attempt, ex.getMessage());
            return true;
        }
    }

    private static Thread startLeaseRenewal(
            WorkerHttpClient httpClient,
            FfmpegRunner ffmpegRunner,
            UUID assetId,
            int attempt,
            AtomicBoolean running,
            AtomicBoolean leaseLost,
            AtomicBoolean jobActive) {
        Thread renewal = new Thread(
                () -> {
                    while (running.get()
                            && jobActive.get()
                            && !Thread.currentThread().isInterrupted()) {
                        if (!sleepWhileRunning(running, LEASE_RENEW_MILLIS)) {
                            return;
                        }
                        if (!jobActive.get() || Thread.currentThread().isInterrupted()) {
                            return;
                        }
                        if (!renewOnce(httpClient, assetId, attempt)) {
                            if (!jobActive.get()) {
                                // 任务已收尾：迟到的 404 属于正常竞态，绝不能去杀共享 FfmpegRunner 的当前进程。
                                return;
                            }
                            leaseLost.set(true);
                            log.warn("租约已被其它 worker 领走，立即中止本地转码 assetId={} attempt={}", assetId, attempt);
                            ffmpegRunner.killActiveProcess();
                            return;
                        }
                    }
                },
                "media-worker-lease-renew");
        renewal.setDaemon(true);
        renewal.start();
        return renewal;
    }

    private static void runLocalAttempts(
            WorkerConfig config,
            WorkerHttpClient httpClient,
            FfmpegRunner ffmpegRunner,
            TranscodeJobResp job,
            AtomicBoolean running,
            AtomicBoolean leaseLost) {
        UUID assetId = job.assetId();
        int attempt = job.attempt();
        String lastError = "unknown error";
        for (int localAttempt = 0; localAttempt < MAX_LOCAL_ATTEMPTS; localAttempt++) {
            if (!running.get() || Thread.currentThread().isInterrupted() || leaseLost.get()) {
                return;
            }
            Path attemptDir = null;
            try {
                Files.createDirectories(Path.of(config.workDir()));
                attemptDir = Files.createTempDirectory(
                        Path.of(config.workDir()), "job-" + assetId + "-attempt-" + attempt + "-");
                Path sourceFile = attemptDir.resolve("source.mp4");
                httpClient.downloadToFile(job.sourceUrl(), sourceFile);

                if (!running.get() || leaseLost.get()) {
                    return;
                }
                Path outputDir = attemptDir.resolve("out");
                Files.createDirectories(outputDir);
                ffmpegRunner.transcode(sourceFile, outputDir);

                Path streamPath = outputDir.resolve("stream.ts");
                Path playlistPath = outputDir.resolve("stream.m3u8");
                String playlist = Files.readString(playlistPath, StandardCharsets.UTF_8);
                if (playlist.getBytes(StandardCharsets.UTF_8).length > config.maxPlaylistBytes()) {
                    throw new IOException("HLS 播放列表超过大小上限 " + config.maxPlaylistBytes());
                }
                long sizeBytes = Files.size(streamPath);
                if (sizeBytes <= 0) {
                    throw new IOException("stream.ts 为空");
                }
                String sha256 = WorkerHttpClient.sha256Hex(streamPath);
                if (!running.get() || leaseLost.get()) {
                    return;
                }
                FfmpegRunner.ProbeResult probe = ffmpegRunner.probe(streamPath);
                if (!running.get() || leaseLost.get()) {
                    return;
                }

                TranscodeUploadTargetResp target = httpClient.requestUploadTarget(assetId, attempt, sha256);
                if (!job.streamKey().equals(target.key())) {
                    throw new IOException(
                            "服务端签发的切片对象 Key 与领单不一致: expected=" + job.streamKey() + ", actual=" + target.key());
                }
                httpClient.uploadFromFile(target, streamPath);
                httpClient.reportComplete(
                        assetId,
                        new TranscodeCompleteReq(
                                attempt,
                                playlist,
                                sizeBytes,
                                sha256,
                                probe.durationSeconds(),
                                probe.width(),
                                probe.height()));
                log.info(
                        "转码完成 assetId={} attempt={} sizeBytes={} probe={}x{}@{}s",
                        assetId,
                        attempt,
                        sizeBytes,
                        probe.width(),
                        probe.height(),
                        probe.durationSeconds());
                return;
            } catch (WorkerHttpException ex) {
                if (ex.statusCode() == 404) {
                    log.info("转码任务世代失效（404），立即放弃本次任务 assetId={} attempt={}", assetId, attempt);
                    return;
                }
                lastError = ex.getMessage();
                log.warn(
                        "转码本地尝试失败 assetId={} attempt={} localAttempt={} reason={}",
                        assetId,
                        attempt,
                        localAttempt + 1,
                        lastError);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                lastError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                log.warn(
                        "转码本地尝试失败 assetId={} attempt={} localAttempt={} reason={}",
                        assetId,
                        attempt,
                        localAttempt + 1,
                        lastError,
                        ex);
            } finally {
                deleteRecursively(attemptDir);
            }
            if (leaseLost.get()) {
                log.info("租约已失效，放弃本次任务且不回报失败 assetId={} attempt={}", assetId, attempt);
                return;
            }
            if (localAttempt + 1 < MAX_LOCAL_ATTEMPTS && !sleepWhileRunning(running, LOCAL_RETRY_DELAY_MILLIS)) {
                return;
            }
        }

        if (leaseLost.get()) {
            return;
        }
        try {
            httpClient.reportFail(assetId, new TranscodeFailReq(attempt, truncate(lastError)));
        } catch (WorkerHttpException ex) {
            if (ex.statusCode() != 404) {
                log.warn("回报转码失败异常 assetId={} attempt={} reason={}", assetId, attempt, ex.getMessage());
            }
        } catch (RuntimeException ex) {
            log.warn("回报转码失败异常 assetId={} attempt={} reason={}", assetId, attempt, ex.getMessage());
        }
    }

    private static boolean sleepWhileRunning(AtomicBoolean running, long millis) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                return true;
            }
            long sleepMillis = Math.max(1L, Math.min(100L, remainingNanos / 1_000_000L));
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不应阻断任务回报
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    private static String truncate(String reason) {
        String normalized = reason == null ? "" : reason.strip();
        return normalized.length() <= MAX_ERROR_REASON_LENGTH
                ? normalized
                : normalized.substring(0, MAX_ERROR_REASON_LENGTH);
    }
}
