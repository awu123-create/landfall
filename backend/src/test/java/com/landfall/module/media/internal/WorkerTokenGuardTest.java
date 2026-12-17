package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.MediaTranscodeProperties;
import org.junit.jupiter.api.Test;

class WorkerTokenGuardTest {

    private static MediaTranscodeProperties properties(String workerToken) {
        return new MediaTranscodeProperties(workerToken, 5, 3, 10, 65536);
    }

    @Test
    void verify_rejectsEverythingWhenServerTokenUnconfigured() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("   "));

        BusinessException ex = assertThrows(BusinessException.class, () -> guard.verify("any-token"));

        assertEquals(ErrorCode.MEDIA_WORKER_UNAUTHORIZED, ex.getErrorCode());
    }

    @Test
    void verify_rejectsMissingHeader() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("local-dev-token"));

        BusinessException ex = assertThrows(BusinessException.class, () -> guard.verify(null));

        assertEquals(ErrorCode.MEDIA_WORKER_UNAUTHORIZED, ex.getErrorCode());
    }

    @Test
    void verify_rejectsBlankHeader() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("local-dev-token"));

        assertThrows(BusinessException.class, () -> guard.verify("  "));
    }

    @Test
    void verify_rejectsWrongToken() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("local-dev-token"));

        BusinessException ex = assertThrows(BusinessException.class, () -> guard.verify("forged-token"));

        assertEquals(ErrorCode.MEDIA_WORKER_UNAUTHORIZED, ex.getErrorCode());
    }

    @Test
    void verify_rejectsTokenDifferingOnlyByOneCharacter() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("local-dev-token"));

        assertThrows(BusinessException.class, () -> guard.verify("local-dev-toke"));
    }

    @Test
    void verify_acceptsMatchingToken() {
        WorkerTokenGuard guard = new WorkerTokenGuard(properties("local-dev-token"));

        assertDoesNotThrow(() -> guard.verify("local-dev-token"));
    }
}
