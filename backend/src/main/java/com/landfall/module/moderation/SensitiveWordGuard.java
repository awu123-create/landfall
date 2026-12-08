package com.landfall.module.moderation;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.util.Arrays;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Function;

/**
 * 跨模块敏感词同步检测公开门面，供作品发布/编辑、标签、评论与个人资料等写链路调用。
 */
public class SensitiveWordGuard {

    private final Function<Collection<String>, SensitiveCheckResult> checker;

    public SensitiveWordGuard(Function<Collection<String>, SensitiveCheckResult> checker) {
        this.checker = Objects.requireNonNull(checker, "checker must not be null");
    }

    public SensitiveCheckResult check(String... texts) {
        if (texts == null || texts.length == 0) {
            return SensitiveCheckResult.clean();
        }
        return check(Arrays.asList(texts));
    }

    public SensitiveCheckResult check(Collection<String> texts) {
        Objects.requireNonNull(texts, "texts must not be null");
        if (texts.isEmpty()) {
            return SensitiveCheckResult.clean();
        }
        return checker.apply(texts);
    }

    /**
     * 严格拦截校验：任一字段命中 {@code HIGH} 或 {@code NORMAL} 敏感词均直接抛出 {@code 400 / 30004}。
     */
    public void assertClean(String... texts) {
        SensitiveCheckResult result = check(texts);
        if (result.hit()) {
            throw new BusinessException(
                    ErrorCode.SENSITIVE_WORD_DETECTED, "内容包含敏感词：" + String.join("、", result.matchedWords()));
        }
    }

    public void assertClean(Collection<String> texts) {
        SensitiveCheckResult result = check(texts);
        if (result.hit()) {
            throw new BusinessException(
                    ErrorCode.SENSITIVE_WORD_DETECTED, "内容包含敏感词：" + String.join("、", result.matchedWords()));
        }
    }
}
