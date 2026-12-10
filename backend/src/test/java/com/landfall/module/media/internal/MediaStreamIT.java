package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
@TestPropertySource(properties = "landfall.storage.local-path=./target/it-uploads")
class MediaStreamIT extends AbstractIntegrationTest {

    private static final int VIDEO_SIZE = 1000;
    private static final String RANGE_TEMPLATE = "/api/v1/public/media/%s/raw";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaStreamIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void rawImage_returnsFullBodyWithAcceptRanges() throws Exception {
        String token = login(registerUser("stream_img_"));
        byte[] jpeg = jpegBytes(64, 48);
        String assetId = uploadImage(token, jpeg);

        MvcResult result = mockMvc.perform(get(RANGE_TEMPLATE.formatted(assetId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_JPEG_VALUE))
                .andReturn();

        assertEquals(jpeg.length, result.getResponse().getContentAsByteArray().length);
    }

    @Test
    void rawVideo_supportsRangeRequest() throws Exception {
        String token = login(registerUser("stream_vid_"));
        byte[] video = videoBytes();
        String assetId = uploadVideo(token, video);

        MvcResult result = mockMvc.perform(
                        get(RANGE_TEMPLATE.formatted(assetId)).header(HttpHeaders.RANGE, "bytes=0-99"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 0-99/" + VIDEO_SIZE))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, "100"))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andReturn();

        assertArrayEquals(
                Arrays.copyOfRange(video, 0, 100), result.getResponse().getContentAsByteArray());
    }

    @Test
    void rawVideo_supportsOpenEndedAndSuffixRanges() throws Exception {
        String token = login(registerUser("stream_open_"));
        String assetId = uploadVideo(token, videoBytes());
        String path = RANGE_TEMPLATE.formatted(assetId);

        mockMvc.perform(get(path).header(HttpHeaders.RANGE, "bytes=500-"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 500-999/" + VIDEO_SIZE))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, "500"));

        mockMvc.perform(get(path).header(HttpHeaders.RANGE, "bytes=-50"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 950-999/" + VIDEO_SIZE))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, "50"));
    }

    @Test
    void rawVideo_unsatisfiableRangeReturns416WithBusinessCode() throws Exception {
        String token = login(registerUser("stream_416_"));
        String assetId = uploadVideo(token, videoBytes());

        mockMvc.perform(get(RANGE_TEMPLATE.formatted(assetId)).header(HttpHeaders.RANGE, "bytes=1000-"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(jsonPath("$.code").value(30110));
    }

    @Test
    void thumb_returnsGeneratedJpeg() throws Exception {
        String token = login(registerUser("stream_thumb_"));
        String assetId = uploadImage(token, jpegBytes(1600, 1200));

        MvcResult result = mockMvc.perform(get("/api/v1/public/media/%s/thumb".formatted(assetId)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_JPEG_VALUE))
                .andReturn();

        BufferedImage thumbnail = ImageIO.read(
                new java.io.ByteArrayInputStream(result.getResponse().getContentAsByteArray()));
        assertEquals(640, Math.max(thumbnail.getWidth(), thumbnail.getHeight()));
    }

    @Test
    void cover_returns404WhenVideoHasNoExtractedFrame() throws Exception {
        String token = login(registerUser("stream_cover_"));
        String assetId = uploadVideo(token, videoBytes());

        mockMvc.perform(get("/api/v1/public/media/%s/cover".formatted(assetId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30111));
    }

    @Test
    void raw_unknownAssetReturns404WithBusinessCode() throws Exception {
        mockMvc.perform(get(RANGE_TEMPLATE.formatted(UuidV7Generator.generate())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30105));
    }

    private String uploadImage(String token, byte[] content) throws Exception {
        return upload(token, new MockMultipartFile("file", "photo.jpg", "image/jpeg", content));
    }

    private String uploadVideo(String token, byte[] content) throws Exception {
        return upload(token, new MockMultipartFile("file", "clip.mp4", "video/mp4", content));
    }

    private String upload(String token, MockMultipartFile file) throws Exception {
        MvcResult result = mockMvc.perform(
                        multipart("/api/v1/media/upload").file(file).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/assetId")
                .asText();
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

    private String login(UUID userId) throws Exception {
        String account =
                jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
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

    private static byte[] jpegBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", buffer);
        return buffer.toByteArray();
    }

    // 合法 MP4 魔数（offset 4 起为 ftyp）+ 补齐到固定长度，便于断言区间内容
    private static byte[] videoBytes() {
        byte[] content = new byte[VIDEO_SIZE];
        byte[] header = {0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D};
        System.arraycopy(header, 0, content, 0, header.length);
        for (int index = header.length; index < content.length; index++) {
            content[index] = (byte) (index % 251);
        }
        return content;
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
