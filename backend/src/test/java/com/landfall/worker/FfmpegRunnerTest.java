package com.landfall.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FfmpegRunnerTest {

    @Test
    void parseFfprobeJson_usesStreamFirstAndFormatDurationFallback() {
        String streamDurationJson =
                """
                {"streams":[{"width":1920,"height":1080,"duration":"12.5"}],"format":{"duration":"12.6"}}
                """;
        FfmpegRunner.ProbeResult withStreamDuration = FfmpegRunner.parseFfprobeJson(streamDurationJson);
        assertEquals(1920, withStreamDuration.width());
        assertEquals(1080, withStreamDuration.height());
        assertEquals(12.5, withStreamDuration.durationSeconds());

        String formatDurationJson =
                """
                {"streams":[{"width":640,"height":360}],"format":{"duration":"8.25"}}
                """;
        FfmpegRunner.ProbeResult withFormatDuration = FfmpegRunner.parseProbeJson(formatDurationJson);
        assertEquals(640, withFormatDuration.width());
        assertEquals(360, withFormatDuration.height());
        assertEquals(8.25, withFormatDuration.durationSeconds());
    }

    @Test
    void parseFfprobeJson_swapsDimensionsForQuarterTurnRotation() {
        String rotated =
                """
                {"streams":[{"width":1920,"height":1080,"duration":"6.0",
                  "side_data_list":[{"rotation":-90}]}],"format":{}}
                """;

        FfmpegRunner.ProbeResult result = FfmpegRunner.parseFfprobeJson(rotated);

        assertEquals(1080, result.width());
        assertEquals(1920, result.height());
        assertEquals(6.0, result.durationSeconds());
    }

    @Test
    void parseFfprobeJson_rejectsMissingOrInvalidFields() {
        assertThrows(IllegalArgumentException.class, () -> FfmpegRunner.parseFfprobeJson(""));
        assertThrows(IllegalArgumentException.class, () -> FfmpegRunner.parseFfprobeJson("not-json"));
        assertThrows(
                IllegalArgumentException.class,
                () -> FfmpegRunner.parseFfprobeJson("{\"streams\":[],\"format\":{\"duration\":\"1\"}}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> FfmpegRunner.parseFfprobeJson(
                        "{\"streams\":[{\"width\":0,\"height\":10}],\"format\":{\"duration\":\"1\"}}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> FfmpegRunner.parseFfprobeJson("{\"streams\":[{\"width\":10,\"height\":10}],\"format\":{}}"));
    }

    @Test
    void killActiveProcess_killsProcessAndItsDescendants(@TempDir Path tempDir) throws Exception {
        Path script = tempDir.resolve("fake-ffmpeg.sh");
        Files.writeString(
                script,
                """
                #!/bin/sh
                echo $$ > parent.pid
                sleep 60 &
                echo $! > child.pid
                wait
                """,
                StandardCharsets.UTF_8);
        assertTrue(script.toFile().setExecutable(true));
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(outDir);
        FfmpegRunner runner = new FfmpegRunner(config(script.toString(), 30));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> future = pool.submit(() -> {
                runner.transcode(tempDir.resolve("input.mp4"), outDir);
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            Path childPidFile = outDir.resolve("child.pid");
            while (!Files.exists(childPidFile) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(Files.exists(childPidFile), "fake ffmpeg should start child process");
            long childPid = Long.parseLong(Files.readString(childPidFile).strip());
            assertTrue(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false));

            runner.killActiveProcess();
            try {
                future.get(5, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException expected) {
                // 强杀子进程后 ffmpeg 以非零状态退出，转码线程抛 IOException 属预期
            }

            long killDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean childAlive = true;
            while (System.nanoTime() < killDeadline) {
                childAlive =
                        ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false);
                if (!childAlive) {
                    break;
                }
                Thread.sleep(50);
            }
            assertFalse(childAlive, "子进程树必须被一并强杀");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void probe_ignoresStderrNoiseAndParsesStdoutJson(@TempDir Path tempDir) throws Exception {
        Path script = tempDir.resolve("fake-ffprobe.sh");
        Files.writeString(
                script,
                """
                #!/bin/sh
                echo "warning: noisy stderr line" >&2
                printf '%s' '{"streams":[{"width":1920,"height":1080,"duration":"6.0"}],"format":{}}'
                """,
                StandardCharsets.UTF_8);
        assertTrue(script.toFile().setExecutable(true));

        FfmpegRunner.ProbeResult result =
                new FfmpegRunner(config("ffmpeg", script.toString(), 30)).probe(tempDir.resolve("stream.ts"));

        assertEquals(1920, result.width());
        assertEquals(1080, result.height());
        assertEquals(6.0, result.durationSeconds());
    }

    @Test
    void probe_nonZeroExit_reportsOnlyTheTailOfStderrLog(@TempDir Path tempDir) throws Exception {
        Path script = tempDir.resolve("fake-ffprobe-fail.sh");
        Files.writeString(
                script,
                """
                #!/bin/sh
                i=0
                while [ $i -lt 2000 ]; do
                  echo "line-$i-padding-padding-padding-padding" >&2
                  i=$((i+1))
                done
                exit 1
                """,
                StandardCharsets.UTF_8);
        assertTrue(script.toFile().setExecutable(true));

        java.io.IOException ex =
                assertThrows(java.io.IOException.class, () -> new FfmpegRunner(config("ffmpeg", script.toString(), 30))
                        .probe(tempDir.resolve("stream.ts")));

        assertTrue(ex.getMessage().contains("ffprobe exited with code 1"));
        assertTrue(ex.getMessage().contains("line-1999"), "异常信息应带上 stderr 尾部");
        assertFalse(ex.getMessage().contains("line-0-padding"), "超过 8KB 的头部不应进异常信息");
    }

    private static WorkerConfig config(String ffmpegBin, int timeoutSeconds) {
        return config(ffmpegBin, "ffprobe", timeoutSeconds);
    }

    private static WorkerConfig config(String ffmpegBin, String ffprobeBin, int timeoutSeconds) {
        return new WorkerConfig(
                "http://localhost:8080", "token", 15, 10, ffmpegBin, ffprobeBin, timeoutSeconds, 6, "/tmp", 65536);
    }
}
