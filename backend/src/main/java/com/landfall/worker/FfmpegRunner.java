package com.landfall.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FFmpeg / FFprobe 进程封装（纯 JDK + Jackson）：HLS 单文件转码、旋转扶正元数据解析与整棵子进程树强杀。
 */
public class FfmpegRunner {

    private static final Logger log = LoggerFactory.getLogger(FfmpegRunner.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 失败时只带日志尾部，避免长任务把整份日志读进堆。 */
    private static final int LOG_TAIL_BYTES = 8 * 1024;

    private final WorkerConfig config;
    private final AtomicReference<Process> activeProcess = new AtomicReference<>();

    public FfmpegRunner(WorkerConfig config) {
        this.config = config;
    }

    /** 用 FFmpeg 把 source 转码为单文件 HLS（stream.m3u8 + stream.ts）并写入 outputDir，返回生成的 m3u8 路径。 */
    public Path transcode(Path source, Path outputDir) throws IOException, InterruptedException {
        Files.createDirectories(outputDir);
        Files.deleteIfExists(outputDir.resolve("stream.m3u8"));
        Files.deleteIfExists(outputDir.resolve("stream.ts"));
        Path logFile = outputDir.resolve("ffmpeg.log");

        List<String> command = new ArrayList<>();
        command.add(config.ffmpegBin());
        command.add("-nostdin");
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-y");
        command.add("-i");
        command.add(source.toAbsolutePath().toString());
        command.add("-threads");
        command.add("2");
        command.add("-map");
        command.add("0:v:0");
        command.add("-map");
        command.add("0:a:0?");
        command.add("-vf");
        command.add("scale=trunc(iw/2)*2:trunc(ih/2)*2");
        command.add("-c:v");
        command.add("libx264");
        command.add("-preset");
        command.add("veryfast");
        command.add("-crf");
        command.add("23");
        command.add("-pix_fmt");
        command.add("yuv420p");
        command.add("-c:a");
        command.add("aac");
        command.add("-b:a");
        command.add("96k");
        command.add("-f");
        command.add("hls");
        command.add("-hls_time");
        command.add(String.valueOf(config.hlsSegmentSeconds()));
        command.add("-hls_playlist_type");
        command.add("vod");
        command.add("-hls_segment_type");
        command.add("mpegts");
        command.add("-hls_list_size");
        command.add("0");
        command.add("-hls_flags");
        command.add("single_file");
        command.add("-hls_segment_filename");
        command.add("stream.ts");
        command.add("stream.m3u8");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(outputDir.toFile());
        // ffmpeg 的日志只走 stderr（本命令已 -loglevel error），stdout 不承载任何数据：显式丢弃，
        // 不靠合并两流来「顺便」拿日志，避免某个版本往 stdout 写东西时污染日志文件。
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(logFile.toFile());

        Process process = builder.start();
        activeProcess.set(process);
        try {
            boolean finished = process.waitFor(config.ffmpegTimeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                destroyTree(process);
                throw new IOException(
                        "ffmpeg timed out after " + config.ffmpegTimeoutSeconds() + "s: " + readLogTail(logFile));
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new IOException("ffmpeg exited with code " + exitCode + ": " + readLogTail(logFile));
            }
        } catch (InterruptedException ex) {
            destroyTree(process);
            throw ex;
        } finally {
            activeProcess.compareAndSet(process, null);
            if (process.isAlive()) {
                destroyTree(process);
            }
        }
        Path playlist = outputDir.resolve("stream.m3u8");
        if (!Files.isRegularFile(playlist) || !Files.isRegularFile(outputDir.resolve("stream.ts"))) {
            throw new IOException("ffmpeg produced no HLS outputs in " + outputDir);
        }
        return playlist;
    }

    /** 对 stream.ts 运行 ffprobe，提取旋转扶正后的正整数宽高与正数时长。 */
    public ProbeResult probe(Path streamPath) throws IOException, InterruptedException {
        Path outputFile = Files.createTempFile("landfall-ffprobe-", ".json");
        Path errorFile = Files.createTempFile("landfall-ffprobe-", ".log");
        try {
            List<String> command = List.of(
                    config.ffprobeBin(),
                    "-v",
                    "error",
                    "-select_streams",
                    "v:0",
                    "-show_entries",
                    "stream=width,height,duration:format=duration",
                    "-of",
                    "json",
                    streamPath.toAbsolutePath().toString());
            ProcessBuilder builder = new ProcessBuilder(command);
            // stdout 是机读 JSON，stderr 是日志：两条流必须分开落盘，绝不合并。
            builder.redirectOutput(outputFile.toFile());
            builder.redirectError(errorFile.toFile());
            Process process = builder.start();
            activeProcess.set(process);
            try {
                boolean finished = process.waitFor(config.ffmpegTimeoutSeconds(), TimeUnit.SECONDS);
                if (!finished) {
                    destroyTree(process);
                    throw new IOException("ffprobe timed out after " + config.ffmpegTimeoutSeconds() + "s");
                }
                int exitCode = process.exitValue();
                if (exitCode != 0) {
                    throw new IOException("ffprobe exited with code " + exitCode + ": " + readLogTail(errorFile));
                }
            } catch (InterruptedException ex) {
                destroyTree(process);
                throw ex;
            } finally {
                activeProcess.compareAndSet(process, null);
                if (process.isAlive()) {
                    destroyTree(process);
                }
            }
            return parseFfprobeJson(Files.readString(outputFile, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(outputFile);
            Files.deleteIfExists(errorFile);
        }
    }

    public static ProbeResult parseFfprobeJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("ffprobe JSON is empty");
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode streams = root.path("streams");
            if (!streams.isArray() || streams.isEmpty()) {
                throw new IllegalArgumentException("ffprobe JSON has no video stream");
            }
            JsonNode stream = streams.get(0);
            int width = positiveInt(stream.path("width"), "width");
            int height = positiveInt(stream.path("height"), "height");
            if (isQuarterTurn(stream)) {
                int swapped = width;
                width = height;
                height = swapped;
            }
            double duration = positiveDouble(stream.path("duration"));
            if (!Double.isFinite(duration)) {
                duration = positiveDouble(root.path("format").path("duration"));
            }
            if (!Double.isFinite(duration)) {
                throw new IllegalArgumentException("ffprobe JSON has no positive duration");
            }
            return new ProbeResult(width, height, duration);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid ffprobe JSON", ex);
        }
    }

    public static ProbeResult parseProbeJson(String json) {
        return parseFfprobeJson(json);
    }

    /** 强杀当前活跃的 ffmpeg/ffprobe 子进程及其整棵子进程树。 */
    public void killActiveProcess() {
        Process process = activeProcess.getAndSet(null);
        if (process != null) {
            destroyTree(process);
        }
    }

    private static void destroyTree(Process process) {
        try {
            process.descendants().forEach(handle -> {
                try {
                    handle.destroyForcibly();
                } catch (RuntimeException ignored) {
                    // 子进程可能已先退出
                }
            });
        } catch (RuntimeException ignored) {
            // 忽略已退出的后代查询异常
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static int positiveInt(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            throw new IllegalArgumentException("ffprobe JSON missing " + field);
        }
        long value = node.asLong(0L);
        if (value <= 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("ffprobe JSON invalid " + field + ": " + node);
        }
        return (int) value;
    }

    private static double positiveDouble(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Double.NaN;
        }
        double value = node.asDouble(Double.NaN);
        return (Double.isFinite(value) && value > 0) ? value : Double.NaN;
    }

    private static boolean isQuarterTurn(JsonNode stream) {
        double rotation = 0d;
        JsonNode rotateTag = stream.path("tags").path("rotate");
        if (!rotateTag.isMissingNode() && !rotateTag.isNull()) {
            rotation = rotateTag.asDouble(0d);
        }
        JsonNode sideData = stream.path("side_data_list");
        if (sideData.isArray()) {
            for (JsonNode entry : sideData) {
                JsonNode rotationNode = entry.path("rotation");
                if (!rotationNode.isMissingNode() && !rotationNode.isNull()) {
                    rotation = rotationNode.asDouble(0d);
                    break;
                }
            }
        }
        long normalized = Math.round(Math.abs(rotation)) % 180L;
        return normalized == 90L;
    }

    private static String readLogTail(Path logFile) {
        if (!Files.isRegularFile(logFile)) {
            return "";
        }
        try (java.nio.channels.FileChannel channel =
                java.nio.channels.FileChannel.open(logFile, java.nio.file.StandardOpenOption.READ)) {
            long size = channel.size();
            int length = (int) Math.min(size, LOG_TAIL_BYTES);
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(length);
            channel.read(buffer, size - length);
            return new String(buffer.array(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.debug("Failed to read ffmpeg log {}", logFile, ex);
            return "";
        }
    }

    /** ffprobe 解析结果：旋转扶正后的宽高与时长（秒）。 */
    public record ProbeResult(int width, int height, double durationSeconds) {}
}
