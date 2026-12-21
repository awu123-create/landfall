package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import org.junit.jupiter.api.Test;

class HlsPlaylistParserTest {

    private static final String STREAM_URL = "https://minio.test/landfall/stream.ts?X-Amz-Signature=abc";

    @Test
    void validateAndRewrite_acceptsMultiByteRangeSingleFilePlaylist() {
        String playlist =
                """
                #EXTM3U
                #EXT-X-VERSION:6
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:0
                #EXT-X-PLAYLIST-TYPE:VOD
                #EXT-X-INDEPENDENT-SEGMENTS
                #EXTINF:6.0,
                #EXT-X-BYTERANGE:2048@0
                stream.ts
                #EXTINF:6.0,
                #EXT-X-BYTERANGE:4096@2048
                stream.ts
                #EXT-X-ENDLIST
                """;

        HlsPlaylistParser.validate(playlist, 65536);
        String rewritten = HlsPlaylistParser.rewriteSegmentUri(playlist, STREAM_URL);

        assertTrue(rewritten.contains("#EXTINF:6.0,"));
        assertTrue(rewritten.contains("#EXT-X-BYTERANGE:2048@0"));
        assertEquals(2, rewritten.lines().filter(STREAM_URL::equals).count());
        assertTrue(!rewritten.lines().anyMatch(line -> line.strip().equals("stream.ts")));
    }

    @Test
    void rewrite_doesNotTouchExtinfTitleContainingStreamTs() {
        String playlist =
                """
                #EXTM3U
                #EXTINF:6.0,stream.ts
                stream.ts
                #EXT-X-ENDLIST
                """;

        HlsPlaylistParser.validate(playlist, 65536);
        String rewritten = HlsPlaylistParser.rewriteSegmentUri(playlist, STREAM_URL);

        assertTrue(rewritten.contains("#EXTINF:6.0,stream.ts"));
        assertTrue(rewritten.contains(STREAM_URL));
    }

    @Test
    void validate_rejectsForbiddenTagsAndUriParameters() {
        assertBadRequest("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\nstream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXT-X-MAP:URI=\"stream.ts\"\nstream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nstream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXT-X-MEDIA:TYPE=VIDEO\nstream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXTINF:6.0,\nhttp://evil.test/stream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXTINF:6.0,\n../secret.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXTINF:6.0,\nstream.ts?x=1\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXT-X-UNKNOWN:1\nstream.ts\n#EXT-X-ENDLIST\n");
    }

    @Test
    void validate_rejectsMissingHeaderEndlistOrStreamUri() {
        assertBadRequest("stream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\nstream.ts\n");
        assertBadRequest("#EXTM3U\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\n#EXTINF:6.0,\nstream.ts\n");
        assertBadRequest("#EXTM3U\0\nstream.ts\n#EXT-X-ENDLIST\n");
        assertBadRequest("#EXTM3U\rstream.ts\n#EXT-X-ENDLIST\n");
    }

    @Test
    void validate_rejectsOversizedPlaylistWith30117() {
        String playlist = "#EXTM3U\n" + "x".repeat(80);

        BusinessException ex = assertThrows(BusinessException.class, () -> HlsPlaylistParser.validate(playlist, 64));

        assertEquals(ErrorCode.MEDIA_PLAYLIST_TOO_LARGE, ex.getErrorCode());
    }

    private static void assertBadRequest(String playlist) {
        BusinessException ex = assertThrows(BusinessException.class, () -> HlsPlaylistParser.validate(playlist, 65536));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode(), ex.getMessage());
    }
}
