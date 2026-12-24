package com.landfall.fuzz;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 黑盒随机状态机对拍：故意不放在任何 {@code module.*.internal} 包下，全程只经 {@code MockMvc}
 * 走真实 HTTP 接口驱动社区状态转移，与内存真值模型（Reference Oracle）逐断言对拍。
 *
 * <p>每个种子独立注册随机前缀账号、独立敏感词并在收尾干净清理；80 步随机操作覆盖关注、
 * 发帖（含高危敏感词拦截与标签归一化）、作者编辑/删帖、后台作品/评论治理、赞藏评评分、
 * 评论点赞/取消赞/举报、{@code sort=HOT} 列表与后台软删用户级联。每 10 步及收尾执行一次全量外部
 * 不变量对拍：作品可见性矩阵、冗余计数与均分零漂移、评论 HOT 排序与点赞/举报真值对拍、
 * 收藏夹定长脱敏占位、后台零 {@code PRIVATE} 隐私泄漏。
 *
 * <p>失败时错误信息携带复现种子：{@code -Dtest=CommunityStatefulFuzzIT -Dlandfall.fuzz.seed=<seed>}。
 */
@AutoConfigureMockMvc
class CommunityStatefulFuzzIT extends AbstractIntegrationTest {

    private static final String ADMIN_PASSWORD = "Admin123456";
    private static final String MEMBER_PASSWORD = "Pass123456";
    private static final String SEED_PROPERTY = "landfall.fuzz.seed";
    private static final long REGRESSION_SEED_ONE = 20261213L;
    private static final long REGRESSION_SEED_TWO = 0x1A2B3C4DL;
    private static final int STEPS_PER_SEED = 80;
    private static final int ORACLE_CHECK_INTERVAL = 10;
    private static final int USERS_PER_SEED = 4;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final Set<String> createdTagNames = new HashSet<>();
    private final Set<String> createdSensitiveWords = new HashSet<>();

    @Autowired
    CommunityStatefulFuzzIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void scrubTrackedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_likes WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_collects WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_ratings WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_likes WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_collects WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_ratings WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (String tagName : createdTagNames) {
            jdbcTemplate.update("DELETE FROM post_tags WHERE tag_id IN (SELECT id FROM tags WHERE name = ?)", tagName);
            jdbcTemplate.update("DELETE FROM tags WHERE name = ?", tagName);
        }
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        for (String word : createdSensitiveWords) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE word = ?", word);
        }
        createdUserIds.clear();
        createdPostIds.clear();
        createdTagNames.clear();
        createdSensitiveWords.clear();
    }

    @Test
    void communityRandomWalk_matchesReferenceOracleAcrossSeeds() throws Exception {
        String seedProperty = System.getProperty(SEED_PROPERTY);
        List<Long> seeds = seedProperty != null && !seedProperty.isBlank()
                ? List.of(Long.parseLong(seedProperty.trim()))
                : List.of(
                        REGRESSION_SEED_ONE,
                        REGRESSION_SEED_TWO,
                        ThreadLocalRandom.current().nextLong());
        for (long seed : seeds) {
            runSeed(seed);
        }
    }

    private void runSeed(long seed) throws Exception {
        World world = new World(seed);
        try {
            setupSeedData(world);
            for (int step = 0; step < STEPS_PER_SEED; step++) {
                try {
                    executeRandomStep(world);
                } catch (AssertionError failure) {
                    throw new AssertionError(
                            "Fuzz failed! Reproduce with: -Dtest=CommunityStatefulFuzzIT -D"
                                    + SEED_PROPERTY + "=" + seed + " (step=" + step + ", op=" + world.lastOp
                                    + ")\n" + failure.getMessage(),
                            failure);
                }
                if ((step + 1) % ORACLE_CHECK_INTERVAL == 0) {
                    try {
                        assertWorldMatchesOracle(world);
                    } catch (AssertionError failure) {
                        throw new AssertionError(
                                "Fuzz failed! Reproduce with: -Dtest=CommunityStatefulFuzzIT -D"
                                        + SEED_PROPERTY + "=" + seed + " (step=" + step + ", op=sweep after "
                                        + world.lastOp + ")\n" + failure.getMessage(),
                                failure);
                    }
                }
            }
            assertWorldMatchesOracle(world);
        } finally {
            scrubTrackedData();
        }
    }

    // ------------------------------------------------------------------ 种子准备

    private void setupSeedData(World world) throws Exception {
        world.adminToken = login("admin", ADMIN_PASSWORD);
        world.highWord = world.prefix + "hw";
        world.softWord = world.prefix + "sw";
        registerSensitiveWord(world.adminToken, world.highWord, "HIGH");
        registerSensitiveWord(world.adminToken, world.softWord, "NORMAL");
        for (int index = 0; index < USERS_PER_SEED; index++) {
            registerFuzzUser(world, index);
        }
    }

    private void registerSensitiveWord(String adminToken, String word, String level) throws Exception {
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .headers(bearerHeaders(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("word", word, "level", level))))
                .andExpect(ok());
        createdSensitiveWords.add(word);
    }

    private void registerFuzzUser(World world, int index) throws Exception {
        String username = world.prefix + "_u" + index;
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "email", username + "@landfall.dev",
                                "password", MEMBER_PASSWORD))))
                .andExpect(ok())
                .andReturn();
        UUID userId = UUID.fromString(jsonText(result, "/data/userId"));
        createdUserIds.add(userId);
        world.users.add(new UserState(userId, username, login(username, MEMBER_PASSWORD)));
    }

    // ------------------------------------------------------------------ 随机操作池

    private void executeRandomStep(World world) throws Exception {
        int roll = world.rnd.nextInt(50);
        if (roll < 4) {
            opCreatePost(world);
        } else if (roll < 7) {
            opUpdatePost(world);
        } else if (roll < 9) {
            opAuthorDeletePost(world);
        } else if (roll < 12) {
            opAdminPostGovernance(world);
        } else if (roll < 15) {
            opFollow(world);
        } else if (roll < 17) {
            opUnfollow(world);
        } else if (roll < 20) {
            opLike(world);
        } else if (roll < 22) {
            opUnlike(world);
        } else if (roll < 24) {
            opCollect(world);
        } else if (roll < 26) {
            opUncollect(world);
        } else if (roll < 29) {
            opRate(world);
        } else if (roll < 32) {
            opCommentLike(world);
        } else if (roll < 34) {
            opCommentUnlike(world);
        } else if (roll < 36) {
            opCommentReport(world);
        } else if (roll < 40) {
            opCreateRootComment(world);
        } else if (roll < 43) {
            opCreateReplyComment(world);
        } else if (roll < 45) {
            opFrontDeleteComment(world);
        } else if (roll < 48) {
            opAdminCommentGovernance(world);
        } else if (!world.softDeleteUserDone) {
            opAdminSoftDeleteUser(world);
        } else {
            opAdminCommentGovernance(world);
        }
    }

    private void opFollow(World world) throws Exception {
        world.lastOp = "follow";
        UserState actor = world.randomAliveUser();
        int roll = world.rnd.nextInt(10);
        if (roll == 0) {
            world.lastOp = "follow(self)";
            perform(post("/api/v1/users/{userId}/follow", actor.id).headers(auth(actor)), 400, 50001);
            return;
        }
        if (roll == 1) {
            world.lastOp = "follow(missing)";
            perform(
                    post("/api/v1/users/{userId}/follow", UuidV7Generator.generate())
                            .headers(auth(actor)),
                    404,
                    50002);
            return;
        }
        if (roll == 2 && world.hasDeletedUser()) {
            world.lastOp = "follow(deletedUser)";
            perform(
                    post("/api/v1/users/{userId}/follow", world.randomDeletedUserId())
                            .headers(auth(actor)),
                    404,
                    50002);
            return;
        }
        UUID target = world.randomAliveUserExcluding(actor).id;
        JsonNode data = perform(post("/api/v1/users/{userId}/follow", target).headers(auth(actor)), 200, 0);
        world.follows.add(followKey(actor.id, target));
        assertTrue(data.path("following").asBoolean(), "follow 后 following 应为 true");
        assertEquals(world.followerCountOf(target), data.path("followerCount").asInt(), "follow 后目标粉丝数应与真值一致");
    }

    private void opUnfollow(World world) throws Exception {
        world.lastOp = "unfollow";
        UserState actor = world.randomAliveUser();
        int roll = world.rnd.nextInt(10);
        if (roll == 0) {
            world.lastOp = "unfollow(self)";
            // 取关自己：目标存在且活跃，幂等成功且无状态变化。
            perform(delete("/api/v1/users/{userId}/follow", actor.id).headers(auth(actor)), 200, 0);
            return;
        }
        if (roll == 1) {
            world.lastOp = "unfollow(missing)";
            perform(
                    delete("/api/v1/users/{userId}/follow", UuidV7Generator.generate())
                            .headers(auth(actor)),
                    404,
                    50002);
            return;
        }
        if (roll == 2 && world.hasDeletedUser()) {
            world.lastOp = "unfollow(deletedUser)";
            perform(
                    delete("/api/v1/users/{userId}/follow", world.randomDeletedUserId())
                            .headers(auth(actor)),
                    404,
                    50002);
            return;
        }
        UUID target = world.randomAliveUserExcluding(actor).id;
        perform(delete("/api/v1/users/{userId}/follow", target).headers(auth(actor)), 200, 0);
        world.follows.remove(followKey(actor.id, target));
    }

    private void opCreatePost(World world) throws Exception {
        world.lastOp = "createPost";
        UserState actor = world.randomAliveUser();
        String visibility = world.randomVisibility();
        List<String> tagInputs = world.randomTagInputs();
        String content = world.randomCleanText();
        boolean embedHigh = world.rnd.nextInt(4) == 0;
        boolean embedSoft = !embedHigh && world.rnd.nextInt(6) == 0;
        if (embedHigh || embedSoft) {
            content = content + " " + world.maybeCased(embedHigh ? world.highWord : world.softWord);
            world.lastOp = "createPost(sensitive=" + (embedHigh ? "HIGH" : "NORMAL") + ")";
        }
        Map<String, Object> body = new HashMap<>();
        body.put("title", world.randomCleanText());
        body.put("content", content);
        body.put("visibility", visibility);
        body.put("tagNames", tagInputs);
        body.put("assetIds", List.of());
        if (embedHigh || embedSoft) {
            // 发帖对 HIGH 与 NORMAL 敏感词一视同仁硬拦截，且不落库。
            perform(
                    post("/api/v1/posts")
                            .headers(auth(actor))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body)),
                    400,
                    30004);
            return;
        }
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .headers(auth(actor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(ok())
                .andReturn();
        UUID postId = UUID.fromString(jsonText(result, "/data/postId"));
        createdPostIds.add(postId);
        Set<String> normalizedTags = new HashSet<>();
        for (String tagInput : tagInputs) {
            String normalized = normalizeTag(tagInput);
            if (!normalized.isEmpty()) {
                normalizedTags.add(normalized);
                createdTagNames.add(normalized);
            }
        }
        world.posts.put(postId, new PostState(postId, actor.id, visibility, "PUBLISHED", normalizedTags));
    }

    private void opUpdatePost(World world) throws Exception {
        world.lastOp = "updatePost";
        if (world.posts.isEmpty()) {
            return;
        }
        PostState post = world.randomPost();
        UserState author = world.aliveUserByIdOrNull(post.authorId);
        UserState actor = author != null && world.rnd.nextInt(10) < 7 ? author : world.randomAliveUser();
        String visibility = world.randomVisibility();
        String title = world.randomCleanText();
        List<String> tagInputs = world.randomTagInputs();
        boolean embedHigh = world.rnd.nextInt(8) == 0;
        Map<String, Object> body = new HashMap<>();
        body.put("title", embedHigh ? title + " " + world.maybeCased(world.highWord) : title);
        body.put("content", world.randomCleanText());
        body.put("visibility", visibility);
        body.put("tagNames", tagInputs);
        body.put("assetIds", List.of());
        // 按 10% 概率打向不存在的作品：请求体仍需完整，否则参数绑定先于控制器拒绝。
        UUID postId = world.rnd.nextInt(10) == 0 ? UuidV7Generator.generate() : post.id;
        ResultActions actions = mockMvc.perform(put("/api/v1/posts/{postId}", postId)
                .headers(auth(actor))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
        if (!postId.equals(post.id) || !actor.id.equals(post.authorId) || "DELETED".equals(post.status)) {
            world.lastOp = "updatePost(missing=" + !postId.equals(post.id) + ")";
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        if (embedHigh) {
            world.lastOp = "updatePost(sensitive=HIGH)";
            actions.andExpect(status().is(400)).andExpect(bizCode(30004));
            return;
        }
        actions.andExpect(ok());
        post.visibility = visibility;
        post.tags.clear();
        for (String tagInput : tagInputs) {
            String normalized = normalizeTag(tagInput);
            if (!normalized.isEmpty()) {
                post.tags.add(normalized);
                createdTagNames.add(normalized);
            }
        }
    }

    private void opAuthorDeletePost(World world) throws Exception {
        world.lastOp = "authorDeletePost";
        if (world.posts.isEmpty()) {
            return;
        }
        PostState post = world.randomPost();
        UserState author = world.aliveUserByIdOrNull(post.authorId);
        UserState actor = author != null && world.rnd.nextInt(10) < 7 ? author : world.randomAliveUser();
        ResultActions actions =
                mockMvc.perform(delete("/api/v1/posts/{postId}", post.id).headers(auth(actor)));
        if (!actor.id.equals(post.authorId)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        // 作者重复删帖幂等成功；删除只改 status。
        actions.andExpect(ok());
        post.status = "DELETED";
    }

    private void opAdminPostGovernance(World world) throws Exception {
        int kind = world.rnd.nextInt(4);
        if (kind == 0) {
            opAdminTakedownPost(world);
        } else if (kind == 1) {
            opAdminRestorePost(world);
        } else {
            opAdminSoftDeletePost(world);
        }
    }

    private void opAdminTakedownPost(World world) throws Exception {
        world.lastOp = "adminTakedownPost";
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions = mockMvc.perform(
                post("/api/v1/admin/posts/{postId}/takedown", postId).headers(bearerHeaders(world.adminToken)));
        if (post == null || "PRIVATE".equals(post.visibility) || !"PUBLISHED".equals(post.status)) {
            // 私密作品对后台治理统一 30001 且不改变状态；已下架/已删作品不可重复下架。
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        actions.andExpect(ok());
        post.status = "TAKEDOWN";
    }

    private void opAdminRestorePost(World world) throws Exception {
        world.lastOp = "adminRestorePost";
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions = mockMvc.perform(
                post("/api/v1/admin/posts/{postId}/restore", postId).headers(bearerHeaders(world.adminToken)));
        if (post == null || "PRIVATE".equals(post.visibility) || !"TAKEDOWN".equals(post.status)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        actions.andExpect(ok());
        post.status = "PUBLISHED";
    }

    private void opAdminSoftDeletePost(World world) throws Exception {
        world.lastOp = "adminSoftDeletePost";
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions = mockMvc.perform(
                delete("/api/v1/admin/posts/{postId}", postId).headers(bearerHeaders(world.adminToken)));
        if (post == null || "PRIVATE".equals(post.visibility) || "DELETED".equals(post.status)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        actions.andExpect(ok());
        post.status = "DELETED";
    }

    private void opLike(World world) throws Exception {
        world.lastOp = "like";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions =
                mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId).headers(auth(actor)));
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        JsonNode data = expectOk(actions);
        world.likes.add(interactionKey(actor.id, postId));
        assertTrue(data.path("liked").asBoolean(), "点赞后 liked 应为 true");
    }

    private void opUnlike(World world) throws Exception {
        world.lastOp = "unlike";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions =
                mockMvc.perform(delete("/api/v1/posts/{postId}/likes", postId).headers(auth(actor)));
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        actions.andExpect(ok());
        world.likes.remove(interactionKey(actor.id, postId));
    }

    private void opCollect(World world) throws Exception {
        world.lastOp = "collect";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        ResultActions actions =
                mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId).headers(auth(actor)));
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        actions.andExpect(ok());
        world.collects.add(interactionKey(actor.id, postId));
    }

    private void opUncollect(World world) throws Exception {
        world.lastOp = "uncollect";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        String key = interactionKey(actor.id, postId);
        ResultActions actions = mockMvc.perform(
                delete("/api/v1/posts/{postId}/collects", postId).headers(auth(actor)));
        if (post == null) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        if (!world.canInteract(actor.id, post)) {
            // 契约（已决方案 A）：作品失效后本人仍可清理自己的收藏行；无行则与不可见作品同响应。
            if (world.collects.contains(key)) {
                actions.andExpect(ok());
                world.collects.remove(key);
            } else {
                actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            }
            return;
        }
        actions.andExpect(ok());
        world.collects.remove(key);
    }

    private void opRate(World world) throws Exception {
        world.lastOp = "rate";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        int score = world.rnd.nextInt(5) + 1;
        boolean outOfRange = world.rnd.nextInt(10) == 0;
        if (outOfRange) {
            score = world.rnd.nextBoolean() ? 0 : 6;
            world.lastOp = "rate(outOfRange=" + score + ")";
        }
        ResultActions actions = mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                .headers(auth(actor))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("score", score))));
        if (outOfRange) {
            // 评分范围校验先于作品可见性与自评检查。
            actions.andExpect(status().is(400)).andExpect(bizCode(40002));
            return;
        }
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        if (post.authorId.equals(actor.id)) {
            actions.andExpect(status().is(400)).andExpect(bizCode(40001));
            return;
        }
        JsonNode data = expectOk(actions);
        world.ratings.put(interactionKey(actor.id, postId), score);
        assertEquals(score, data.path("myScore").asInt(), "评分后 myScore 应回显当前分");
    }

    private void opCommentLike(World world) throws Exception {
        world.lastOp = "commentLike";
        UserState actor = world.randomAliveUser();
        UUID commentId = world.randomCommentIdOrMissing();
        CommentState comment = world.comments.get(commentId);
        ResultActions actions = mockMvc.perform(
                post("/api/v1/comments/{commentId}/likes", commentId).headers(auth(actor)));
        if (!world.canInteractComment(actor.id, comment)) {
            world.lastOp = "commentLike(denied)";
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        JsonNode data = expectOk(actions);
        world.commentLikes.add(interactionKey(actor.id, commentId));
        assertEquals(world.commentLikeCountOf(commentId), data.path("likeCount").asInt(), "评论点赞后 likeCount 应与真值一致");
        assertTrue(data.path("liked").asBoolean(), "评论点赞后 liked 应为 true");
    }

    private void opCommentUnlike(World world) throws Exception {
        world.lastOp = "commentUnlike";
        UserState actor = world.randomAliveUser();
        UUID commentId = world.randomCommentIdOrMissing();
        CommentState comment = world.comments.get(commentId);
        ResultActions actions = mockMvc.perform(
                delete("/api/v1/comments/{commentId}/likes", commentId).headers(auth(actor)));
        if (!world.canInteractComment(actor.id, comment)) {
            world.lastOp = "commentUnlike(denied)";
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        JsonNode data = expectOk(actions);
        world.commentLikes.remove(interactionKey(actor.id, commentId));
        assertEquals(world.commentLikeCountOf(commentId), data.path("likeCount").asInt(), "取消点赞后 likeCount 应与真值一致");
        assertFalse(data.path("liked").asBoolean(), "取消点赞后 liked 应为 false");
    }

    private void opCommentReport(World world) throws Exception {
        world.lastOp = "commentReport";
        UserState actor = world.randomAliveUser();
        UUID commentId = world.randomCommentIdOrMissing();
        CommentState comment = world.comments.get(commentId);
        boolean blankReason = world.rnd.nextInt(12) == 0;
        String reason = blankReason ? "   " : "举报-" + world.randomCleanText();
        ResultActions actions = mockMvc.perform(post("/api/v1/comments/{commentId}/reports", commentId)
                .headers(auth(actor))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
        if (blankReason) {
            world.lastOp = "commentReport(blankReason)";
            actions.andExpect(status().is(400)).andExpect(bizCode(10400));
            return;
        }
        if (!world.canInteractComment(actor.id, comment)) {
            world.lastOp = "commentReport(denied)";
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        if (comment.userId.equals(actor.id)) {
            world.lastOp = "commentReport(self)";
            actions.andExpect(status().is(400)).andExpect(bizCode(40004));
            return;
        }
        expectOk(actions);
        world.commentReports.add(interactionKey(actor.id, commentId));
    }

    private void opCreateRootComment(World world) throws Exception {
        world.lastOp = "createRootComment";
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        String content = world.randomCommentContent();
        ResultActions actions = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                .headers(auth(actor))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("content", content))));
        if (containsWord(content, world.highWord)) {
            world.lastOp = "createRootComment(sensitive=HIGH)";
            // DFA 高危词在作品可见性校验之前硬拦截。
            actions.andExpect(status().is(400)).andExpect(bizCode(30004));
            return;
        }
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        MvcResult result = actions.andExpect(ok()).andReturn();
        UUID commentId = UUID.fromString(jsonText(result, "/data/commentId"));
        String status = containsWord(content, world.softWord) ? "SHADOW_HIDDEN" : "NORMAL";
        world.comments.put(
                commentId, new CommentState(commentId, postId, actor.id, null, status, world.nextCommentSeq++));
    }

    private void opCreateReplyComment(World world) throws Exception {
        world.lastOp = "createReplyComment";
        if (world.comments.isEmpty()) {
            opCreateRootComment(world);
            return;
        }
        UserState actor = world.randomAliveUser();
        UUID postId = world.randomPostIdOrMissing();
        PostState post = world.posts.get(postId);
        CommentState parent;
        if (post == null || world.commentsOf(postId).isEmpty()) {
            // 目标作品没有可挂载评论时退化为「向任意已有评论所在作品追评」。
            parent = world.randomComment();
            postId = parent.postId;
            post = world.posts.get(postId);
        } else {
            parent = world.randomCommentOf(postId);
        }
        String content = world.randomCommentContent();
        ResultActions actions = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                .headers(auth(actor))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        objectMapper.writeValueAsString(Map.of("parentId", parent.id.toString(), "content", content))));
        if (containsWord(content, world.highWord)) {
            world.lastOp = "createReplyComment(sensitive=HIGH)";
            actions.andExpect(status().is(400)).andExpect(bizCode(30004));
            return;
        }
        if (post == null || !world.canInteract(actor.id, post)) {
            actions.andExpect(status().is(404)).andExpect(bizCode(30001));
            return;
        }
        CommentState root = parent.rootId == null ? null : world.comments.get(parent.rootId);
        boolean parentNormal = "NORMAL".equals(parent.status) && parent.postId.equals(postId);
        boolean rootNormal = parent.rootId == null || (root != null && "NORMAL".equals(root.status));
        if (!parentNormal || !rootNormal) {
            world.lastOp = "createReplyComment(hiddenParent=" + parent.status + ")";
            // 隐藏/下架/已删/跨作品的父或根楼层统一 40003 拒绝追评。
            actions.andExpect(status().is(400)).andExpect(bizCode(40003));
            return;
        }
        MvcResult result = actions.andExpect(ok()).andReturn();
        UUID commentId = UUID.fromString(jsonText(result, "/data/commentId"));
        String status = containsWord(content, world.softWord) ? "SHADOW_HIDDEN" : "NORMAL";
        world.comments.put(
                commentId,
                new CommentState(
                        commentId,
                        postId,
                        actor.id,
                        parent.rootId == null ? parent.id : parent.rootId,
                        status,
                        world.nextCommentSeq++));
    }

    private void opFrontDeleteComment(World world) throws Exception {
        world.lastOp = "frontDeleteComment";
        if (world.comments.isEmpty()) {
            return;
        }
        CommentState comment = world.randomComment();
        UserState commentAuthor = world.aliveUserByIdOrNull(comment.userId);
        UserState actor = commentAuthor != null && world.rnd.nextInt(10) < 7 ? commentAuthor : world.randomAliveUser();
        ResultActions actions = mockMvc.perform(
                delete("/api/v1/comments/{commentId}", comment.id).headers(auth(actor)));
        if ("DELETED".equals(comment.status)) {
            world.lastOp = "frontDeleteComment(alreadyDeleted)";
            // 已删终态（含作者重复自删）统一按不存在响应。
            actions.andExpect(status().is(404)).andExpect(bizCode(10404));
            return;
        }
        PostState post = world.posts.get(comment.postId);
        if (!actor.id.equals(comment.userId)) {
            boolean postViewable = post != null && world.canView(actor.id, post);
            boolean commentVisible = postViewable && isCommentVisibleTo(actor.id, comment);
            CommentState root = comment.rootId == null ? null : world.comments.get(comment.rootId);
            boolean rootVisible = comment.rootId == null || (root != null && isCommentVisibleTo(actor.id, root));
            if (!commentVisible || !rootVisible) {
                world.lastOp = "frontDeleteComment(nonAuthorInvisible)";
                actions.andExpect(status().is(404)).andExpect(bizCode(10404));
                return;
            }
            world.lastOp = "frontDeleteComment(nonAuthorForbidden)";
            actions.andExpect(status().is(403)).andExpect(bizCode(20003));
            return;
        }
        actions.andExpect(ok());
        comment.status = "DELETED";
    }

    private static boolean isCommentVisibleTo(UUID viewerId, CommentState target) {
        if ("NORMAL".equals(target.status)) {
            return true;
        }
        if ("DELETED".equals(target.status)) {
            return false;
        }
        return viewerId != null && viewerId.equals(target.userId);
    }

    private void opAdminCommentGovernance(World world) throws Exception {
        if (world.rnd.nextInt(3) != 0) {
            opAdminCommentTakedown(world);
        } else {
            opAdminCommentRestore(world);
        }
    }

    private void opAdminCommentTakedown(World world) throws Exception {
        world.lastOp = "adminCommentTakedown";
        if (world.comments.isEmpty()) {
            return;
        }
        CommentState comment = world.randomComment();
        PostState post = world.posts.get(comment.postId);
        ResultActions actions = mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", comment.id)
                .headers(bearerHeaders(world.adminToken)));
        if ("DELETED".equals(comment.status) || post == null || "PRIVATE".equals(post.visibility)) {
            world.lastOp = "adminCommentTakedown(rejected status=" + comment.status + " post="
                    + (post == null ? "missing" : post.visibility) + ")";
            // 用户自删终态与私密作品评论对后台统一按不存在响应。
            actions.andExpect(status().is(404)).andExpect(bizCode(10404));
            return;
        }
        // NORMAL / SHADOW_HIDDEN 转 TAKEDOWN，已是 TAKEDOWN 幂等成功。
        actions.andExpect(ok());
        comment.status = "TAKEDOWN";
    }

    private void opAdminCommentRestore(World world) throws Exception {
        world.lastOp = "adminCommentRestore";
        if (world.comments.isEmpty()) {
            return;
        }
        CommentState comment = world.randomComment();
        PostState post = world.posts.get(comment.postId);
        ResultActions actions = mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", comment.id)
                .headers(bearerHeaders(world.adminToken)));
        if (post == null || "PRIVATE".equals(post.visibility)) {
            world.lastOp = "adminCommentRestore(privatePost)";
            actions.andExpect(status().is(404)).andExpect(bizCode(10404));
            return;
        }
        if ("DELETED".equals(comment.status)) {
            world.lastOp = "adminCommentRestore(deletedComment)";
            // 用户自删是不可逆终态，禁止后台复活。
            actions.andExpect(status().is(400)).andExpect(bizCode(10400));
            return;
        }
        // SHADOW_HIDDEN / TAKEDOWN 恢复为 NORMAL，已是 NORMAL 幂等成功。
        actions.andExpect(ok());
        comment.status = "NORMAL";
    }

    private void opAdminSoftDeleteUser(World world) throws Exception {
        world.lastOp = "adminSoftDeleteUser";
        world.softDeleteUserDone = true;
        if (world.rnd.nextInt(5) == 0) {
            world.lastOp = "adminSoftDeleteUser(missing)";
            perform(
                    delete("/api/v1/admin/users/{userId}", UuidV7Generator.generate())
                            .headers(bearerHeaders(world.adminToken)),
                    404,
                    50002);
            return;
        }
        UserState victim = world.randomAliveUser();
        perform(delete("/api/v1/admin/users/{userId}", victim.id).headers(bearerHeaders(world.adminToken)), 200, 0);
        victim.alive = false;
        // 级联真值：双向关注移除；全部作品与评论置 DELETED；他人作品上的赞/藏/评分清零。
        world.follows.removeIf(edge -> edge.startsWith(victim.id + ">") || edge.endsWith(">" + victim.id));
        for (PostState post : world.posts.values()) {
            if (post.authorId.equals(victim.id)) {
                post.status = "DELETED";
            }
        }
        for (CommentState comment : world.comments.values()) {
            if (comment.userId.equals(victim.id)) {
                comment.status = "DELETED";
            }
        }
        world.likes.removeIf(key -> key.startsWith(victim.id + "|"));
        world.collects.removeIf(key -> key.startsWith(victim.id + "|"));
        world.ratings.keySet().removeIf(key -> key.startsWith(victim.id + "|"));
        world.commentLikes.removeIf(key -> key.startsWith(victim.id + "|"));
        world.commentReports.removeIf(key -> key.startsWith(victim.id + "|"));
    }

    // ------------------------------------------------------------------ 全量不变量对拍

    private void assertWorldMatchesOracle(World world) throws Exception {
        assertVisibilityMatrixAndStats(world);
        assertCommentListsMatchOracle(world);
        assertCollectionPlaceholders(world);
        assertAdminEndpointsLeakNoPrivatePosts(world);
        assertFollowListsStayHealthy(world);
    }

    /** 不变量 B2：评论 HOT 列表可见性、点赞计数与 liked 状态逐项对拍真值模型。 */
    private void assertCommentListsMatchOracle(World world) throws Exception {
        Set<UUID> postsWithComments = new HashSet<>();
        for (CommentState comment : world.comments.values()) {
            postsWithComments.add(comment.postId);
        }
        Comparator<CommentState> hotOrder = Comparator.comparingLong(
                        (CommentState comment) -> world.commentLikeCountOf(comment.id))
                .reversed()
                .thenComparing(Comparator.comparingLong((CommentState comment) -> comment.createdSeq)
                        .reversed());
        for (UUID postId : postsWithComments) {
            PostState post = world.posts.get(postId);
            for (UserState viewer : world.aliveUsers()) {
                MockHttpServletRequestBuilder request = get("/api/v1/public/posts/{postId}/comments", postId)
                        .param("sort", "HOT")
                        .param("page", "1")
                        .param("pageSize", "100")
                        .headers(auth(viewer));
                if (post == null || !world.canView(viewer.id, post)) {
                    mockMvc.perform(request).andExpect(status().is(404)).andExpect(bizCode(30001));
                    continue;
                }
                JsonNode data = expectOk(mockMvc.perform(request));
                List<CommentState> expectedRoots = world.comments.values().stream()
                        .filter(comment -> comment.postId.equals(postId)
                                && comment.rootId == null
                                && isCommentVisibleTo(viewer.id, comment))
                        .sorted(hotOrder)
                        .toList();
                String where = "post " + postId + " viewer " + viewer.account + " HOT";
                assertEquals(expectedRoots.size(), data.path("total").asInt(), where + " total");
                JsonNode items = data.path("items");
                assertEquals(expectedRoots.size(), items.size(), where + " items");
                for (int i = 0; i < expectedRoots.size(); i++) {
                    CommentState expected = expectedRoots.get(i);
                    JsonNode item = items.get(i);
                    assertEquals(expected.id.toString(), item.path("commentId").asText(), where + " 第 " + i + " 项排序");
                    assertEquals(
                            world.commentLikeCountOf(expected.id),
                            item.path("likeCount").asInt(),
                            where + " root " + expected.id + " likeCount");
                    assertEquals(
                            world.commentLikes.contains(interactionKey(viewer.id, expected.id)),
                            item.path("liked").asBoolean(),
                            where + " root " + expected.id + " liked");
                    for (JsonNode reply : item.path("replies")) {
                        UUID replyId = UUID.fromString(reply.path("commentId").asText());
                        CommentState replyState = world.comments.get(replyId);
                        assertNotNull(replyState, "未知预览回复 " + replyId);
                        assertEquals(
                                world.commentLikeCountOf(replyId),
                                reply.path("likeCount").asInt(),
                                where + " reply " + replyId + " likeCount");
                        assertEquals(
                                world.commentLikes.contains(interactionKey(viewer.id, replyId)),
                                reply.path("liked").asBoolean(),
                                where + " reply " + replyId + " liked");
                    }
                }
            }
        }
    }

    /** 不变量 A + B：作品可见性矩阵与冗余计数/均分零漂移。 */
    private void assertVisibilityMatrixAndStats(World world) throws Exception {
        List<UserState> identities = new ArrayList<>();
        identities.add(null);
        identities.addAll(world.aliveUsers());
        for (UserState viewer : identities) {
            UUID viewerId = viewer == null ? null : viewer.id;
            Set<String> expectedFeedIds = new HashSet<>();
            for (PostState post : world.posts.values()) {
                MockHttpServletRequestBuilder request = get("/api/v1/public/posts/{postId}", post.id);
                if (viewer != null) {
                    request = request.headers(auth(viewer));
                }
                ResultActions actions = mockMvc.perform(request);
                if (world.canView(viewerId, post)) {
                    JsonNode data = expectOk(actions);
                    assertStatsExact(world, viewer, post, data);
                } else {
                    actions.andExpect(status().is(404)).andExpect(bizCode(30001));
                }
                if (world.feedVisible(viewerId, post)) {
                    expectedFeedIds.add(post.id.toString());
                }
            }
            // 发现流：可见必出现、不可见绝不出现在列表页。
            MockHttpServletRequestBuilder feedRequest =
                    get("/api/v1/public/posts").param("page", "1").param("pageSize", "100");
            if (viewer != null) {
                feedRequest = feedRequest.headers(auth(viewer));
            }
            JsonNode feed = expectOk(mockMvc.perform(feedRequest));
            Set<String> actualFeedIds = new HashSet<>();
            for (JsonNode item : feed.path("items")) {
                actualFeedIds.add(item.path("postId").asText());
            }
            for (String expectedId : expectedFeedIds) {
                assertTrue(
                        actualFeedIds.contains(expectedId), "发现流应包含对 " + viewerName(viewer) + " 可见的作品 " + expectedId);
            }
            for (String actualId : actualFeedIds) {
                PostState post = world.posts.get(UUID.fromString(actualId));
                if (post != null) {
                    assertTrue(
                            world.feedVisible(viewerId, post), "发现流对 " + viewerName(viewer) + " 泄漏了不可见作品 " + actualId);
                }
            }
            if (viewer != null) {
                assertFollowingFeedMatchesOracle(world, viewer);
            }
        }
    }

    private void assertFollowingFeedMatchesOracle(World world, UserState viewer) throws Exception {
        Set<String> expectedIds = new HashSet<>();
        for (PostState post : world.posts.values()) {
            if (world.follows.contains(followKey(viewer.id, post.authorId)) && world.feedVisible(viewer.id, post)) {
                expectedIds.add(post.id.toString());
            }
        }
        JsonNode feed = expectOk(mockMvc.perform(get("/api/v1/posts/following")
                .param("page", "1")
                .param("pageSize", "100")
                .headers(auth(viewer))));
        Set<String> actualIds = new HashSet<>();
        for (JsonNode item : feed.path("items")) {
            actualIds.add(item.path("postId").asText());
        }
        assertEquals(expectedIds, actualIds, viewer.account + " 关注流应精确等于已关注作者的可见作品集合");
    }

    private void assertStatsExact(World world, UserState viewer, PostState post, JsonNode data) {
        String where = "post " + post.id + " viewer " + viewerName(viewer);
        JsonNode stats = data.path("stats");
        assertEquals(world.likeCountOf(post.id), stats.path("likeCount").asInt(), where + " likeCount");
        assertEquals(world.collectCountOf(post.id), stats.path("collectCount").asInt(), where + " collectCount");
        assertEquals(
                world.publicCommentCountOf(post.id), stats.path("commentCount").asInt(), where + " commentCount");
        assertEquals(world.ratingCountOf(post.id), stats.path("ratingCount").asInt(), where + " ratingCount");
        assertEquals(
                0,
                world.expectedRatingAvg(post.id)
                        .compareTo(stats.path("ratingAvg").decimalValue()),
                where + " ratingAvg");

        if (viewer == null) {
            assertTrue(
                    data.path("currentUser").isNull()
                            || data.path("currentUser").isMissingNode(),
                    where + " 游客不应有 currentUser");
            return;
        }
        JsonNode currentUser = data.path("currentUser");
        assertTrue(currentUser.isObject(), where + " 登录态应回显 currentUser");
        String viewerPostKey = interactionKey(viewer.id, post.id);
        assertEquals(
                world.likes.contains(viewerPostKey), currentUser.path("liked").asBoolean(), where + " liked");
        assertEquals(
                world.collects.contains(viewerPostKey),
                currentUser.path("collected").asBoolean(),
                where + " collected");
        assertEquals(
                world.follows.contains(followKey(viewer.id, post.authorId)),
                currentUser.path("followingAuthor").asBoolean(),
                where + " followingAuthor");
        assertEquals(
                world.isMutual(viewer.id, post.authorId),
                currentUser.path("mutualFollow").asBoolean(),
                where + " mutualFollow");
        Integer expectedRating = world.ratings.get(viewerPostKey);
        JsonNode myRating = currentUser.path("myRating");
        if (expectedRating == null) {
            assertTrue(myRating.isNull() || myRating.isMissingNode(), where + " myRating 应为空");
        } else {
            assertEquals(expectedRating.intValue(), myRating.asInt(), where + " myRating");
        }
    }

    /** 不变量 C：收藏夹定长脱敏占位，零侧信道泄漏。 */
    private void assertCollectionPlaceholders(World world) throws Exception {
        for (UserState viewer : world.aliveUsers()) {
            Set<String> expectedPostIds = new HashSet<>();
            for (PostState post : world.posts.values()) {
                if (world.collects.contains(interactionKey(viewer.id, post.id))) {
                    expectedPostIds.add(post.id.toString());
                }
            }
            JsonNode data = expectOk(mockMvc.perform(get("/api/v1/me/collections")
                    .param("page", "1")
                    .param("pageSize", "100")
                    .headers(auth(viewer))));
            assertEquals(expectedPostIds.size(), data.path("total").asInt(), viewer.account + " 收藏夹定长计数");
            Set<String> actualPostIds = new HashSet<>();
            for (JsonNode item : data.path("items")) {
                String postId = item.path("postId").asText();
                actualPostIds.add(postId);
                PostState post = world.posts.get(UUID.fromString(postId));
                assertNotNull(post, "收藏夹不应出现本轮之外的陌生作品 " + postId);
                boolean available = world.canView(viewer.id, post);
                assertEquals(available, item.path("available").asBoolean(), viewer.account + " 收藏 " + postId);
                if (available) {
                    assertFalse(item.path("title").isNull(), "可用收藏应回显标题 " + postId);
                    assertFalse(item.path("postType").isNull(), "可用收藏应回显形态 " + postId);
                    assertFalse(item.path("likeCount").isNull(), "可用收藏应回显统计 " + postId);
                } else {
                    assertTrue(item.path("title").isNull(), "失效收藏不得泄漏标题 " + postId);
                    assertTrue(item.path("content").isNull(), "失效收藏不得泄漏正文 " + postId);
                    assertTrue(item.path("postType").isNull(), "失效收藏不得泄漏形态 " + postId);
                    assertTrue(item.path("likeCount").isNull(), "失效收藏不得泄漏点赞数 " + postId);
                    assertTrue(item.path("collectCount").isNull(), "失效收藏不得泄漏收藏数 " + postId);
                    assertTrue(item.path("commentCount").isNull(), "失效收藏不得泄漏评论数 " + postId);
                }
            }
            assertEquals(expectedPostIds, actualPostIds, viewer.account + " 收藏夹条目集合");
        }
    }

    /** 不变量 D：后台任何列表、评论归属与高分榜绝不包含当前 PRIVATE 作品。 */
    private void assertAdminEndpointsLeakNoPrivatePosts(World world) throws Exception {
        Set<String> privateIds = new HashSet<>();
        for (PostState post : world.posts.values()) {
            if ("PRIVATE".equals(post.visibility)) {
                privateIds.add(post.id.toString());
            }
        }
        Set<String> adminPostIds = new HashSet<>();
        for (JsonNode item : pagedItems(world.adminToken, "/api/v1/admin/posts")) {
            adminPostIds.add(item.path("postId").asText());
        }
        Set<String> adminCommentPostIds = new HashSet<>();
        for (JsonNode item : pagedItems(world.adminToken, "/api/v1/admin/comments")) {
            adminCommentPostIds.add(item.path("postId").asText());
            UUID commentId = UUID.fromString(item.path("commentId").asText());
            if (world.comments.containsKey(commentId)) {
                assertEquals(
                        world.commentReportCountOf(commentId),
                        item.path("reportCount").asInt(),
                        "后台评论 reportCount 应与真值一致: " + commentId);
            }
        }
        JsonNode overview =
                expectOk(mockMvc.perform(get("/api/v1/admin/stats/overview").headers(bearerHeaders(world.adminToken))));
        Set<String> topRatedIds = new HashSet<>();
        for (JsonNode top : overview.path("topRatedPosts")) {
            topRatedIds.add(top.path("postId").asText());
        }
        for (String privateId : privateIds) {
            assertFalse(adminPostIds.contains(privateId), "后台作品列表泄漏私密作品 " + privateId);
            assertFalse(adminCommentPostIds.contains(privateId), "后台评论列表泄漏私密作品评论 " + privateId);
            assertFalse(topRatedIds.contains(privateId), "后台高分榜泄漏私密作品 " + privateId);
        }
        // 后台标签列表可访问且不抛错（不携带任何作品 ID）。
        expectOk(mockMvc.perform(get("/api/v1/admin/tags")
                .param("page", "1")
                .param("pageSize", "100")
                .headers(bearerHeaders(world.adminToken))));
    }

    /** 软删级联后所有存活用户的粉丝/关注列表照常 200，无孤儿指针炸 500。 */
    private void assertFollowListsStayHealthy(World world) throws Exception {
        for (UserState viewer : world.aliveUsers()) {
            expectOk(mockMvc.perform(get("/api/v1/public/users/{userId}/followers", viewer.id)));
            expectOk(mockMvc.perform(get("/api/v1/public/users/{userId}/following", viewer.id)));
        }
    }

    private List<JsonNode> pagedItems(String adminToken, String path) throws Exception {
        List<JsonNode> items = new ArrayList<>();
        for (int page = 1; page <= 20; page++) {
            JsonNode data = expectOk(mockMvc.perform(get(path)
                    .param("page", String.valueOf(page))
                    .param("pageSize", "100")
                    .headers(bearerHeaders(adminToken))));
            data.path("items").forEach(items::add);
            if (!data.path("hasMore").asBoolean()) {
                break;
            }
        }
        return items;
    }

    // ------------------------------------------------------------------ HTTP 辅助

    private JsonNode perform(MockHttpServletRequestBuilder builder, int expectedStatus, int expectedCode)
            throws Exception {
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private JsonNode expectOk(ResultActions actions) throws Exception {
        MvcResult result = actions.andExpect(ok()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private static org.springframework.test.web.servlet.ResultMatcher ok() {
        return org.springframework.test.web.servlet.ResultMatcher.matchAll(
                status().is(200), jsonPath("$.code").value(0));
    }

    private static org.springframework.test.web.servlet.ResultMatcher bizCode(int expected) {
        return jsonPath("$.code").value(expected);
    }

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(ok())
                .andReturn();
        return jsonText(result, "/data/token");
    }

    private String jsonText(MvcResult result, String pointer) throws Exception {
        JsonNode node =
                objectMapper.readTree(result.getResponse().getContentAsString()).at(pointer);
        assertTrue(node.isTextual(), "响应缺少字段 " + pointer + ": " + node);
        return node.asText();
    }

    /** 与 DFA 同口径的子串命中判定：忽略大小写。 */
    private static boolean containsWord(String text, String word) {
        return text.toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT));
    }

    private static HttpHeaders auth(UserState user) {
        return bearerHeaders(user.token);
    }

    private static HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        return headers;
    }

    private static String viewerName(UserState viewer) {
        return viewer == null ? "guest" : viewer.account;
    }

    private static String followKey(UUID follower, UUID followee) {
        return follower + ">" + followee;
    }

    private static String interactionKey(UUID userId, UUID postId) {
        return userId + "|" + postId;
    }

    /** 与服务端同口径的标签归一化：去首尾空白、剥前导 #、转小写。 */
    private static String normalizeTag(String raw) {
        return raw.strip().replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ 真值模型

    private static final class World {
        final SplittableRandom rnd;
        final String prefix;
        final List<UserState> users = new ArrayList<>();
        final Map<UUID, PostState> posts = new LinkedHashMap<>();
        final Map<UUID, CommentState> comments = new LinkedHashMap<>();
        final Set<String> follows = new HashSet<>();
        final Set<String> likes = new HashSet<>();
        final Set<String> collects = new HashSet<>();
        final Map<String, Integer> ratings = new HashMap<>();
        final Set<String> commentLikes = new HashSet<>();
        final Set<String> commentReports = new HashSet<>();
        final List<String> tagPool = new ArrayList<>();
        long nextCommentSeq;
        String adminToken;
        String highWord;
        String softWord;
        String lastOp = "setup";
        boolean softDeleteUserDone;

        World(long seed) {
            this.rnd = new SplittableRandom(seed);
            this.prefix = "fz"
                    + UuidV7Generator.generate().toString().replace("-", "").substring(24);
            for (String base : List.of("cat", "food", "code", "trip")) {
                tagPool.add(prefix + base);
            }
        }

        List<UserState> aliveUsers() {
            return users.stream().filter(user -> user.alive).toList();
        }

        boolean hasDeletedUser() {
            return users.size() > aliveUsers().size();
        }

        UUID randomDeletedUserId() {
            List<UserState> deleted = users.stream().filter(user -> !user.alive).toList();
            return deleted.get(rnd.nextInt(deleted.size())).id;
        }

        UserState randomAliveUser() {
            List<UserState> alive = aliveUsers();
            return alive.get(rnd.nextInt(alive.size()));
        }

        UserState randomAliveUserExcluding(UserState excluded) {
            List<UserState> alive = aliveUsers();
            if (alive.size() <= 1) {
                return excluded;
            }
            UserState picked;
            do {
                picked = alive.get(rnd.nextInt(alive.size()));
            } while (picked.id.equals(excluded.id));
            return picked;
        }

        UserState aliveUserByIdOrNull(UUID userId) {
            return users.stream()
                    .filter(user -> user.id.equals(userId) && user.alive)
                    .findFirst()
                    .orElse(null);
        }

        PostState randomPost() {
            if (posts.isEmpty()) {
                return null;
            }
            List<PostState> all = new ArrayList<>(posts.values());
            return all.get(rnd.nextInt(all.size()));
        }

        UUID randomPostIdOrMissing() {
            PostState post = randomPost();
            if (post == null || rnd.nextInt(10) == 0) {
                return UuidV7Generator.generate();
            }
            return post.id;
        }

        List<CommentState> commentsOf(UUID postId) {
            return comments.values().stream()
                    .filter(comment -> comment.postId.equals(postId))
                    .toList();
        }

        CommentState randomCommentOf(UUID postId) {
            List<CommentState> candidates = commentsOf(postId);
            return candidates.get(rnd.nextInt(candidates.size()));
        }

        CommentState randomComment() {
            List<CommentState> all = new ArrayList<>(comments.values());
            return all.get(rnd.nextInt(all.size()));
        }

        UUID randomCommentIdOrMissing() {
            if (comments.isEmpty() || rnd.nextInt(10) == 0) {
                return UuidV7Generator.generate();
            }
            return randomComment().id;
        }

        String randomVisibility() {
            return List.of("PUBLIC", "FRIENDS", "PRIVATE").get(rnd.nextInt(3));
        }

        String randomCleanText() {
            List<String> words = List.of("海风", "灯塔", "旅行日记", "sunset", "coffee", "代码笔记", "星空");
            int count = 1 + rnd.nextInt(3);
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < count; i++) {
                if (!text.isEmpty()) {
                    text.append(' ');
                }
                text.append(words.get(rnd.nextInt(words.size())));
            }
            return text.toString();
        }

        /** 随机评论内容：干净词为主，按概率夹带高危词或软隐藏词（含大小写变体测归一化）。 */
        String randomCommentContent() {
            String text = randomCleanText();
            int roll = rnd.nextInt(20);
            if (roll < 3) {
                return text + " " + maybeCased(highWord);
            }
            if (roll < 7) {
                return text + " " + maybeCased(softWord);
            }
            return text;
        }

        List<String> randomTagInputs() {
            int count = rnd.nextInt(4);
            List<String> inputs = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String base = tagPool.get(rnd.nextInt(tagPool.size()));
                int variant = rnd.nextInt(3);
                inputs.add(
                        switch (variant) {
                            case 0 -> base;
                            case 1 -> "##" + base.toUpperCase(Locale.ROOT);
                            default -> "#" + base;
                        });
            }
            return inputs;
        }

        String maybeCased(String word) {
            if (rnd.nextInt(3) != 0) {
                return word;
            }
            StringBuilder cased = new StringBuilder(word.length());
            for (char ch : word.toCharArray()) {
                cased.append(rnd.nextBoolean() ? Character.toUpperCase(ch) : ch);
            }
            return cased.toString();
        }

        boolean isMutual(UUID a, UUID b) {
            return follows.contains(followKey(a, b)) && follows.contains(followKey(b, a));
        }

        boolean canView(UUID viewerId, PostState post) {
            if ("DELETED".equals(post.status) || !isUserAlive(post.authorId)) {
                return false;
            }
            if (viewerId != null && viewerId.equals(post.authorId)) {
                return true;
            }
            if (!"PUBLISHED".equals(post.status)) {
                return false;
            }
            return switch (post.visibility) {
                case "PUBLIC" -> true;
                case "FRIENDS" -> viewerId != null && isMutual(viewerId, post.authorId);
                default -> false;
            };
        }

        boolean canInteract(UUID viewerId, PostState post) {
            return "PUBLISHED".equals(post.status) && canView(viewerId, post);
        }

        boolean canInteractComment(UUID viewerId, CommentState comment) {
            if (comment == null) {
                return false;
            }
            PostState post = posts.get(comment.postId);
            if (post == null || !canInteract(viewerId, post) || !"NORMAL".equals(comment.status)) {
                return false;
            }
            if (comment.rootId != null) {
                CommentState root = comments.get(comment.rootId);
                return root != null
                        && root.postId.equals(comment.postId)
                        && root.rootId == null
                        && "NORMAL".equals(root.status);
            }
            return true;
        }

        /** 列表页可见性：发现流/关注流只出 PUBLISHED，且 FRIENDS 需互关。 */
        boolean feedVisible(UUID viewerId, PostState post) {
            return "PUBLISHED".equals(post.status)
                    && isUserAlive(post.authorId)
                    && ("PUBLIC".equals(post.visibility)
                            || (viewerId != null && viewerId.equals(post.authorId))
                            || ("FRIENDS".equals(post.visibility)
                                    && viewerId != null
                                    && isMutual(viewerId, post.authorId)));
        }

        boolean isUserAlive(UUID userId) {
            return users.stream().anyMatch(user -> user.id.equals(userId) && user.alive);
        }

        int followerCountOf(UUID userId) {
            return (int)
                    follows.stream().filter(edge -> edge.endsWith(">" + userId)).count();
        }

        int likeCountOf(UUID postId) {
            return (int)
                    likes.stream().filter(key -> key.endsWith("|" + postId)).count();
        }

        int collectCountOf(UUID postId) {
            return (int)
                    collects.stream().filter(key -> key.endsWith("|" + postId)).count();
        }

        int publicCommentCountOf(UUID postId) {
            return (int) comments.values().stream()
                    .filter(comment -> comment.postId.equals(postId)
                            && "NORMAL".equals(comment.status)
                            && (comment.rootId == null || "NORMAL".equals(comments.get(comment.rootId).status)))
                    .count();
        }

        int commentLikeCountOf(UUID commentId) {
            return (int) commentLikes.stream()
                    .filter(key -> key.endsWith("|" + commentId))
                    .count();
        }

        int commentReportCountOf(UUID commentId) {
            return (int) commentReports.stream()
                    .filter(key -> key.endsWith("|" + commentId))
                    .count();
        }

        int ratingCountOf(UUID postId) {
            return (int) ratings.keySet().stream()
                    .filter(key -> key.endsWith("|" + postId))
                    .count();
        }

        BigDecimal expectedRatingAvg(UUID postId) {
            int sum = 0;
            int count = 0;
            for (Map.Entry<String, Integer> rating : ratings.entrySet()) {
                if (rating.getKey().endsWith("|" + postId)) {
                    sum += rating.getValue();
                    count++;
                }
            }
            if (count == 0) {
                return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            }
            return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
        }
    }

    private static final class UserState {
        final UUID id;
        final String account;
        final String token;
        volatile boolean alive = true;

        UserState(UUID id, String account, String token) {
            this.id = id;
            this.account = account;
            this.token = token;
        }
    }

    private static final class PostState {
        final UUID id;
        final UUID authorId;
        final Set<String> tags = new HashSet<>();
        String visibility;
        String status;

        PostState(UUID id, UUID authorId, String visibility, String status, Set<String> tags) {
            this.id = id;
            this.authorId = authorId;
            this.visibility = visibility;
            this.status = status;
            this.tags.addAll(tags);
        }
    }

    private static final class CommentState {
        final UUID id;
        final UUID postId;
        final UUID userId;
        final UUID rootId;
        final long createdSeq;
        String status;

        CommentState(UUID id, UUID postId, UUID userId, UUID rootId, String status, long createdSeq) {
            this.id = id;
            this.postId = postId;
            this.userId = userId;
            this.rootId = rootId;
            this.status = status;
            this.createdSeq = createdSeq;
        }
    }
}
