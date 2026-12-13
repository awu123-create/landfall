package com.landfall.module.social;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户逻辑软删时的关注关系清理门面：在软删同事务内清除该用户的双向关注记录。
 */
@Service
public class UserFollowCleanupService {

    private final JdbcTemplate jdbcTemplate;

    public UserFollowCleanupService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void removeAllForUser(UUID userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        String id = userId.toString();
        jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ?::uuid OR followee_id = ?::uuid", id, id);
    }
}
