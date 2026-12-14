package com.landfall.common.activity;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface ActivityLogMapper extends BaseMapper<ActivityLogEntity> {

    @Select(
            """
            SELECT stat_date, COUNT(DISTINCT user_id) AS count
            FROM (
                SELECT (created_at AT TIME ZONE #{zoneId})::date AS stat_date, user_id
                FROM user_activity_logs
                WHERE created_at >= #{fromInclusive}
                  AND created_at < #{toExclusive}
            ) t
            GROUP BY stat_date
            ORDER BY stat_date
            """)
    List<DailyCountRow> selectDailyActiveUsers(
            @Param("fromInclusive") OffsetDateTime fromInclusive,
            @Param("toExclusive") OffsetDateTime toExclusive,
            @Param("zoneId") String zoneId);

    @Select(
            """
            SELECT target_id, action_type, created_at
            FROM user_activity_logs
            WHERE user_id = #{userId}
              AND target_id IS NOT NULL
              AND action_type IN ('POST_LIKE', 'POST_COLLECT', 'POST_RATE', 'COMMENT_CREATE', 'POST_CREATE')
              AND created_at >= #{sinceInclusive}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit}
            """)
    List<PostActivityRow> selectRecentPostActivities(
            @Param("userId") UUID userId,
            @Param("sinceInclusive") OffsetDateTime sinceInclusive,
            @Param("limit") int limit);

    record DailyCountRow(LocalDate statDate, long count) {}

    @Select(
            """
            SELECT (created_at AT TIME ZONE #{zoneId})::date AS stat_date, COUNT(*) AS count
            FROM user_activity_logs
            WHERE action_type = 'POST_CREATE'
              AND created_at >= #{fromInclusive}
              AND created_at < #{toExclusive}
            GROUP BY stat_date
            ORDER BY stat_date
            """)
    List<DailyCountRow> selectDailyPostCreations(
            @Param("fromInclusive") OffsetDateTime fromInclusive,
            @Param("toExclusive") OffsetDateTime toExclusive,
            @Param("zoneId") String zoneId);

    @Select(
            """
            SELECT user_id, COUNT(*) AS action_count
            FROM user_activity_logs
            WHERE created_at >= #{fromInclusive}
              AND created_at < #{toExclusive}
            GROUP BY user_id
            ORDER BY action_count DESC, user_id ASC
            LIMIT #{limit}
            """)
    List<TopActiveUserRow> selectTopActiveUsers(
            @Param("fromInclusive") OffsetDateTime fromInclusive,
            @Param("toExclusive") OffsetDateTime toExclusive,
            @Param("limit") int limit);

    record TopActiveUserRow(UUID userId, long actionCount) {}

    record PostActivityRow(UUID targetId, ActivityAction actionType, OffsetDateTime createdAt) {}
}
