package com.landfall.common.activity;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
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

    record DailyCountRow(LocalDate statDate, long count) {}
}
