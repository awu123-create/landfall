package com.landfall.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkerConfigTest {

    @Test
    void from_emptyEnv_usesSafeDefaults() {
        WorkerConfig config = WorkerConfig.from(Map.of());

        assertEquals("http://backend:8080", config.backendUrl());
        assertEquals("", config.workerToken());
        assertEquals(15, config.pollWaitSeconds());
        assertEquals(60, config.httpTimeoutSeconds());
        assertEquals("ffmpeg", config.ffmpegBin());
        assertEquals("ffprobe", config.ffprobeBin());
        assertEquals(120, config.ffmpegTimeoutSeconds());
        assertEquals(6, config.hlsSegmentSeconds());
        assertEquals("/tmp/media-worker", config.workDir());
        assertEquals(65536, config.maxPlaylistBytes());
    }

    @Test
    void from_overridesAndTrimsValues() {
        WorkerConfig config = WorkerConfig.from(Map.of(
                "BACKEND_URL", " http://localhost:8080/ ",
                "MEDIA_WORKER_TOKEN", "  secret-token  ",
                "POLL_WAIT_SECONDS", "5",
                "HTTP_TIMEOUT_SECONDS", "30",
                "FFMPEG_BIN", " /usr/bin/ffmpeg ",
                "FFPROBE_BIN", "/usr/bin/ffprobe",
                "FFMPEG_TIMEOUT_SECONDS", "90",
                "HLS_SEGMENT_SECONDS", "4",
                "WORK_DIR", "/var/tmp/media-worker",
                "MAX_PLAYLIST_BYTES", "32768"));

        assertEquals("http://localhost:8080", config.backendUrl());
        assertEquals("secret-token", config.workerToken());
        assertEquals(5, config.pollWaitSeconds());
        assertEquals(30, config.httpTimeoutSeconds());
        assertEquals("/usr/bin/ffmpeg", config.ffmpegBin());
        assertEquals("/usr/bin/ffprobe", config.ffprobeBin());
        assertEquals(90, config.ffmpegTimeoutSeconds());
        assertEquals(4, config.hlsSegmentSeconds());
        assertEquals("/var/tmp/media-worker", config.workDir());
        assertEquals(32768, config.maxPlaylistBytes());
    }

    @Test
    void from_clampsPollWaitSecondsIntoZeroToFifteen() {
        assertEquals(15, WorkerConfig.from(Map.of("POLL_WAIT_SECONDS", "99")).pollWaitSeconds());
        assertEquals(0, WorkerConfig.from(Map.of("POLL_WAIT_SECONDS", "-5")).pollWaitSeconds());
        assertEquals(
                15,
                WorkerConfig.from(Map.of("POLL_WAIT_SECONDS", "not-a-number")).pollWaitSeconds());
    }

    @Test
    void from_invalidNumericValuesFallBackToDefaults() {
        WorkerConfig config = WorkerConfig.from(Map.of(
                "HTTP_TIMEOUT_SECONDS", "0",
                "FFMPEG_TIMEOUT_SECONDS", "-1",
                "HLS_SEGMENT_SECONDS", "abc",
                "MAX_PLAYLIST_BYTES", "0"));

        assertEquals(60, config.httpTimeoutSeconds());
        assertEquals(120, config.ffmpegTimeoutSeconds());
        assertEquals(6, config.hlsSegmentSeconds());
        assertEquals(65536, config.maxPlaylistBytes());
    }
}
