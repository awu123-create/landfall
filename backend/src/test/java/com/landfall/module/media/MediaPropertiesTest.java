package com.landfall.module.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.media.internal.MediaProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

class MediaPropertiesTest {

    private static ApplicationContextRunner mediaRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(MediaTestConfig.class);
    }

    @Test
    void bindsSpringDefaultsWhenUnset() {
        mediaRunner().run(context -> {
            MediaProperties props = context.getBean(MediaProperties.class);
            assertEquals(DataSize.ofMegabytes(50), props.maxFileSize());
            assertEquals(24, props.orphanRetentionHours());
            assertEquals(200, props.cleanupBatchSize());
            assertTrue(props.cleanupEnabled());
            assertEquals("0 17 * * * *", props.cleanupCron());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"orphan-retention-hours", "cleanup-batch-size"})
    void failsFastWhenAnyPositiveComponentNonPositive(String property) {
        mediaRunner()
                .withPropertyValues("landfall.media." + property + "=0")
                .run(context -> assertNotNull(context.getStartupFailure()));
        mediaRunner()
                .withPropertyValues("landfall.media." + property + "=-1")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0MB", "-1MB"})
    void failsFastWhenMaxFileSizeNonPositive(String maxFileSize) {
        mediaRunner()
                .withPropertyValues("landfall.media.max-file-size=" + maxFileSize)
                .run(context -> assertNotNull(context.getStartupFailure(), "非正文件大小上限应在启动期直接失败"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-cron", "61 * * * * *", "* * *"})
    void failsFastWhenCleanupCronInvalid(String cleanupCron) {
        mediaRunner()
                .withPropertyValues("landfall.media.cleanup-cron=" + cleanupCron)
                .run(context -> assertNotNull(context.getStartupFailure(), "非法 cron 应在启动期直接失败"));
    }

    @Test
    void bindsValidExplicitOverrides() {
        mediaRunner()
                .withPropertyValues(
                        "landfall.media.max-file-size=25MB",
                        "landfall.media.orphan-retention-hours=48",
                        "landfall.media.cleanup-batch-size=500",
                        "landfall.media.cleanup-enabled=false",
                        "landfall.media.cleanup-cron=0 30 3 * * *")
                .run(context -> {
                    MediaProperties props = context.getBean(MediaProperties.class);
                    assertEquals(DataSize.ofMegabytes(25), props.maxFileSize());
                    assertEquals(48, props.orphanRetentionHours());
                    assertEquals(500, props.cleanupBatchSize());
                    assertEquals(false, props.cleanupEnabled());
                    assertEquals("0 30 3 * * *", props.cleanupCron());
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MediaProperties.class)
    static class MediaTestConfig {}
}
