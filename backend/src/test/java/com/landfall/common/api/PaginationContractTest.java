package com.landfall.common.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.media.MediaProperties;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;

class PaginationContractTest {

    private final PaginationProperties defaults = new PaginationProperties(20, 100);

    @ParameterizedTest
    @CsvSource(
            value = {
                "null, null, 1, 20, 0",
                "1, 10, 1, 10, 0",
                "2, 50, 2, 50, 50",
                "3, 100, 3, 100, 200",
                "3, 250, 3, 100, 200",
                "2, 12, 2, 12, 12"
            },
            nullValues = "null")
    void resolve_appliesDefaultsAndSilentlyClampsAboveMax(
            Integer rawPage, Integer rawPageSize, int expectedPage, int expectedPageSize, long expectedOffset) {
        PageQuery query = defaults.resolve(rawPage, rawPageSize);

        assertEquals(expectedPage, query.page());
        assertEquals(expectedPageSize, query.pageSize());
        assertEquals(expectedOffset, query.offset());
    }

    @Test
    void resolve_respectsCustomConfigurableLimit() {
        PaginationProperties custom = new PaginationProperties(15, 40);

        assertEquals(new PageQuery(1, 15), custom.resolve(null, null));
        assertEquals(new PageQuery(2, 40), custom.resolve(2, 60));
    }

    @ParameterizedTest
    @CsvSource({"0, 20", "-1, 20", "1, 0", "1, -5"})
    void resolve_throwsBadRequestWhenPageOrPageSizeBelowOne(int page, int pageSize) {
        BusinessException ex = assertThrows(BusinessException.class, () -> defaults.resolve(page, pageSize));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
    }

    @ParameterizedTest
    @CsvSource({"0, 100", "20, 0", "120, 100"})
    void paginationProperties_failsFastAtStartupWhenBoundsInvalid(int defaultSize, int maxSize) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(PaginationTestConfig.class);

        runner.withPropertyValues(
                        "landfall.pagination.default-size=" + defaultSize, "landfall.pagination.max-size=" + maxSize)
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void paginationProperties_bindsValidOverridesFromSpringEnvironment() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(PaginationTestConfig.class);

        runner.withPropertyValues("landfall.pagination.default-size=15", "landfall.pagination.max-size=50")
                .run(context -> {
                    PaginationProperties props = context.getBean(PaginationProperties.class);
                    assertEquals(15, props.defaultSize());
                    assertEquals(50, props.maxSize());
                });
    }

    @Test
    void errorCodes_followContractRangeUniquenessAndHttpMapping() {
        Set<Integer> seenCodes = new HashSet<>();
        for (ErrorCode code : ErrorCode.values()) {
            assertTrue(code.code() >= 10000 && code.code() <= 79999, "错误码越界: " + code);
            assertTrue(seenCodes.add(code.code()), "错误码重复: " + code);
            assertFalse(code.defaultMessage().isBlank(), "默认文案为空: " + code);
            if (code.code() >= 10000 && code.code() < 20000) {
                // 1xxxx 通用段必须严格等值 10000 + HTTP 状态码
                assertEquals(10000 + code.httpStatus().value(), code.code(), "1xxxx 码与 HTTP 状态码不匹配: " + code);
            }
        }
        assertFalse(seenCodes.isEmpty());
        // 抽样验证 4xx/5xx 映射语义仍成立
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST.httpStatus());
        assertEquals(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.httpStatus());
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR.httpStatus());
    }

    @Test
    void mediaProperties_bindsSpringDefaultsWhenUnset() {
        mediaRunner().run(context -> {
            MediaProperties props = context.getBean(MediaProperties.class);
            assertEquals(9, props.maxImagesPerPost());
            assertEquals(60, props.maxVideoDurationSeconds());
            assertEquals(24, props.orphanRetentionHours());
            assertEquals(200, props.cleanupBatchSize());
            assertEquals(DataSize.ofMegabytes(50), props.maxFileSize());
            assertEquals(List.of("jpg", "jpeg", "png", "mp4"), props.allowedExtensions());
        });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "max-images-per-post",
                "max-video-duration-seconds",
                "orphan-retention-hours",
                "cleanup-batch-size"
            })
    void mediaProperties_failsFastWhenAnyComponentNonPositive(String property) {
        mediaRunner()
                .withPropertyValues("landfall.media." + property + "=0")
                .run(context -> assertNotNull(context.getStartupFailure()));
        mediaRunner()
                .withPropertyValues("landfall.media." + property + "=-1")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void mediaProperties_bindsValidExplicitOverrides() {
        mediaRunner()
                .withPropertyValues(
                        "landfall.media.max-images-per-post=12",
                        "landfall.media.max-video-duration-seconds=90",
                        "landfall.media.orphan-retention-hours=48",
                        "landfall.media.cleanup-batch-size=500",
                        "landfall.media.max-file-size=25MB",
                        "landfall.media.allowed-extensions=png,jpg")
                .run(context -> {
                    MediaProperties props = context.getBean(MediaProperties.class);
                    assertEquals(12, props.maxImagesPerPost());
                    assertEquals(90, props.maxVideoDurationSeconds());
                    assertEquals(48, props.orphanRetentionHours());
                    assertEquals(500, props.cleanupBatchSize());
                    assertEquals(DataSize.ofMegabytes(25), props.maxFileSize());
                    assertEquals(List.of("png", "jpg"), props.allowedExtensions());
                });
    }

    private static ApplicationContextRunner mediaRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(MediaTestConfig.class);
    }

    @Test
    void pageResult_computesHasMoreAllowsConfigurableSizeAndCopiesItems() {
        List<String> mutable = new ArrayList<>(List.of("a", "b"));
        PageResult<String> withMore = PageResult.of(mutable, new PageQuery(1, 250), 300);
        mutable.add("c");

        assertEquals(List.of("a", "b"), withMore.items());
        assertEquals(250, withMore.pageSize());
        assertTrue(withMore.hasMore());

        PageResult<String> exactEnd = PageResult.of(List.of("a"), new PageQuery(2, 20), 40);
        assertFalse(exactEnd.hasMore());
    }

    @Test
    void pageResultAndQuery_rejectBrokenInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new PageQuery(0, 20));
        assertThrows(IllegalArgumentException.class, () -> new PageQuery(1, 0));
        assertThrows(IllegalArgumentException.class, () -> PageResult.of(null, new PageQuery(1, 20), 0));
        assertThrows(IllegalArgumentException.class, () -> PageResult.of(List.of(), new PageQuery(1, 20), -1));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PaginationProperties.class)
    static class PaginationTestConfig {}

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MediaProperties.class)
    static class MediaTestConfig {}
}
