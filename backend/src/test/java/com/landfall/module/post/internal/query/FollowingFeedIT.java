package com.landfall.module.post.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * 关注流真库集成测试：只出已关注作者的作品，互关好友的 FRIENDS 作品可见。
 */
@AutoConfigureMockMvc
class FollowingFeedIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    FollowingFeedIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update(
                    "DELETE FROM post_tags WHERE post_id IN (SELECT id FROM posts WHERE author_id = ?)", userId);
            jdbcTemplate.update(
                    "DELETE FROM media_assets WHERE post_id IN (SELECT id FROM posts WHERE author_id = ?)", userId);
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void followingFeedReturnsOnlyFollowedAuthorsAndMutualFriendsVisiblePosts() throws Exception {
        UUID alice = registerUser("ff_a_");
        UUID bob = registerUser("ff_b_");
        UUID carol = registerUser("ff_c_");

        String aliceToken = login(accountOf(alice));
        String bobToken = login(accountOf(bob));
        String carolToken = login(accountOf(carol));

        follow(aliceToken, bob);
        follow(bobToken, alice);

        UUID bobPublic = createPost(bobToken, "Bob 公开作品", "公开正文", "PUBLIC");
        UUID bobFriends = createPost(bobToken, "Bob 好友作品", "好友正文", "FRIENDS");
        createPost(carolToken, "Carol 公开作品", "无关正文", "PUBLIC");

        List<String> titles = followingTitles(aliceToken);

        assertEquals(2, titles.size());
        assertTrue(titles.contains("Bob 公开作品"));
        assertTrue(titles.contains("Bob 好友作品"));
        assertTrue(titles.stream().noneMatch(title -> title.startsWith("Carol")));

        // 非互关时 FRIENDS 作品不出现
        jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? AND followee_id = ?", bob, alice);
        List<String> nonMutualTitles = followingTitles(aliceToken);
        assertEquals(1, nonMutualTitles.size());
        assertTrue(nonMutualTitles.contains("Bob 公开作品"));

        mockMvc.perform(get("/api/v1/public/posts/{postId}", bobPublic)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentUser.followingAuthor").value(true));

        assertTrue(bobPublic != null && bobFriends != null);
    }

    @Test
    void followingFeedIsEmptyForUserFollowingNobodyAndRequiresLogin() throws Exception {
        UUID carol = registerUser("ff_solo_");
        String carolToken = login(accountOf(carol));

        mockMvc.perform(get("/api/v1/posts/following").header(HttpHeaders.AUTHORIZATION, "Bearer " + carolToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));

        mockMvc.perform(get("/api/v1/posts/following")).andExpect(status().isUnauthorized());
    }

    private List<String> followingTitles(String token) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/posts/following")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("pageSize", "20"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/items")
                .findValuesAsText("title");
    }

    private void follow(String token, UUID targetUserId) throws Exception {
        mockMvc.perform(post("/api/v1/users/{userId}/follow", targetUserId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
    }

    private UUID createPost(String token, String title, String content, String visibility) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("title", title, "content", content, "visibility", visibility))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/postId")
                .asText());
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
