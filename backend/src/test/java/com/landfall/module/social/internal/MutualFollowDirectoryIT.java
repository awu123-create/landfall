package com.landfall.module.social.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.social.MutualFollowDirectory;
import com.landfall.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 互关门面的真库集成测试：验证「双向关注才互关」与批量查询语义。
 */
@AutoConfigureMockMvc
class MutualFollowDirectoryIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final MutualFollowDirectory mutualFollowDirectory;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MutualFollowDirectoryIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            MutualFollowDirectory mutualFollowDirectory) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.mutualFollowDirectory = mutualFollowDirectory;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void findMutualFollows_returnsOnlyBidirectionalFollowsAmongCandidates() throws Exception {
        UUID alice = registerUser("mutual_a_");
        UUID bob = registerUser("mutual_b_");
        UUID carol = registerUser("mutual_c_");

        followAs(alice, bob);
        followAs(bob, alice);
        followAs(alice, carol);

        assertEquals(Set.of(bob), mutualFollowDirectory.findMutualFollows(alice, Set.of(bob, carol)));
        assertEquals(Set.of(alice), mutualFollowDirectory.findMutualFollows(bob, Set.of(alice)));
        assertTrue(mutualFollowDirectory.findMutualFollows(carol, Set.of(alice)).isEmpty());

        assertTrue(mutualFollowDirectory.isMutualFollow(alice, bob));
        assertTrue(mutualFollowDirectory.isMutualFollow(bob, alice));
        assertFalse(mutualFollowDirectory.isMutualFollow(alice, carol));
        assertFalse(mutualFollowDirectory.isMutualFollow(alice, alice));
        assertFalse(mutualFollowDirectory.isMutualFollow(null, bob));
        assertTrue(mutualFollowDirectory.findMutualFollows(alice, Set.of()).isEmpty());

        assertTrue(mutualFollowDirectory.isFollowing(alice, bob));
        assertTrue(mutualFollowDirectory.isFollowing(alice, carol));
        assertFalse(mutualFollowDirectory.isFollowing(carol, alice));
        assertFalse(mutualFollowDirectory.isFollowing(alice, alice));
        assertFalse(mutualFollowDirectory.isFollowing(null, bob));

        assertEquals(Set.of(bob, carol), mutualFollowDirectory.findFollowingUserIds(alice));
        assertEquals(Set.of(alice), mutualFollowDirectory.findFollowingUserIds(bob));
        assertTrue(mutualFollowDirectory.findFollowingUserIds(carol).isEmpty());
        assertTrue(mutualFollowDirectory.findFollowingUserIds(null).isEmpty());
    }

    @Test
    void unfollowBreaksMutualFollowImmediately() throws Exception {
        UUID alice = registerUser("unmutual_a_");
        UUID bob = registerUser("unmutual_b_");
        followAs(alice, bob);
        followAs(bob, alice);
        assertTrue(mutualFollowDirectory.isMutualFollow(alice, bob));

        jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? AND followee_id = ?", alice, bob);

        assertFalse(mutualFollowDirectory.isMutualFollow(alice, bob));
        assertFalse(mutualFollowDirectory.isMutualFollow(bob, alice));
    }

    private void followAs(UUID followerId, UUID followeeId) throws Exception {
        String token = login(accountOf(followerId));
        mockMvc.perform(post("/api/v1/users/{userId}/follow", followeeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", username, "email", email, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
