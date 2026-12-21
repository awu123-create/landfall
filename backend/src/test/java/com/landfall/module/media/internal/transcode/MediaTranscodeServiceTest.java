package com.landfall.module.media.internal.transcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.storage.StorageAdapter;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 转码回报的纯校验层：文本不合规时必须在触达数据库与对象存储之前就被拒绝。 */
class MediaTranscodeServiceTest {

    private static final String DIGEST = "a".repeat(64);

    private JdbcTemplate jdbcTemplate;
    private StorageAdapter storageAdapter;
    private MediaTranscodeService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        storageAdapter = mock(StorageAdapter.class);
        service = new MediaTranscodeService(
                jdbcTemplate,
                storageAdapter,
                new MediaTranscodeProperties("local-token", "", 5, 3, 10, 64),
                new ObjectMapper());
    }

    @Test
    void complete_rejectsPlaylistLargerThanConfiguredLimit() {
        String playlist = "#EXTM3U\n" + "x".repeat(80);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.complete(
                        UUID.randomUUID(), new TranscodeCompleteReq(1, playlist, 100, DIGEST, 1.0d, 1, 1)));

        assertEquals(ErrorCode.MEDIA_PLAYLIST_TOO_LARGE, ex.getErrorCode());
        verifyNoInteractions(jdbcTemplate, storageAdapter);
    }

    @Test
    void complete_rejectsPlaylistWithoutExtm3uHeader() {
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.complete(
                        UUID.randomUUID(),
                        new TranscodeCompleteReq(1, "<html>error</html>", 100, DIGEST, null, null, null)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verifyNoInteractions(jdbcTemplate, storageAdapter);
    }

    @Test
    void complete_rejectsBlankPlaylist() {
        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.complete(
                        UUID.randomUUID(), new TranscodeCompleteReq(1, "   ", 100, DIGEST, null, null, null)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verifyNoInteractions(jdbcTemplate, storageAdapter);
    }
}
