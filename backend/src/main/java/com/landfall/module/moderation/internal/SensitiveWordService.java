package com.landfall.module.moderation.internal;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.moderation.SensitiveWordLevel;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
class SensitiveWordService {

    private static final String DEFAULT_CATEGORY = "GENERAL";

    private final SensitiveWordMapper sensitiveWordMapper;
    private final SensitiveWordEngine sensitiveWordEngine;
    private final PaginationProperties paginationProperties;

    SensitiveWordService(
            SensitiveWordMapper sensitiveWordMapper,
            SensitiveWordEngine sensitiveWordEngine,
            PaginationProperties paginationProperties) {
        this.sensitiveWordMapper = sensitiveWordMapper;
        this.sensitiveWordEngine = sensitiveWordEngine;
        this.paginationProperties = paginationProperties;
    }

    PageResult<SensitiveWordResp> list(
            String keyword, SensitiveWordLevel level, Boolean enabled, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        String keywordPattern = SqlPatterns.containsIlike(keyword);
        String levelCode = level == null ? null : level.name();
        long total = sensitiveWordMapper.countFiltered(keywordPattern, levelCode, enabled);
        if (total == 0L) {
            return PageResult.of(List.of(), query, 0L);
        }
        List<SensitiveWordResp> items =
                sensitiveWordMapper
                        .selectFilteredPage(keywordPattern, levelCode, enabled, query.pageSize(), query.offset())
                        .stream()
                        .map(SensitiveWordResp::from)
                        .toList();
        return PageResult.of(items, query, total);
    }

    SensitiveWordResp create(CreateSensitiveWordReq req) {
        String normalizedWord = DfaMatcher.normalizeWord(req.word());
        String category = normalizeCategory(req.category());
        assertWithinBounds(normalizedWord, category);
        boolean enabled = req.enabled() == null || req.enabled();
        SensitiveWordEntity entity = SensitiveWordEntity.create(normalizedWord, req.level(), category, enabled);
        try {
            sensitiveWordMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.SENSITIVE_WORD_ALREADY_EXISTS);
        }
        sensitiveWordEngine.bumpVersionAndReload();
        return SensitiveWordResp.from(entity);
    }

    SensitiveWordResp update(UUID wordId, UpdateSensitiveWordReq req) {
        SensitiveWordEntity existing = sensitiveWordMapper.selectById(wordId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.SENSITIVE_WORD_NOT_FOUND);
        }
        String normalizedWord = DfaMatcher.normalizeWord(req.word());
        String category = normalizeCategory(req.category());
        assertWithinBounds(normalizedWord, category);
        Instant now = Instant.now();
        try {
            int updated = sensitiveWordMapper.update(
                    null,
                    Wrappers.<SensitiveWordEntity>lambdaUpdate()
                            .eq(SensitiveWordEntity::getId, wordId)
                            .set(SensitiveWordEntity::getWord, normalizedWord)
                            .set(SensitiveWordEntity::getLevel, req.level())
                            .set(SensitiveWordEntity::getCategory, category)
                            .set(SensitiveWordEntity::getEnabled, req.enabled())
                            .set(SensitiveWordEntity::getUpdatedAt, now));
            if (updated == 0) {
                throw new BusinessException(ErrorCode.SENSITIVE_WORD_NOT_FOUND);
            }
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.SENSITIVE_WORD_ALREADY_EXISTS);
        }
        sensitiveWordEngine.bumpVersionAndReload();
        SensitiveWordEntity reloaded = sensitiveWordMapper.selectById(wordId);
        if (reloaded == null) {
            throw new BusinessException(ErrorCode.SENSITIVE_WORD_NOT_FOUND);
        }
        return SensitiveWordResp.from(reloaded);
    }

    void delete(UUID wordId) {
        int removed = sensitiveWordMapper.deleteById(wordId);
        if (removed == 0) {
            throw new BusinessException(ErrorCode.SENSITIVE_WORD_NOT_FOUND);
        }
        sensitiveWordEngine.bumpVersionAndReload();
    }

    SensitiveWordCheckResp checkText(SensitiveWordCheckReq req) {
        return SensitiveWordCheckResp.from(sensitiveWordEngine.check(List.of(req.text())));
    }

    private static void assertWithinBounds(String normalizedWord, String category) {
        // 部分字符归一化（如土耳其带点 İ 转小写、咝音字母转大写）会膨胀码点数，须按归一化后长度拦截。
        if (normalizedWord.isEmpty() || normalizedWord.codePointCount(0, normalizedWord.length()) > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "敏感词归一化后长度不能超过 64 个字符");
        }
        if (category.codePointCount(0, category.length()) > 32) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "分类归一化后长度不能超过 32 个字符");
        }
    }

    private static String normalizeCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_CATEGORY;
        }
        return raw.strip().toUpperCase(Locale.ROOT);
    }
}
