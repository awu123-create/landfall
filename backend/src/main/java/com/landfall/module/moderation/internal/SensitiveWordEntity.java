package com.landfall.module.moderation.internal;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.moderation.SensitiveWordLevel;
import java.time.Instant;
import java.util.UUID;

@TableName("sensitive_words")
class SensitiveWordEntity {

    @TableId
    private UUID id;

    private String word;
    private SensitiveWordLevel level;
    private String category;
    private Boolean enabled;
    private Instant createdAt;
    private Instant updatedAt;

    SensitiveWordEntity() {}

    static SensitiveWordEntity create(
            String normalizedWord, SensitiveWordLevel level, String category, boolean enabled) {
        Instant now = Instant.now();
        SensitiveWordEntity entity = new SensitiveWordEntity();
        entity.id = UuidV7Generator.generate();
        entity.word = normalizedWord;
        entity.level = level;
        entity.category = category;
        entity.enabled = enabled;
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }

    UUID getId() {
        return id;
    }

    String getWord() {
        return word;
    }

    SensitiveWordLevel getLevel() {
        return level;
    }

    String getCategory() {
        return category;
    }

    Boolean getEnabled() {
        return enabled;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }
}
