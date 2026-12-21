package com.landfall.module.media.internal.transcode;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.landfall.common.exception.GlobalExceptionHandler;
import com.landfall.module.media.TranscodeJobResp;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MediaTranscodeControllerTest {

    private static final String TOKEN = "local-dev-token";
    private static final String CLAIM_PATH = "/api/v1/internal/media/jobs/claim";
    private static final String COMPLETE_PATH = "/api/v1/internal/media/jobs/{assetId}/complete";
    private static final String RENEW_PATH = "/api/v1/internal/media/jobs/{assetId}/renew";
    private static final String FAIL_PATH = "/api/v1/internal/media/jobs/{assetId}/fail";

    private MediaTranscodeService service;
    private MediaTranscodeCoordinator coordinator;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(MediaTranscodeService.class);
        coordinator = mock(MediaTranscodeCoordinator.class);
        MediaTranscodeController controller =
                new MediaTranscodeController(new WorkerTokenGuard(properties(TOKEN)), service, coordinator);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static MediaTranscodeProperties properties(String workerToken) {
        return new MediaTranscodeProperties(workerToken, "", 5, 3, 10, 65536);
    }

    @Test
    void claim_withoutWorkerToken_returns403WithCredentialError() throws Exception {
        mockMvc.perform(post(CLAIM_PATH))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));
        verify(coordinator, never()).claim(anyInt());
    }

    @Test
    void claim_withForgedToken_returns403() throws Exception {
        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, "forged-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));
        verify(coordinator, never()).claim(anyInt());
    }

    @Test
    void claim_whenNoPendingJob_returns204WithoutBody() throws Exception {
        when(coordinator.claim(0)).thenReturn(ResponseEntity.noContent().build());

        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, TOKEN))
                .andExpect(status().isNoContent());

        verify(coordinator).claim(0);
    }

    @Test
    void claim_forwardsClampedWaitSeconds() throws Exception {
        when(coordinator.claim(15)).thenReturn(ResponseEntity.noContent().build());

        mockMvc.perform(post(CLAIM_PATH).param("waitSeconds", "15").header(WorkerTokenGuard.HEADER_NAME, TOKEN))
                .andExpect(status().isNoContent());

        verify(coordinator).claim(15);
    }

    @Test
    void claim_whenJobClaimed_returnsSourceUrlAndStreamKey() throws Exception {
        UUID assetId = UUID.randomUUID();
        int attempt = 2;
        when(coordinator.claim(0))
                .thenReturn(ResponseEntity.ok(new TranscodeJobResp(
                        assetId,
                        attempt,
                        "http://localhost:9000/landfall/media/" + assetId + "/original.mp4?X-Amz-Signature=abc",
                        "2026-12-17T06:00:00Z",
                        "media/" + assetId + "/attempts/" + attempt + "/stream.ts")));

        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assetId").value(assetId.toString()))
                .andExpect(jsonPath("$.attempt").value(attempt))
                .andExpect(jsonPath("$.sourceUrl").value(containsString("/original.mp4")))
                .andExpect(jsonPath("$.sourceExpiresAt").value("2026-12-17T06:00:00Z"))
                .andExpect(jsonPath("$.streamKey").value("media/" + assetId + "/attempts/2/stream.ts"));
    }

    @Test
    void uploadTarget_rejectsMalformedDigestBeforeIssuingUrl() throws Exception {
        UUID assetId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/internal/media/jobs/{assetId}/upload-target", assetId)
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\":1,\"sha256\":\"not-a-digest\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).presignStreamUpload(any(), anyInt(), any());
    }

    @Test
    void complete_whenValid_returns204() throws Exception {
        UUID assetId = UUID.randomUUID();

        mockMvc.perform(post(COMPLETE_PATH, assetId)
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody()))
                .andExpect(status().isNoContent());

        verify(service).complete(any(), any());
    }

    @Test
    void complete_withoutWorkerToken_returns403AndSkipsService() throws Exception {
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void complete_withMalformedDigest_returns400() throws Exception {
        mockMvc.perform(
                        post(COMPLETE_PATH, UUID.randomUUID())
                                .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"attempt\":1,\"playlist\":\"#EXTM3U\\n\",\"sizeBytes\":10,\"sha256\":\"not-a-digest\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void complete_withBlankPlaylist_returns400() throws Exception {
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\":1,\"playlist\":\"  \",\"sizeBytes\":10,\"sha256\":\"" + "a".repeat(64)
                                + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void complete_withNonPositiveSize_returns400() throws Exception {
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\":1,\"playlist\":\"#EXTM3U\\n\",\"sizeBytes\":0,\"sha256\":\""
                                + "a".repeat(64) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void fail_whenValid_returns204() throws Exception {
        UUID assetId = UUID.randomUUID();

        mockMvc.perform(post(FAIL_PATH, assetId)
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\":1,\"reason\":\"ffmpeg exited with 1\"}"))
                .andExpect(status().isNoContent());

        verify(service).fail(any(), any());
    }

    @Test
    void fail_withoutWorkerToken_returns403AndSkipsService() throws Exception {
        mockMvc.perform(post(FAIL_PATH, UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attempt\":1,\"reason\":\"boom\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        verify(service, never()).fail(any(), any());
    }

    private static String completeBody() {
        return "{\"attempt\":1,\"playlist\":\"#EXTM3U\\n#EXTINF:1.0,\\nstream.ts\\n#EXT-X-ENDLIST\\n\",\"sizeBytes\":1024,\"sha256\":\""
                + "a".repeat(64) + "\"}";
    }

    @Test
    void renew_withWorkerToken_returns204AndDelegates() throws Exception {
        UUID assetId = UUID.randomUUID();

        mockMvc.perform(post(RENEW_PATH, assetId).param("attempt", "2").header("X-Worker-Token", TOKEN))
                .andExpect(status().isNoContent());

        verify(service).renewLease(assetId, 2);
    }

    @Test
    void renew_withoutWorkerToken_returns403WithCredentialError() throws Exception {
        mockMvc.perform(post(RENEW_PATH, UUID.randomUUID()).param("attempt", "2"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        verify(service, never()).renewLease(any(), anyInt());
    }

    @Test
    void controllerIsHiddenFromOpenApiContract() {
        assertNotNull(
                MediaTranscodeController.class.getAnnotation(Hidden.class), "内部转码接口必须 @Hidden，否则 204 无响应体会击穿契约导出测试");
    }

    @Test
    void coordinatorContextClosed_drainsParkedDeferredResultsImmediatelyWith204() {
        when(service.claim()).thenReturn(java.util.Optional.empty());
        MediaTranscodeCoordinator coordinator = new MediaTranscodeCoordinator(service);

        Object parked = coordinator.claim(15);
        org.junit.jupiter.api.Assertions.assertInstanceOf(
                org.springframework.web.context.request.async.DeferredResult.class, parked);
        var deferred = (org.springframework.web.context.request.async.DeferredResult<?>) parked;
        org.junit.jupiter.api.Assertions.assertFalse(deferred.hasResult());
        org.junit.jupiter.api.Assertions.assertEquals(1, coordinator.pendingCount());

        coordinator.onContextClosed();

        org.junit.jupiter.api.Assertions.assertTrue(deferred.hasResult(), "ContextClosedEvent 应在 Tomcat 停机等待前立即排空");
        var entity = (org.springframework.http.ResponseEntity<?>) deferred.getResult();
        org.junit.jupiter.api.Assertions.assertNotNull(entity);
        org.junit.jupiter.api.Assertions.assertEquals(
                204, entity.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertEquals(0, coordinator.pendingCount());

        clearInvocations(service);
        Object afterShutdown = coordinator.claim(15);
        org.junit.jupiter.api.Assertions.assertInstanceOf(
                org.springframework.http.ResponseEntity.class, afterShutdown, "停机后新请求应直接同步返回 204");
        org.junit.jupiter.api.Assertions.assertEquals(
                204,
                ((org.springframework.http.ResponseEntity<?>) afterShutdown)
                        .getStatusCode()
                        .value());
        // 停机排空期间不得再查库
        verifyNoInteractions(service);
    }

    @Test
    void coordinatorAtCapacity_rejectsWithoutTouchingDatabase() {
        when(service.claim()).thenReturn(java.util.Optional.empty());
        MediaTranscodeCoordinator coordinator = new MediaTranscodeCoordinator(service);
        try {
            for (int index = 0; index < 32; index++) {
                coordinator.claim(15);
            }
            org.junit.jupiter.api.Assertions.assertEquals(32, coordinator.pendingCount(), "等待者应填满容量");

            clearInvocations(service);
            Object rejected = coordinator.claim(15);
            org.junit.jupiter.api.Assertions.assertInstanceOf(
                    org.springframework.http.ResponseEntity.class, rejected, "过载时应同步返回 204 而不是挂起");
            org.junit.jupiter.api.Assertions.assertEquals(
                    204,
                    ((org.springframework.http.ResponseEntity<?>) rejected)
                            .getStatusCode()
                            .value());
            // 过载拒绝不得先查库再拒绝
            verifyNoInteractions(service);
        } finally {
            coordinator.shutdown();
        }
    }
}
