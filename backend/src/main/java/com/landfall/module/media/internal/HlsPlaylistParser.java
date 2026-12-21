package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * 单文件 VOD HLS 播放列表的严格逐行白名单解析器与切片 URI 改写器。
 *
 * <p>只允许标准单文件 VOD 标签与精确 {@code stream.ts} URI 行：拒绝任何外部 URL、{@code URI=} 参数、
 * 密钥/地图/多码率/预告等可注入外部请求的标签，防止 m3u8 文本成为 SSRF 或外链载体。
 */
public final class HlsPlaylistParser {

    private static final String STREAM_URI = "stream.ts";
    private static final String END_LIST = "#EXT-X-ENDLIST";
    private static final List<String> FORBIDDEN_TAG_PREFIXES = List.of(
            "#EXT-X-KEY",
            "#EXT-X-MAP",
            "#EXT-X-SESSION-KEY",
            "#EXT-X-STREAM-INF",
            "#EXT-X-I-FRAME-STREAM-INF",
            "#EXT-X-MEDIA",
            "#EXT-X-PRELOAD-HINT",
            "#EXT-X-RENDITION-REPORT",
            "#EXT-X-DATERANGE");

    private HlsPlaylistParser() {}

    public static void validate(String playlist, int maxBytes) {
        if (playlist == null || playlist.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能为空");
        }
        if (playlist.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new BusinessException(ErrorCode.MEDIA_PLAYLIST_TOO_LARGE);
        }
        if (playlist.indexOf('\0') >= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能包含 NUL 字符");
        }
        for (int index = 0; index < playlist.length(); index++) {
            if (playlist.charAt(index) == '\r'
                    && (index + 1 >= playlist.length() || playlist.charAt(index + 1) != '\n')) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能包含孤立 CR 换行");
            }
        }

        String[] lines = splitLines(playlist);
        boolean foundHeader = false;
        boolean hasStreamUri = false;
        boolean hasEndList = false;
        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!foundHeader) {
                if (!"#EXTM3U".equals(line)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表第一条非空行必须是 #EXTM3U");
                }
                foundHeader = true;
                continue;
            }
            if (line.startsWith("#")) {
                String upper = line.toUpperCase(Locale.ROOT);
                if (upper.contains("URI=")) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表标签不得包含 URI= 参数");
                }
                for (String forbidden : FORBIDDEN_TAG_PREFIXES) {
                    if (upper.equals(forbidden) || upper.startsWith(forbidden + ":")) {
                        throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表包含禁止的标签: " + forbidden);
                    }
                }
                if (upper.startsWith("#EXT") && !isWhitelistedTag(line)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表包含未知 EXT 标签: " + line);
                }
                if (END_LIST.equals(line)) {
                    hasEndList = true;
                }
                continue;
            }
            if (!STREAM_URI.equals(line)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表 URI 行只允许精确的 stream.ts");
            }
            hasStreamUri = true;
        }
        if (!foundHeader) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表缺少 #EXTM3U");
        }
        if (!hasStreamUri) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表缺少 stream.ts 切片引用");
        }
        if (!hasEndList) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表缺少 #EXT-X-ENDLIST");
        }
    }

    public static String rewriteSegmentUri(String playlist, String streamUrl) {
        if (playlist == null || playlist.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能为空");
        }
        if (streamUrl == null || streamUrl.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "streamUrl 不能为空");
        }
        String[] lines = splitLines(playlist);
        StringBuilder rewritten = new StringBuilder(playlist.length() + streamUrl.length());
        for (int index = 0; index < lines.length; index++) {
            if (index > 0) {
                rewritten.append('\n');
            }
            String line = lines[index];
            if (STREAM_URI.equals(line.strip())) {
                rewritten.append(streamUrl);
            } else {
                rewritten.append(line);
            }
        }
        return rewritten.toString();
    }

    private static String[] splitLines(String playlist) {
        return playlist.split("\\r?\\n", -1);
    }

    private static boolean isWhitelistedTag(String line) {
        return "#EXTM3U".equals(line)
                || line.startsWith("#EXT-X-VERSION:")
                || line.startsWith("#EXT-X-TARGETDURATION:")
                || line.startsWith("#EXT-X-MEDIA-SEQUENCE:")
                || "#EXT-X-PLAYLIST-TYPE:VOD".equals(line)
                || "#EXT-X-INDEPENDENT-SEGMENTS".equals(line)
                || line.startsWith("#EXTINF:")
                || line.startsWith("#EXT-X-BYTERANGE:")
                || "#EXT-X-DISCONTINUITY".equals(line)
                || END_LIST.equals(line);
    }
}
