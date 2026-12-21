package com.landfall.module.auth.internal.identity;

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
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SysUserMapper extends BaseMapper<SysUserEntity> {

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
            SELECT id, username, email, password_hash, nickname, avatar_url, bio, status, rbac_version, created_at, updated_at, deleted_at
            FROM sys_user
            WHERE deleted_at IS NULL
              AND (LOWER(username) = LOWER(#{username}) OR LOWER(email) = LOWER(#{email}))
            """)
    List<SysUserEntity> selectActiveByUsernameOrEmail(@Param("username") String username, @Param("email") String email);

    @Select(
            """
            SELECT COUNT(*)
            FROM sys_user
            WHERE deleted_at IS NULL
              AND (#{keywordPattern}::text IS NULL
                   OR username ILIKE #{keywordPattern} ESCAPE '\\'
                   OR email ILIKE #{keywordPattern} ESCAPE '\\'
                   OR nickname ILIKE #{keywordPattern} ESCAPE '\\')
              AND (#{status}::text IS NULL OR status = #{status})
            """)
    long countActiveFiltered(@Param("keywordPattern") String keywordPattern, @Param("status") String status);

    @Select(
            """
            SELECT id, username, email, nickname, avatar_url, status, created_at, updated_at
            FROM sys_user
            WHERE deleted_at IS NULL
              AND (#{keywordPattern}::text IS NULL
                   OR username ILIKE #{keywordPattern} ESCAPE '\\'
                   OR email ILIKE #{keywordPattern} ESCAPE '\\'
                   OR nickname ILIKE #{keywordPattern} ESCAPE '\\')
              AND (#{status}::text IS NULL OR status = #{status})
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<SysUserEntity> selectActiveFilteredPage(
            @Param("keywordPattern") String keywordPattern,
            @Param("status") String status,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("SELECT id FROM sys_user WHERE id = #{id} AND deleted_at IS NULL FOR UPDATE")
    UUID selectActiveIdForUpdate(@Param("id") UUID id);

    @Select("SELECT status FROM sys_user WHERE id = #{id} AND deleted_at IS NULL FOR SHARE")
    UserStatus selectActiveStatusForShare(@Param("id") UUID id);

    @Select(
            """
            <script>
            SELECT id, status
            FROM sys_user
            WHERE deleted_at IS NULL
              AND id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY id
            FOR SHARE
            </script>
            """)
    List<LockedUserStatusRow> selectActiveStatusesForShare(@Param("ids") Collection<UUID> ids);

    record LockedUserStatusRow(UUID id, UserStatus status) {}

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

    @Update(
            """
            <script>
            UPDATE sys_user u
            SET rbac_version = u.rbac_version + 1, updated_at = now()
            FROM (
                SELECT id
                FROM sys_user
                WHERE deleted_at IS NULL
                  AND id IN
                  <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
                ORDER BY id
                FOR NO KEY UPDATE
            ) locked
            WHERE u.id = locked.id
            </script>
            """)
    int incrementRbacVersions(@Param("ids") Collection<UUID> ids);

    record DailyRegistrationRow(LocalDate statDate, long count) {}
}
