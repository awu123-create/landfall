package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveWordGuard;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ModerationConfig {

    @Bean
    SensitiveWordGuard sensitiveWordGuard(SensitiveWordEngine sensitiveWordEngine) {
        return new SensitiveWordGuard(sensitiveWordEngine::check);
    }
}
