package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.StorageProperties;
import com.landfall.support.AbstractIntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class MediaUploadIT extends AbstractIntegrationTest {

    private static final String UPLOAD_PATH = "/api/v1/media/upload";
    private static final String CONFIG_PATH = "/api/v1/public/config/media";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final StorageProperties storageProperties;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaUploadIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            StorageProperties storageProperties) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageProperties = storageProperties;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            // media_assets.uploader_id 是 RESTRICT 外键，必须先删素材再删用户
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void uploadImage_persistsUnboundAssetWithThumbnailAndMetadata() throws Exception {
        UUID userId = registerUser("media_img_");
        String token = login(accountOf(userId));

        MvcResult result = mockMvc.perform(multipart(UPLOAD_PATH)
                        .file(jpeg("photo.jpg", 1600, 1200))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.mediaType").value("IMAGE"))
                .andExpect(jsonPath("$.data.playMode").value("IMAGE"))
                .andExpect(jsonPath("$.data.thumbUrl").isNotEmpty())
                .andExpect(jsonPath("$.data.width").value(1600))
                .andExpect(jsonPath("$.data.height").value(1200))
                .andReturn();

        String assetId = objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/assetId")
                .asText();
        Map<String, Object> row = queryAsset(assetId);
        assertNull(row.get("post_id"));
        assertEquals("IMAGE", row.get("media_type"));
        assertEquals("IMAGE", row.get("play_mode"));
        assertEquals("READY", row.get("transcode_status"));
        assertEquals("1600", row.get("width"));
        assertEquals(0, ((Number) row.get("sort_order")).intValue());
    }

    @Test
    void uploadVideo_fallsBackToHttpRangeMode() throws Exception {
        UUID userId = registerUser("media_vid_");
        String token = login(accountOf(userId));

        MvcResult result = mockMvc.perform(multipart(UPLOAD_PATH)
                        .file(new MockMultipartFile("file", "clip.mp4", "video/mp4", mp4Header()))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mediaType").value("VIDEO"))
                .andExpect(jsonPath("$.data.playMode").value("RANGE"))
                .andExpect(jsonPath("$.data.thumbUrl").doesNotExist())
                .andExpect(jsonPath("$.data.coverUrl").doesNotExist())
                .andReturn();

        String assetId = objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/assetId")
                .asText();
        Map<String, Object> row = queryAsset(assetId);
        assertNull(row.get("post_id"));
        assertEquals("VIDEO", row.get("media_type"));
        assertEquals("RANGE", row.get("play_mode"));
        assertEquals("FALLBACK_READY", row.get("transcode_status"));
        assertNull(row.get("hls_url"));
    }

    @Test
    void upload_rejectsFakeJpegByMagicNumber() throws Exception {
        UUID userId = registerUser("media_fake_");
        String token = login(accountOf(userId));

        mockMvc.perform(multipart(UPLOAD_PATH)
                        .file(new MockMultipartFile("file", "fake.jpg", "image/jpeg", "not an image".getBytes()))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30104));
    }

    @Test
    void upload_rejectsUnsupportedExtension() throws Exception {
        UUID userId = registerUser("media_gif_");
        String token = login(accountOf(userId));

        mockMvc.perform(multipart(UPLOAD_PATH)
                        .file(new MockMultipartFile("file", "anim.gif", "image/gif", jpegBytes(10, 10)))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30103));
    }

    @Test
    void upload_requiresLogin() throws Exception {
        mockMvc.perform(multipart(UPLOAD_PATH).file(jpeg("photo.jpg", 20, 20)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
    }

    @Test
    void publicUploadConfig_isReadableByGuest() throws Exception {
        mockMvc.perform(get(CONFIG_PATH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.maxImagesPerPost").value(9))
                .andExpect(jsonPath("$.data.maxVideoDurationSeconds").value(60))
                .andExpect(jsonPath("$.data.allowedImageTypes[0]").value("image/jpeg"))
                .andExpect(jsonPath("$.data.allowedVideoTypes[0]").value("video/mp4"));
    }

    @Test
    void upload_rejectsHugePixelHeaderAndLeavesNoResidue() throws Exception {
        UUID userId = registerUser("media_huge_");
        String token = login(accountOf(userId));
        long filesBefore = countStoredFiles();

        mockMvc.perform(multipart(UPLOAD_PATH)
                        .file(new MockMultipartFile(
                                "file", "huge.png", "image/png", TestPngs.pngWithDimensions(20000, 20000)))
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30102));

        assertEquals(filesBefore, countStoredFiles(), "像素超限被拒后不得残留任何磁盘文件");
        Integer assetRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_assets WHERE uploader_id = ?", Integer.class, userId);
        assertEquals(0, assetRows, "像素超限被拒后不得落库素材记录");
    }

    private long countStoredFiles() throws Exception {
        Path root = storageProperties.localPath().toAbsolutePath().normalize();
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).count();
        }
    }

    private Map<String, Object> queryAsset(String assetId) {
        return jdbcTemplate.queryForMap(
                """
                SELECT post_id, media_type, play_mode, transcode_status, hls_url, sort_order,
                       metadata ->> 'width' AS width
                FROM media_assets
                WHERE id = ?::uuid
                """,
                assetId);
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", username, "email", email, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private static MockMultipartFile jpeg(String filename, int width, int height) throws Exception {
        return new MockMultipartFile("file", filename, "image/jpeg", jpegBytes(width, height));
    }

    private static byte[] jpegBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", buffer);
        return buffer.toByteArray();
    }

    private static byte[] mp4Header() {
        return new byte[] {
            0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D, 0x00, 0x00, 0x02, 0x00
        };
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
