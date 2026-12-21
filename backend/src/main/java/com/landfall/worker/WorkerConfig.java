package com.landfall.worker;

import java.util.Map;

/**
 * media-worker 运行配置：全部来自环境变量，带安全默认值与边界钳位，纯 JDK 实现。
 */
public record WorkerConfig(
        String backendUrl,
        String workerToken,
        int pollWaitSeconds,
        int httpTimeoutSeconds,
        String ffmpegBin,
        String ffprobeBin,
        int ffmpegTimeoutSeconds,
        int hlsSegmentSeconds,
        String workDir,
        int maxPlaylistBytes) {

    private static final int MAX_POLL_WAIT_SECONDS = 15;

    public static WorkerConfig fromEnv() {
        return from(System.getenv());
    }

    public static WorkerConfig fromEnv(Map<String, String> env) {
        return from(env);
    }

    public static WorkerConfig from(Map<String, String> env) {
        String backendUrl = stringValue(env, "BACKEND_URL", "http://backend:8080");
        while (backendUrl.length() > 1 && backendUrl.endsWith("/")) {
            backendUrl = backendUrl.substring(0, backendUrl.length() - 1);
        }
        String workerToken = stringValue(env, "MEDIA_WORKER_TOKEN", "");
        int pollWaitSeconds =
                clamp(parsePositiveOrFallback(env, "POLL_WAIT_SECONDS", 15, false), 0, MAX_POLL_WAIT_SECONDS);
        int httpTimeoutSeconds = parsePositiveOrFallback(env, "HTTP_TIMEOUT_SECONDS", 60, true);
        String ffmpegBin = stringValue(env, "FFMPEG_BIN", "ffmpeg");
        String ffprobeBin = stringValue(env, "FFPROBE_BIN", "ffprobe");
        int ffmpegTimeoutSeconds = parsePositiveOrFallback(env, "FFMPEG_TIMEOUT_SECONDS", 120, true);
        int hlsSegmentSeconds = parsePositiveOrFallback(env, "HLS_SEGMENT_SECONDS", 6, true);
        String workDir = stringValue(env, "WORK_DIR", "/tmp/media-worker");
        int maxPlaylistBytes = parsePositiveOrFallback(env, "MAX_PLAYLIST_BYTES", 65536, true);
        return new WorkerConfig(
                backendUrl,
                workerToken,
                pollWaitSeconds,
                httpTimeoutSeconds,
                ffmpegBin,
                ffprobeBin,
                ffmpegTimeoutSeconds,
                hlsSegmentSeconds,
                workDir,
                maxPlaylistBytes);
    }

    private static String stringValue(Map<String, String> env, String key, String fallback) {
        String raw = env.get(key);
        if (raw == null) {
            return fallback;
        }
        String stripped = raw.strip();
        return stripped.isEmpty() ? fallback : stripped;
    }

    private static int parsePositiveOrFallback(
            Map<String, String> env, String key, int fallback, boolean requirePositive) {
        String raw = env.get(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.strip());
            if (requirePositive && parsed <= 0) {
                return fallback;
            }
            return parsed;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
