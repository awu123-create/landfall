package com.landfall.module.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AiPropertiesTest {

    private static ApplicationContextRunner aiRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(AiPropertiesConfig.class);
    }

    @Test
    void bindsDefaultsAndTreatsEmptyApiKeyAsUnconfigured() {
        aiRunner().run(context -> {
            AiProperties props = context.getBean(AiProperties.class);
            assertEquals("https://api.deepseek.com/v1", props.baseUrl());
            assertEquals("", props.apiKey());
            assertEquals("deepseek-chat", props.model());
            assertEquals(30, props.dailyUserLimit());
            assertEquals(Duration.ofSeconds(12), props.timeout());
        });
    }

    @Test
    void appliesValidOverridesAndMasksApiKeyInToString() {
        aiRunner()
                .withPropertyValues(
                        "landfall.ai.base-url=  https://llm.example.test/v1  ",
                        "landfall.ai.api-key=sk-super-secret",
                        "landfall.ai.model=  demo-model  ",
                        "landfall.ai.daily-user-limit=45",
                        "landfall.ai.timeout=8s")
                .run(context -> {
                    AiProperties props = context.getBean(AiProperties.class);
                    assertEquals("https://llm.example.test/v1", props.baseUrl());
                    assertEquals("sk-super-secret", props.apiKey());
                    assertEquals("demo-model", props.model());
                    assertEquals(45, props.dailyUserLimit());
                    assertEquals(Duration.ofSeconds(8), props.timeout());
                    assertFalse(props.toString().contains("sk-super-secret"));
                });
    }

    @Test
    void keepsDefaultBaseUrlAndModelWhenBlank() {
        aiRunner()
                .withPropertyValues("landfall.ai.base-url=  ", "landfall.ai.model=")
                .run(context -> {
                    AiProperties props = context.getBean(AiProperties.class);
                    assertEquals("https://api.deepseek.com/v1", props.baseUrl());
                    assertEquals("deepseek-chat", props.model());
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "landfall.ai.daily-user-limit=0",
                "landfall.ai.daily-user-limit=-1",
                "landfall.ai.timeout=0s",
                "landfall.ai.timeout=-1s"
            })
    void failsFastWhenLimitOrTimeoutNotPositive(String property) {
        aiRunner()
                .withPropertyValues(property)
                .run(context -> assertNotNull(context.getStartupFailure(), "非正配置应在启动期直接失败"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiProperties.class)
    static class AiPropertiesConfig {}
}
