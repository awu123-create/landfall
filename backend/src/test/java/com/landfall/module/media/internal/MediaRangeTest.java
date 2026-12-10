package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MediaRangeTest {

    @ParameterizedTest(name = "{0} @ {1} -> {2}-{3}")
    @CsvSource({
        "bytes=0-99, 1000, 0, 99",
        "bytes=100-, 1000, 100, 999",
        "bytes=-100, 1000, 900, 999",
        "bytes=-2000, 1000, 0, 999",
        "bytes=900-2000, 1000, 900, 999",
        "bytes=999-999, 1000, 999, 999",
        "BYTES=0-0, 1, 0, 0",
        " bytes= 0 - 9 , 100, 0, 9"
    })
    void parse_resolvesSupportedSingleRange(String header, long totalSize, long expectedStart, long expectedEnd) {
        MediaRange range = MediaRange.parse(header, totalSize).orElseThrow();

        assertEquals(expectedStart, range.start());
        assertEquals(expectedEnd, range.end());
        assertEquals(totalSize, range.totalSize());
        assertEquals(expectedEnd - expectedStart + 1, range.length());
        assertEquals("bytes " + expectedStart + "-" + expectedEnd + "/" + totalSize, range.contentRangeHeader());
    }

    @Test
    void parse_returnsEmptyWhenHeaderAbsent() {
        assertTrue(MediaRange.parse(null, 1000).isEmpty());
        assertTrue(MediaRange.parse("  ", 1000).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "bytes=1000-",
                "bytes=2000-3000",
                "bytes=5-3",
                "bytes=-0",
                "bytes=abc-def",
                "items=0-1",
                "bytes=0-1,5-6",
                "bytes=",
                "bytes=--5"
            })
    void parse_rejectsUnsatisfiableRanges(String header) {
        BusinessException ex = assertThrows(BusinessException.class, () -> MediaRange.parse(header, 1000));
        assertEquals(ErrorCode.RANGE_NOT_SATISFIABLE, ex.getErrorCode());
    }

    @Test
    void parse_rejectsAnyRangeWhenFileIsEmpty() {
        BusinessException ex = assertThrows(BusinessException.class, () -> MediaRange.parse("bytes=0-0", 0));
        assertEquals(ErrorCode.RANGE_NOT_SATISFIABLE, ex.getErrorCode());
    }
}
