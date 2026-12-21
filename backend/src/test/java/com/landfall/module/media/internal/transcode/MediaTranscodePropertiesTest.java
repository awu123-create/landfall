package com.landfall.module.media.internal.transcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class MediaTranscodePropertiesTest {

    private static ApplicationContextRunner transcodeRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(TranscodePropertiesConfig.class);
    }

    @Test
    void bindsDefaultsAndTreatsBlankTokenAsDisabled() {
        transcodeRunner().run(context -> {
            MediaTranscodeProperties props = context.getBean(MediaTranscodeProperties.class);
            assertEquals("", props.workerToken());
            assertFalse(props.hasWorkerToken(), "空密钥必须视为未启用，否则等于人人可调");
            assertEquals("", props.playlistSecret());
            assertEquals(2, props.timeoutMinutes());
            assertEquals(3, props.maxAttempts());
            assertEquals(10, props.playlistTtlMinutes());
            assertEquals(65536, props.maxPlaylistBytes());
        });
    }

    @Test
    void trimsWorkerTokenAndAppliesOverrides() {
        transcodeRunner()
                .withPropertyValues(
                        "landfall.media.transcode.worker-token=  demo-worker-token-0123456789abcdef0123  ",
                        "landfall.media.transcode.playlist-secret=  demo-playlist-secret-0123456789abcdef  ",
                        "landfall.media.transcode.timeout-minutes=8",
                        "landfall.media.transcode.max-attempts=5",
                        "landfall.media.transcode.playlist-ttl-minutes=20",
                        "landfall.media.transcode.max-playlist-bytes=131072")
                .run(context -> {
                    MediaTranscodeProperties props = context.getBean(MediaTranscodeProperties.class);
                    assertEquals("demo-worker-token-0123456789abcdef0123", props.workerToken());
                    assertTrue(props.hasWorkerToken());
                    assertEquals("demo-playlist-secret-0123456789abcdef", props.playlistSecret());
                    assertEquals(8, props.timeoutMinutes());
                    assertEquals(5, props.maxAttempts());
                    assertEquals(20, props.playlistTtlMinutes());
                    assertEquals(131072, props.maxPlaylistBytes());
                });
    }

    @Test
    void failsFastWhenTimeoutIsNotPositive() {
        transcodeRunner()
                .withPropertyValues("landfall.media.transcode.timeout-minutes=0")
                .run(context -> assertNotNull(context.getStartupFailure(), "非正超时值应在启动期直接失败"));
    }

    @Test
    void failsFastWhenExplicitSecretsAreTooShort() {
        transcodeRunner()
                .withPropertyValues("landfall.media.transcode.worker-token=short-token")
                .run(context -> assertNotNull(context.getStartupFailure(), "过短的显式 worker 令牌应在启动期直接失败"));
        transcodeRunner()
                .withPropertyValues("landfall.media.transcode.playlist-secret=short-secret")
                .run(context -> assertNotNull(context.getStartupFailure(), "过短的显式签名密钥应在启动期直接失败"));
    }

    @Test
    void blankTokenIsAllowedButReportedAsDisabled() {
        transcodeRunner()
                .withPropertyValues("landfall.media.transcode.worker-token=   ")
                .run(context -> {
                    MediaTranscodeProperties props = context.getBean(MediaTranscodeProperties.class);
                    assertEquals("", props.workerToken());
                    assertFalse(props.hasWorkerToken());
                });
    }

    @Configuration
    @EnableConfigurationProperties(MediaTranscodeProperties.class)
    static class TranscodePropertiesConfig {}
}
