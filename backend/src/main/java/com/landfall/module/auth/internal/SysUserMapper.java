package com.landfall.module.auth.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface SysUserMapper extends BaseMapper<SysUserEntity> {

    default SysUserEntity selectActiveById(UUID id) {
        return selectOne(Wrappers.<SysUserEntity>lambdaQuery()
                .eq(SysUserEntity::getId, id)
                .isNull(SysUserEntity::getDeletedAt));
    }

    default List<SysUserEntity> selectActiveByIds(Collection<UUID> ids) {
        return selectList(Wrappers.<SysUserEntity>lambdaQuery()
                .select(
                        SysUserEntity::getId,
                        SysUserEntity::getNickname,
                        SysUserEntity::getAvatarUrl,
                        SysUserEntity::getBio)
                .in(SysUserEntity::getId, ids)
                .isNull(SysUserEntity::getDeletedAt));
    }

    default long countActiveUsers() {
        return selectCount(Wrappers.<SysUserEntity>lambdaQuery().isNull(SysUserEntity::getDeletedAt));
    }

    @Select(
            """
            SELECT id, username, email, password_hash, nickname, avatar_url, bio, status, created_at, updated_at, deleted_at
            FROM sys_user
            WHERE deleted_at IS NULL
              AND (LOWER(username) = LOWER(#{username}) OR LOWER(email) = LOWER(#{email}))
            """)
    List<SysUserEntity> selectActiveByUsernameOrEmail(@Param("username") String username, @Param("email") String email);

    @Select(
            """
            SELECT stat_date, COUNT(*) AS count
            FROM (
                SELECT (created_at AT TIME ZONE #{zoneId})::date AS stat_date
                FROM sys_user
                WHERE deleted_at IS NULL
                  AND created_at >= #{fromInclusive}
                  AND created_at < #{toExclusive}
            ) t
            GROUP BY stat_date
            ORDER BY stat_date
            """)
    List<DailyRegistrationRow> selectDailyRegistrations(
            @Param("fromInclusive") OffsetDateTime fromInclusive,
            @Param("toExclusive") OffsetDateTime toExclusive,
            @Param("zoneId") String zoneId);

    record DailyRegistrationRow(LocalDate statDate, long count) {}
}
