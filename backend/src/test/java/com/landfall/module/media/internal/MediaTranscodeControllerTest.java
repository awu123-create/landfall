package com.landfall.module.media.internal;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.landfall.common.exception.GlobalExceptionHandler;
import com.landfall.module.media.MediaTranscodeProperties;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MediaTranscodeControllerTest {

    private static final String TOKEN = "local-dev-token";
    private static final String CLAIM_PATH = "/api/v1/internal/media/jobs/claim";
    private static final String COMPLETE_PATH = "/api/v1/internal/media/jobs/{assetId}/complete";
    private static final String FAIL_PATH = "/api/v1/internal/media/jobs/{assetId}/fail";

    private MediaTranscodeService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(MediaTranscodeService.class);
        MediaTranscodeController controller =
                new MediaTranscodeController(new WorkerTokenGuard(properties(TOKEN)), service);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static MediaTranscodeProperties properties(String workerToken) {
        return new MediaTranscodeProperties(workerToken, 5, 3, 10, 65536);
    }

    @Test
    void claim_withoutWorkerToken_returns403WithCredentialError() throws Exception {
        mockMvc.perform(post(CLAIM_PATH))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));
        verify(service, never()).claim();
    }

    @Test
    void claim_withForgedToken_returns403() throws Exception {
        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, "forged-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));
    }

    @Test
    void claim_whenNoPendingJob_returns204WithoutBody() throws Exception {
        when(service.claim()).thenReturn(Optional.empty());

        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, TOKEN))
                .andExpect(status().isNoContent());

        verify(service).claim();
    }

    @Test
    void claim_whenJobClaimed_returnsSourceUrlAndStreamKey() throws Exception {
        UUID assetId = UUID.randomUUID();
        when(service.claim())
                .thenReturn(Optional.of(new TranscodeJobResp(
                        assetId,
                        "http://localhost:9000/landfall/media/" + assetId + "/original.mp4?X-Amz-Signature=abc",
                        "2026-12-17T06:00:00Z",
                        "media/" + assetId + "/stream.ts")));

        mockMvc.perform(post(CLAIM_PATH).header(WorkerTokenGuard.HEADER_NAME, TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assetId").value(assetId.toString()))
                .andExpect(jsonPath("$.sourceUrl").value(containsString("/original.mp4")))
                .andExpect(jsonPath("$.sourceExpiresAt").value("2026-12-17T06:00:00Z"))
                .andExpect(jsonPath("$.streamKey").value("media/" + assetId + "/stream.ts"));
    }

    @Test
    void uploadTarget_rejectsMalformedDigestBeforeIssuingUrl() throws Exception {
        UUID assetId = UUID.randomUUID();

        mockMvc.perform(post("/api/v1/internal/media/jobs/{assetId}/upload-target", assetId)
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sha256\":\"not-a-digest\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).presignStreamUpload(any(), any());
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
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playlist\":\"#EXTM3U\\n\",\"sizeBytes\":10,\"sha256\":\"not-a-digest\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void complete_withBlankPlaylist_returns400() throws Exception {
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playlist\":\"  \",\"sizeBytes\":10,\"sha256\":\"" + "a".repeat(64) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        verify(service, never()).complete(any(), any());
    }

    @Test
    void complete_withNonPositiveSize_returns400() throws Exception {
        mockMvc.perform(post(COMPLETE_PATH, UUID.randomUUID())
                        .header(WorkerTokenGuard.HEADER_NAME, TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playlist\":\"#EXTM3U\\n\",\"sizeBytes\":0,\"sha256\":\"" + "a".repeat(64) + "\"}"))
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
                        .content("{\"reason\":\"ffmpeg exited with 1\"}"))
                .andExpect(status().isNoContent());

        verify(service).fail(any(), any());
    }

    @Test
    void fail_withoutWorkerToken_returns403AndSkipsService() throws Exception {
        mockMvc.perform(post(FAIL_PATH, UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"boom\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        verify(service, never()).fail(any(), any());
    }

    private static String completeBody() {
        return "{\"playlist\":\"#EXTM3U\\n#EXT-X-ENDLIST\\n\",\"sizeBytes\":1024,\"sha256\":\"" + "a".repeat(64)
                + "\"}";
    }

    @Test
    void controllerIsHiddenFromOpenApiContract() {
        assertNotNull(
                MediaTranscodeController.class.getAnnotation(Hidden.class), "内部转码接口必须 @Hidden，否则 204 无响应体会击穿契约导出测试");
    }
}
