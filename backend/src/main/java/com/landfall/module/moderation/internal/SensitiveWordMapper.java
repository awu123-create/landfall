package com.landfall.module.moderation.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface SensitiveWordMapper extends BaseMapper<SensitiveWordEntity> {

    default List<SensitiveWordEntity> selectAllEnabled() {
        return selectList(Wrappers.<SensitiveWordEntity>lambdaQuery()
                .select(SensitiveWordEntity::getWord, SensitiveWordEntity::getLevel)
                .eq(SensitiveWordEntity::getEnabled, true));
    }

    @Select(
            """
            SELECT COUNT(*)
            FROM sensitive_words
            WHERE (#{keywordPattern}::text IS NULL
                   OR word ILIKE #{keywordPattern} ESCAPE '\\'
                   OR category ILIKE #{keywordPattern} ESCAPE '\\')
              AND (#{level}::text IS NULL OR level = #{level})
              AND (#{enabled}::boolean IS NULL OR enabled = #{enabled})
            """)
    long countFiltered(
            @Param("keywordPattern") String keywordPattern,
            @Param("level") String level,
            @Param("enabled") Boolean enabled);

    @Select(
            """
            SELECT id, word, level, category, enabled, created_at, updated_at
            FROM sensitive_words
            WHERE (#{keywordPattern}::text IS NULL
                   OR word ILIKE #{keywordPattern} ESCAPE '\\'
                   OR category ILIKE #{keywordPattern} ESCAPE '\\')
              AND (#{level}::text IS NULL OR level = #{level})
              AND (#{enabled}::boolean IS NULL OR enabled = #{enabled})
            ORDER BY updated_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<SensitiveWordEntity> selectFilteredPage(
            @Param("keywordPattern") String keywordPattern,
            @Param("level") String level,
            @Param("enabled") Boolean enabled,
            @Param("limit") int limit,
            @Param("offset") long offset);
}
