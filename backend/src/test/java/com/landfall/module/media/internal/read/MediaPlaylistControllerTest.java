package com.landfall.module.media.internal.read;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.landfall.common.exception.GlobalExceptionHandler;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 播放列表端点的 HTTP 契约：签名优先、状态次之，响应体是改写后的 m3u8 文本，Cache-Control 按双 TTL 钳位。 */
class MediaPlaylistControllerTest {

    private static final UUID ASSET_ID = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final String SIGNATURE = "a".repeat(64);
    private static final String STREAM_KEY = "media/" + ASSET_ID + "/attempts/1/stream.ts";
    private static final String STREAM_URL = "https://minio.local/landfall/" + STREAM_KEY + "?X-Amz-Signature=abc";
    private static final String PLAYLIST =
            """
            #EXTM3U
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:2048@0
            stream.ts
            #EXT-X-ENDLIST
            """;

    private MediaPlaylistSigner signer;
    private MediaPlaylistService playlistService;
    private StorageAdapter storageAdapter;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        signer = mock(MediaPlaylistSigner.class);
        playlistService = mock(MediaPlaylistService.class);
        storageAdapter = mock(StorageAdapter.class);
        MediaPlaylistController controller = new MediaPlaylistController(signer, playlistService, storageAdapter);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void playlist_withValidSignature_returnsRewrittenM3u8() throws Exception {
        when(signer.isEnabled()).thenReturn(true);
        when(signer.verify(eq(ASSET_ID), anyLong(), eq(SIGNATURE))).thenReturn(true);
        when(signer.render(PLAYLIST, STREAM_URL)).thenReturn(PLAYLIST.replace("stream.ts", STREAM_URL));
        when(playlistService.findReadyPlaylist(ASSET_ID))
                .thenReturn(Optional.of(new MediaPlaylistService.ReadyPlaylist(STREAM_KEY, PLAYLIST)));
        when(storageAdapter.presignGet(STREAM_KEY))
                .thenReturn(new PresignedRequest(
                        "GET", STREAM_URL, Map.of(), Instant.now().plusSeconds(900)));

        MvcResult result = mockMvc.perform(get("/api/v1/public/media/{assetId}/index.m3u8", ASSET_ID)
                        .param("exp", String.valueOf(Instant.now().getEpochSecond() + 600))
                        .param("sig", SIGNATURE))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/vnd.apple.mpegurl"))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("Cache-Control", containsString("max-age=")))
                .andExpect(content().string(containsString("X-Amz-Signature=abc")))
                .andReturn();

        int maxAge = maxAgeOf(result);
        assertTrue(maxAge >= 590 && maxAge <= 600, "exp 与预签名有效期取小且扣 5s 安全余量，实际 max-age=" + maxAge);
    }

    @Test
    void playlist_clampsCacheControlByPresignedExpiry() throws Exception {
        when(signer.isEnabled()).thenReturn(true);
        when(signer.verify(eq(ASSET_ID), anyLong(), eq(SIGNATURE))).thenReturn(true);
        when(signer.render(PLAYLIST, STREAM_URL)).thenReturn(PLAYLIST.replace("stream.ts", STREAM_URL));
        when(playlistService.findReadyPlaylist(ASSET_ID))
                .thenReturn(Optional.of(new MediaPlaylistService.ReadyPlaylist(STREAM_KEY, PLAYLIST)));
        when(storageAdapter.presignGet(STREAM_KEY))
                .thenReturn(new PresignedRequest(
                        "GET", STREAM_URL, Map.of(), Instant.now().plusSeconds(120)));

        MvcResult result = mockMvc.perform(get("/api/v1/public/media/{assetId}/index.m3u8", ASSET_ID)
                        .param("exp", String.valueOf(Instant.now().getEpochSecond() + 600))
                        .param("sig", SIGNATURE))
                .andExpect(status().isOk())
                .andReturn();

        int maxAge = maxAgeOf(result);
        assertTrue(maxAge >= 110 && maxAge <= 120, "预签名有效期更短时应按 readUrlTtl - 5s 钳位，实际 max-age=" + maxAge);
    }

    @Test
    void playlist_withInvalidSignature_returns30116() throws Exception {
        when(signer.isEnabled()).thenReturn(true);
        when(signer.verify(eq(ASSET_ID), anyLong(), eq("b".repeat(64)))).thenReturn(false);

        mockMvc.perform(get("/api/v1/public/media/{assetId}/index.m3u8", ASSET_ID)
                        .param("exp", String.valueOf(Instant.now().getEpochSecond() + 600))
                        .param("sig", "b".repeat(64)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));
    }

    @Test
    void playlist_withoutSignature_returns30116() throws Exception {
        when(signer.isEnabled()).thenReturn(true);
        when(signer.verify(eq(ASSET_ID), any(), any())).thenReturn(false);

        mockMvc.perform(get("/api/v1/public/media/{assetId}/index.m3u8", ASSET_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));
    }

    @Test
    void playlist_whenAssetNotReady_returns30115() throws Exception {
        when(signer.isEnabled()).thenReturn(true);
        when(signer.verify(eq(ASSET_ID), anyLong(), eq(SIGNATURE))).thenReturn(true);
        when(playlistService.findReadyPlaylist(ASSET_ID)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/public/media/{assetId}/index.m3u8", ASSET_ID)
                        .param("exp", String.valueOf(Instant.now().getEpochSecond() + 600))
                        .param("sig", SIGNATURE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30115));
    }

    @Test
    void controllerIsHiddenFromOpenApiContract() {
        Hidden hidden = MediaPlaylistController.class.getAnnotation(Hidden.class);
        assertNotNull(hidden, "m3u8 文本响应无法满足 ApiResponse 信封契约，必须 @Hidden");
    }

    private static int maxAgeOf(MvcResult result) {
        String cacheControl = result.getResponse().getHeader("Cache-Control");
        assertNotNull(cacheControl);
        Matcher matcher = Pattern.compile("max-age=(\\d+)").matcher(cacheControl);
        assertTrue(matcher.find(), "缺少 max-age: " + cacheControl);
        return Integer.parseInt(matcher.group(1));
    }
}
