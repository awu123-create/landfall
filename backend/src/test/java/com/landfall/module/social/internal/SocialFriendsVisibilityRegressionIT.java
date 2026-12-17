package com.landfall.module.social.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import org.springframework.test.web.servlet.ResultActions;

/**
 * 社交关系边界的跨模块回归：互关好友可见性在「单向关注 / 双向互关 / 事后取关」三种状态下，
 * 对评论读写、点赞、收藏、评分与详情页 AI 总结接口的准入必须立即翻转（解除互关后统一 {@code 404 / 30001}）。
 *
 * <p>AI 总结的成功路径（互关好友 200、取关后 404 且零上游调用）已由 {@code AiModuleIT} 覆盖；
 * 本类聚焦社交关系状态迁移与互动入口的即时一致性。</p>
 */
@AutoConfigureMockMvc
class SocialFriendsVisibilityRegressionIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();

    @Autowired
    SocialFriendsVisibilityRegressionIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdPostIds.clear();
        createdUserIds.clear();
    }

    @Test
    void friendsPostAccessFlipsImmediatelyWithMutualFollowState() throws Exception {
        UUID author = registerUser("vis_author_");
        UUID mutual = registerUser("vis_mutual_");
        UUID oneWay = registerUser("vis_oneway_");
        UUID stranger = registerUser("vis_stranger_");
        String authorToken = login(accountOf(author));
        String mutualToken = login(accountOf(mutual));
        String oneWayToken = login(accountOf(oneWay));
        String strangerToken = login(accountOf(stranger));

        // Alice <-> Bob 互关；Carol 仅单向关注 Alice；Dave 无关注关系
        follow(authorToken, mutual).andExpect(status().isOk());
        follow(mutualToken, author).andExpect(status().isOk());
        follow(oneWayToken, author).andExpect(status().isOk());

        UUID friendsPost = createPost(authorToken, "互关好友作品", "仅互关好友可见正文", "FRIENDS");
        UUID publicPost = createPost(authorToken, "公开作品", "所有人可见正文", "PUBLIC");
        comment(authorToken, friendsPost, "作者自评").andExpect(status().isOk());

        // 1. 互关好友：评论可读可写，点赞 / 收藏 / 评分可通过
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mutualToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        comment(mutualToken, friendsPost, "互关好友评论").andExpect(status().isOk());
        like(mutualToken, friendsPost)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true));
        collect(mutualToken, friendsPost)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.collected").value(true));
        rate(mutualToken, friendsPost, 5).andExpect(status().isOk());

        // 2. 单向关注与非关注者：读取、评论、点赞、收藏、评分与 AI 总结全部 404 / 30001
        for (String token : List.of(oneWayToken, strangerToken)) {
            assertFriendsPostDenied(token, friendsPost);
        }

        // 3. Bob 取关 Alice：互关解除，刚刚允许的所有入口立即 404 / 30001
        unfollow(mutualToken, author).andExpect(status().isOk());
        assertFriendsPostDenied(mutualToken, friendsPost);

        // 4. Bob 回关：访问立即恢复
        follow(mutualToken, author).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mutualToken)))
                .andExpect(status().isOk());
        comment(mutualToken, friendsPost, "回关后的评论").andExpect(status().isOk());

        // 5. 作者侧取关同样打破互关：可见性只看双向记录，不区分谁先取关
        unfollow(authorToken, mutual).andExpect(status().isOk());
        assertFriendsPostDenied(mutualToken, friendsPost);

        // 6. 无关的公开作品访问不受影响（避免把关系变化误伤成全局 404）
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", publicPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(mutualToken)))
                .andExpect(status().isOk());
    }

    @Test
    void privatePostStaysAuthorOnlyNoMatterTheFollowState() throws Exception {
        UUID author = registerUser("priv_author_");
        UUID mutual = registerUser("priv_mutual_");
        UUID oneWay = registerUser("priv_oneway_");
        String authorToken = login(accountOf(author));
        String mutualToken = login(accountOf(mutual));
        String oneWayToken = login(accountOf(oneWay));
        follow(authorToken, mutual).andExpect(status().isOk());
        follow(mutualToken, author).andExpect(status().isOk());
        follow(oneWayToken, author).andExpect(status().isOk());

        UUID privatePost = createPost(authorToken, "私密作品", "仅作者可见正文", "PRIVATE");
        comment(authorToken, privatePost, "作者私密评论").andExpect(status().isOk());

        // 作者本人可读写
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", privatePost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken)))
                .andExpect(status().isOk());
        // 互关好友与单向关注者都不能越权访问私密作品
        assertPrivatePostDenied(mutualToken, privatePost);
        assertPrivatePostDenied(oneWayToken, privatePost);
    }

    @Test
    void commentLikesAndReportsFlipWithMutualFollowStateAndRemainIdempotent() throws Exception {
        UUID author = registerUser("cl_author_");
        UUID mutual = registerUser("cl_mutual_");
        UUID oneWay = registerUser("cl_oneway_");
        UUID stranger = registerUser("cl_stranger_");
        String authorToken = login(accountOf(author));
        String mutualToken = login(accountOf(mutual));
        String oneWayToken = login(accountOf(oneWay));
        String strangerToken = login(accountOf(stranger));

        // Alice <-> Bob 互关；Carol 仅单向关注 Alice；Dave 无关注关系
        follow(authorToken, mutual).andExpect(status().isOk());
        follow(mutualToken, author).andExpect(status().isOk());
        follow(oneWayToken, author).andExpect(status().isOk());

        UUID friendsPost = createPost(authorToken, "互关好友作品", "仅互关好友可见正文", "FRIENDS");
        UUID privatePost = createPost(authorToken, "私密作品", "仅作者可见正文", "PRIVATE");
        UUID friendsComment = createComment(authorToken, friendsPost, "好友作品下的作者评论");
        UUID mutualOwnComment = createComment(mutualToken, friendsPost, "互关好友自己的评论");
        UUID privateComment = createComment(authorToken, privatePost, "私密作品下的作者评论");

        // 1. 互关好友可对 FRIENDS 作品下的评论点赞：重复点赞幂等；热度排序回显 likeCount / liked
        likeComment(mutualToken, friendsComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1))
                .andExpect(jsonPath("$.data.liked").value(true));
        likeComment(mutualToken, friendsComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1));
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", friendsPost)
                        .param("sort", "HOT")
                        .header(HttpHeaders.AUTHORIZATION, bearer(mutualToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].commentId").value(friendsComment.toString()))
                .andExpect(jsonPath("$.data.items[0].likeCount").value(1))
                .andExpect(jsonPath("$.data.items[0].liked").value(true));

        // 2. 互关好友可举报评论：重复举报幂等
        reportComment(mutualToken, friendsComment, "与主题无关的评论").andExpect(status().isOk());
        reportComment(mutualToken, friendsComment, "重复举报不重复计数").andExpect(status().isOk());
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", friendsComment));
        assertEquals(1, count("SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?", friendsComment));

        // 3. 不能举报自己的评论（互关关系不改变自举报规则）
        reportComment(mutualToken, mutualOwnComment, "自己的评论")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004));

        // 4. 单向关注与非关注者：评论点赞 / 取消 / 举报一律 404 / 30001，且不改动计数
        for (String token : List.of(oneWayToken, strangerToken)) {
            assertCommentEngagementDenied(token, friendsComment);
        }
        assertEquals(1, count("SELECT like_count FROM comments WHERE id = ?", friendsComment));
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", friendsComment));

        // 5. 互关好友同样看不到 PRIVATE 作品下的评论：点赞 / 举报 404 / 30001
        assertCommentEngagementDenied(mutualToken, privateComment);

        // 6. Bob 取关 Alice：互关解除后 FRIENDS 评论互动立即 404 / 30001；回关即恢复且计数幂等
        unfollow(mutualToken, author).andExpect(status().isOk());
        assertCommentEngagementDenied(mutualToken, friendsComment);
        follow(mutualToken, author).andExpect(status().isOk());
        likeComment(mutualToken, friendsComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(1));
        reportComment(mutualToken, friendsComment, "回关后的重复举报").andExpect(status().isOk());
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", friendsComment));

        // 7. 作者侧取关同样打破互关：可见性只看双向关系，不区分谁先取关
        unfollow(authorToken, mutual).andExpect(status().isOk());
        assertCommentEngagementDenied(mutualToken, friendsComment);

        // 8. 恢复互关后可取消点赞并重新点赞，计数保持一致
        follow(authorToken, mutual).andExpect(status().isOk());
        unlikeComment(mutualToken, friendsComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(0))
                .andExpect(jsonPath("$.data.liked").value(false));
        likeComment(mutualToken, friendsComment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1));
    }

    /** 对 FRIENDS 作品应被拒绝的读写入口全集：评论列表、发评、点赞、收藏、评分、AI 总结。 */
    private void assertFriendsPostDenied(String token, UUID postId) throws Exception {
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        comment(token, postId, "越权评论")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        like(token, postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        collect(token, postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        rate(token, postId, 4)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    /** 私密作品：任何非作者都拿不到评论列表 / 发评 / 互动 / AI 总结。 */
    private void assertPrivatePostDenied(String token, UUID postId) throws Exception {
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        comment(token, postId, "私密越权评论")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        like(token, postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    /** 评论点赞 / 取消点赞 / 举报三个入口对当前访问者都应统一 404 / 30001。 */
    private void assertCommentEngagementDenied(String token, UUID commentId) throws Exception {
        likeComment(token, commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        unlikeComment(token, commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        reportComment(token, commentId, "越权举报")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    private ResultActions likeComment(String token, UUID commentId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/comments/{commentId}/likes", commentId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unlikeComment(String token, UUID commentId) throws Exception {
        return mockMvc.perform(delete("/api/v1/comments/{commentId}/likes", commentId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions reportComment(String token, UUID commentId, String reason) throws Exception {
        return mockMvc.perform(post("/api/v1/comments/{commentId}/reports", commentId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private UUID createComment(String token, UUID postId, String content) throws Exception {
        MvcResult result =
                comment(token, postId, content).andExpect(status().isOk()).andReturn();
        return UUID.fromString(jsonText(result, "/data/commentId"));
    }

    private ResultActions follow(String token, UUID targetUserId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/users/{userId}/follow", targetUserId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unfollow(String token, UUID targetUserId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/users/{userId}/follow", targetUserId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions like(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions collect(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/collects", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions rate(String token, UUID postId, int score) throws Exception {
        return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("score", score))));
    }

    private ResultActions comment(String token, UUID postId, String content) throws Exception {
        return mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("content", content))));
    }

    private UUID createPost(String token, String title, String content, String visibility) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title,
                                "content", content,
                                "visibility", visibility,
                                "tagNames", List.of("回归")))))
                .andExpect(status().isOk())
                .andReturn();
        UUID postId = UUID.fromString(jsonText(result, "/data/postId"));
        createdPostIds.add(postId);
        return postId;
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
        UUID userId = UUID.fromString(jsonText(result, "/data/userId"));
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return jsonText(result, "/data/token");
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private int count(String sql, Object... args) {
        Integer rows = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return rows == null ? 0 : rows;
    }

    private String jsonText(MvcResult result, String pointer) throws Exception {
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at(pointer)
                .asText();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
