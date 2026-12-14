package com.landfall.module.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class AiModuleIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final OpenAiCompatibleClient openAiClient;
    private final AiQuotaService aiQuotaService;
    private final AiComplianceAuditService aiComplianceAuditService;

    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();
    private final List<String> createdSensitiveWords = new ArrayList<>();
    private HttpServer mockLlmServer;

    @Autowired
    AiModuleIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            OpenAiCompatibleClient openAiClient,
            AiQuotaService aiQuotaService,
            AiComplianceAuditService aiComplianceAuditService) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.openAiClient = openAiClient;
        this.aiQuotaService = aiQuotaService;
        this.aiComplianceAuditService = aiComplianceAuditService;
    }

    @AfterEach
    void cleanup() {
        openAiClient.resetSettingsForTest();
        aiQuotaService.resetLimitsForTest();
        if (mockLlmServer != null) {
            mockLlmServer.stop(0);
            mockLlmServer = null;
        }
        for (String word : createdSensitiveWords) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE word = ?", word);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update(
                    "DELETE FROM audit_records WHERE target_type = 'COMMENT' AND target_id IN (SELECT id FROM comments WHERE post_id = ?)",
                    postId);
            jdbcTemplate.update("DELETE FROM audit_records WHERE target_type = 'POST' AND target_id = ?", postId);
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
        createdSensitiveWords.clear();
        createdPostIds.clear();
        createdUserIds.clear();
        createdRoleIds.clear();
    }

    @Test
    void publishAssistAndQuota_enforcesAuthDegradationAndDualQuotaIsolation() throws Exception {
        UUID alice = registerUser("ai_alice_");
        UUID bob = registerUser("ai_bob_");
        String aliceToken = login(accountOf(alice), "Pass123456");
        String bobToken = login(accountOf(bob), "Pass123456");

        // 1. 未登录返回 401 / 20001
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"测试标题\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));

        // 2. 未配置密钥时友好降级 503 / 60002
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"青岛海风\",\"content\":\"周末在栈桥看海\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));

        // 3. 挂载 mock OpenAI 服务并收紧个人配额为 2、系统配额为 1
        AtomicInteger upstreamStatus = new AtomicInteger(200);
        startMockLlm(prompt -> {
            if (upstreamStatus.get() != 200) {
                return new MockLlmResponse(upstreamStatus.get(), "{\"error\":\"boom\"}");
            }
            return new MockLlmResponse(
                    200,
                    wrapCompletion(
                            "{\"suggestedTags\":[\"#旅行\",\"QingDao\",\"旅行\"],\"polishedTitle\":\"青岛栈桥海风漫记\",\"polishedContent\":\"润色正文\",\"summary\":\"记录青岛海岸漫步\"}"));
        });
        aiQuotaService.overrideLimitsForTest(2, 1);

        // 上游异常返 503 / 60002 且回退个人配额不扣减
        upstreamStatus.set(500);
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"青岛海风\",\"content\":\"周末在栈桥看海\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));
        mockMvc.perform(get("/api/v1/ai/quota").header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dailyLimit").value(2))
                .andExpect(jsonPath("$.data.remaining").value(2));

        // 连续成功两次后耗尽 Alice 个人额度，第三次返回 429 / 60001
        upstreamStatus.set(200);
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"青岛海风\",\"content\":\"周末在栈桥看海\",\"existingTags\":[\"旅行\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.suggestedTags[0]").value("qingdao"))
                .andExpect(jsonPath("$.data.polishedTitle").value("青岛栈桥海风漫记"))
                .andExpect(jsonPath("$.data.remainingDailyQuota").value(1));

        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"青岛海风\",\"content\":\"第二次调用\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remainingDailyQuota").value(0));

        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"青岛海风\",\"content\":\"超出限额\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(60001));

        // Bob 个人配额独立，且系统审核配额独立可用
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"海边咖啡\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remainingDailyQuota").value(1));
        assertThat(aiQuotaService.tryConsumeSystemQuota()).isTrue();
        assertThat(aiQuotaService.tryConsumeSystemQuota()).isFalse();
    }

    @Test
    void postSummary_enforcesPostAccessPolicyAndExcludesHiddenComments() throws Exception {
        String adminToken = login("admin", "Admin123456");
        String softWord = "总结软词_" + suffix();
        registerSensitiveWord(adminToken, softWord, "NORMAL");

        UUID alice = registerUser("sum_alice_");
        UUID mutualBob = registerUser("sum_bob_");
        UUID stranger = registerUser("sum_stranger_");
        String aliceToken = login(accountOf(alice), "Pass123456");
        String bobToken = login(accountOf(mutualBob), "Pass123456");
        String strangerToken = login(accountOf(stranger), "Pass123456");

        // Alice <-> Bob 互关
        mockMvc.perform(post("/api/v1/users/{userId}/follow", mutualBob)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/users/{userId}/follow", alice)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk());

        UUID privatePost = createPost(aliceToken, "私密日记", "仅作者可见私密内容", "PRIVATE");
        UUID friendsPost = createPost(aliceToken, "好友露营计划", "互关好友可见内容", "FRIENDS");
        UUID publicPost = createPost(aliceToken, "公开城市漫游", "老城区散步与手冲咖啡", "PUBLIC");

        // 等待异步无密钥降级完成后再挂载 mock LLM，避免影响下面精确统计调用
        waitUntilAuditStatus(publicPost, "MANUAL_REVIEW");

        // 在公开帖插入 1 条正常评论、1 条 SHADOW_HIDDEN 评论、1 条被下架评论
        createComment(bobToken, publicPost, "公开评论：老城区咖啡馆很有氛围");
        createComment(strangerToken, publicPost, "影子评论：包含" + softWord + "不应泄露给总结");
        UUID takedownComment = createComment(bobToken, publicPost, "违规评论：稍后会被管理员下架");
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", takedownComment)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());

        List<String> capturedPrompts = new CopyOnWriteArrayList<>();
        startMockLlm(prompt -> {
            capturedPrompts.add(prompt);
            return new MockLlmResponse(
                    200,
                    wrapCompletion(
                            "{\"contentSummary\":\"城市漫步与咖啡分享\",\"commentSummary\":\"评论肯定老城区咖啡馆氛围\",\"highlights\":[\"老城区散步\",\"咖啡馆氛围\"]}"));
        });
        aiQuotaService.overrideLimitsForTest(5, 10);

        // 私密帖对他人返 404 / 30001 且不扣减配额
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", privatePost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        assertEquals(5, aiQuotaService.remainingUserQuota(stranger));

        // 好友帖对陌生人返 404 / 30001，对互关好友放行
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.postId").value(friendsPost.toString()));

        // 公开帖只总结 NORMAL 公开评论，SHADOW_HIDDEN 与 TAKEDOWN 绝对不进 prompt
        capturedPrompts.clear();
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", publicPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.analyzedCommentCount").value(1))
                .andExpect(jsonPath("$.data.contentSummary").value("城市漫步与咖啡分享"))
                .andExpect(jsonPath("$.data.commentSummary").value("评论肯定老城区咖啡馆氛围"));
        assertThat(capturedPrompts).hasSize(1);
        assertThat(capturedPrompts.getFirst()).contains("老城区咖啡馆很有氛围");
        assertThat(capturedPrompts.getFirst()).doesNotContain("不应泄露给总结");
        assertThat(capturedPrompts.getFirst()).doesNotContain("稍后会被管理员下架");
    }

    @Test
    void asyncComplianceAudit_andManualReviewQueue_enforceSixStateLifecycleAndPrivateIsolation() throws Exception {
        String adminToken = login("admin", "Admin123456");
        String softWord = "队列软词_" + suffix();
        registerSensitiveWord(adminToken, softWord, "NORMAL");

        UUID author = registerUser("audit_author_");
        UUID commenter = registerUser("audit_comm_");
        String authorToken = login(accountOf(author), "Pass123456");
        String commenterToken = login(accountOf(commenter), "Pass123456");

        // 1. 权限矩阵：游客 401/20001，普通用户 403/20007，缺少 admin:audit:review 403/20003，审核员 200
        mockMvc.perform(get("/api/v1/admin/audit/queue"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get("/api/v1/admin/audit/queue").header(HttpHeaders.AUTHORIZATION, bearer(authorToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        UUID limitedRoleId = createRoleWithPermissions("ROLE_AUDIT_NONE_" + suffix(), List.of("admin:access"));
        UUID limitedUser = registerUser("audit_lim_");
        bindRole(limitedUser, limitedRoleId);
        String limitedToken = login(accountOf(limitedUser), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/audit/queue").header(HttpHeaders.AUTHORIZATION, bearer(limitedToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        UUID modUser = registerUser("audit_mod_");
        UUID modRoleId =
                jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'ROLE_MODERATOR'", UUID.class);
        bindRole(modUser, modRoleId);
        String modToken = login(accountOf(modUser), "Pass123456");

        // 2. 挂载 mock LLM：标题含 "BLOCK_ME" -> REJECT，含 "HOLD_ME" -> REVIEW，其余 -> PASS
        AtomicReference<String> forcedDecision = new AtomicReference<>(null);
        startMockLlm(prompt -> {
            String decision = forcedDecision.get();
            if (decision == null) {
                if (prompt.contains("BLOCK_ME")) {
                    decision = "REJECT";
                } else if (prompt.contains("HOLD_ME")) {
                    decision = "REVIEW";
                } else {
                    decision = "PASS";
                }
            }
            return new MockLlmResponse(
                    200, wrapCompletion("{\"decision\":\"" + decision + "\",\"reason\":\"测试判定:" + decision + "\"}"));
        });

        UUID passPost = createPost(authorToken, "正常海岛日记", "记录海边散步", "PUBLIC");
        UUID rejectFriendsPost = createPost(authorToken, "BLOCK_ME 好友违规帖", "违规内容", "FRIENDS");
        UUID reviewPost = createPost(authorToken, "HOLD_ME 待人工复审帖", "边界内容", "PUBLIC");
        UUID privatePost = createPost(authorToken, "BLOCK_ME 私密日记", "不应被后台审核", "PRIVATE");

        waitUntilAuditStatus(passPost, "AI_PASSED");
        waitUntilAuditStatus(rejectFriendsPost, "AI_REJECTED");
        waitUntilAuditStatus(reviewPost, "MANUAL_REVIEW");

        assertEquals("PUBLISHED", postStatus(passPost));
        assertEquals("TAKEDOWN", postStatus(rejectFriendsPost));
        assertEquals("FRIENDS", postVisibility(rejectFriendsPost));
        assertEquals("PUBLISHED", postStatus(reviewPost));
        // PRIVATE 作品不被后台触碰
        assertEquals("PUBLISHED", postStatus(privatePost));

        // 3. 作者编辑已下架作品：禁止自动恢复公开，保持 TAKEDOWN 并进入 MANUAL_REVIEW
        mockMvc.perform(put("/api/v1/posts/{postId}", rejectFriendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "修改后好友帖",
                                "content", "我已修改合规正文",
                                "visibility", "FRIENDS",
                                "tagNames", List.of("露营")))))
                .andExpect(status().isOk());
        assertEquals("TAKEDOWN", postStatus(rejectFriendsPost));
        assertEquals("MANUAL_REVIEW", postAuditStatus(rejectFriendsPost));
        assertEquals("FRIENDS", postVisibility(rejectFriendsPost));

        // 4. 评论命中一般敏感词落 SHADOW_HIDDEN + MANUAL_REVIEW，干净评论走异步 AI PASS
        UUID shadowComment = createComment(commenterToken, passPost, "这条评论含" + softWord + "需要复审");
        UUID cleanComment = createComment(commenterToken, passPost, "写得真好，风景很治愈");
        waitUntilCommentAuditStatus(cleanComment, "AI_PASSED");
        assertEquals(1, postCommentCount(passPost));

        // 5. 待复审队列：包含 reviewPost / rejectFriendsPost / shadowComment，绝对不含 privatePost
        MvcResult queueRes = mockMvc.perform(get("/api/v1/admin/audit/queue")
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken))
                        .param("page", "1")
                        .param("pageSize", "50"))
                .andExpect(status().isOk())
                .andReturn();
        List<String> queueTargetIds = extractFieldList(queueRes, "/data/items", "targetId");
        assertThat(queueTargetIds)
                .contains(reviewPost.toString(), rejectFriendsPost.toString(), shadowComment.toString());
        assertThat(queueTargetIds).doesNotContain(privatePost.toString());

        // 对 PRIVATE 作品人工复审一律返 404 / 30001
        mockMvc.perform(post("/api/v1/admin/audit/POST/{targetId}/approve", privatePost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        // 6. 人工复审通过：好友下架帖恢复 PUBLISHED 且保留 FRIENDS 可见性；影子评论转 NORMAL 并补增 commentCount
        mockMvc.perform(post("/api/v1/admin/audit/POST/{targetId}/approve", rejectFriendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"修改后符合规范，同意恢复\"}"))
                .andExpect(status().isOk());
        assertEquals("PUBLISHED", postStatus(rejectFriendsPost));
        assertEquals("MANUAL_PASSED", postAuditStatus(rejectFriendsPost));
        assertEquals("FRIENDS", postVisibility(rejectFriendsPost));

        mockMvc.perform(post("/api/v1/admin/audit/COMMENT/{targetId}/approve", shadowComment)
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"语境正常，放行评论\"}"))
                .andExpect(status().isOk());
        assertEquals("NORMAL", commentStatus(shadowComment));
        assertEquals("MANUAL_PASSED", commentAuditStatus(shadowComment));
        assertEquals(2, postCommentCount(passPost));

        // 7. 人工复审驳回：reviewPost 转 TAKEDOWN + MANUAL_REJECTED，cleanComment 转 TAKEDOWN 并扣减 commentCount
        mockMvc.perform(post("/api/v1/admin/audit/POST/{targetId}/reject", reviewPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"疑似广告引流，予以驳回\"}"))
                .andExpect(status().isOk());
        assertEquals("TAKEDOWN", postStatus(reviewPost));
        assertEquals("MANUAL_REJECTED", postAuditStatus(reviewPost));

        mockMvc.perform(post("/api/v1/admin/audit/COMMENT/{targetId}/reject", cleanComment)
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken)))
                .andExpect(status().isOk());
        assertEquals("TAKEDOWN", commentStatus(cleanComment));
        assertEquals("MANUAL_REJECTED", commentAuditStatus(cleanComment));
        assertEquals(1, postCommentCount(passPost));

        // 8. 定时补偿：将卡在 PENDING_AI 超时的历史作品捞回处理
        UUID stalePost = createPost(authorToken, "滞留待审作品", "等待定时补偿", "PUBLIC");
        waitUntilAuditStatus(stalePost, "AI_PASSED");
        jdbcTemplate.update(
                "UPDATE posts SET audit_status = 'PENDING_AI', updated_at = now() - interval '5 minutes' WHERE id = ?",
                stalePost);
        forcedDecision.set("REVIEW");
        int compensated = aiComplianceAuditService.compensatePendingAudits();
        assertThat(compensated).isGreaterThanOrEqualTo(1);
        assertEquals("MANUAL_REVIEW", postAuditStatus(stalePost));

        // 9. 审核留痕记录可查且包含操作员昵称，仍隔离私密作品
        mockMvc.perform(get("/api/v1/admin/audit/records")
                        .header(HttpHeaders.AUTHORIZATION, bearer(modToken))
                        .param("targetType", "POST")
                        .param("targetId", rejectFriendsPost.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items[0].decisionSource").value("MANUAL"))
                .andExpect(jsonPath("$.data.items[0].action").value("PASS"))
                .andExpect(jsonPath("$.data.items[0].operatorNickname").isNotEmpty());
    }

    private void startMockLlm(Function<String, MockLlmResponse> handler) throws Exception {
        if (mockLlmServer != null) {
            mockLlmServer.stop(0);
        }
        mockLlmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlmServer.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            MockLlmResponse resp = handler.apply(body);
            byte[] bytes = resp.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(resp.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        mockLlmServer.start();
        String baseUrl = "http://127.0.0.1:" + mockLlmServer.getAddress().getPort() + "/v1";
        openAiClient.overrideSettingsForTest(true, baseUrl, "sk-it-mock", "gpt-it-mock", Duration.ofSeconds(5));
    }

    private String wrapCompletion(String contentJson) {
        try {
            return objectMapper.writeValueAsString(
                    Map.of("choices", List.of(Map.of("message", Map.of("content", contentJson)))));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void waitUntilAuditStatus(UUID postId, String expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (expected.equals(postAuditStatus(postId))) {
                return;
            }
            Thread.sleep(30L);
        }
        assertEquals(expected, postAuditStatus(postId));
    }

    private void waitUntilCommentAuditStatus(UUID commentId, String expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (expected.equals(commentAuditStatus(commentId))) {
                return;
            }
            Thread.sleep(30L);
        }
        assertEquals(expected, commentAuditStatus(commentId));
    }

    private String postStatus(UUID postId) {
        return jdbcTemplate.queryForObject("SELECT status FROM posts WHERE id = ?", String.class, postId);
    }

    private String postAuditStatus(UUID postId) {
        return jdbcTemplate.queryForObject("SELECT audit_status FROM posts WHERE id = ?", String.class, postId);
    }

    private String postVisibility(UUID postId) {
        return jdbcTemplate.queryForObject("SELECT visibility FROM posts WHERE id = ?", String.class, postId);
    }

    private int postCommentCount(UUID postId) {
        Integer count =
                jdbcTemplate.queryForObject("SELECT comment_count FROM posts WHERE id = ?", Integer.class, postId);
        return count == null ? 0 : count;
    }

    private String commentStatus(UUID commentId) {
        return jdbcTemplate.queryForObject("SELECT status FROM comments WHERE id = ?", String.class, commentId);
    }

    private String commentAuditStatus(UUID commentId) {
        return jdbcTemplate.queryForObject("SELECT audit_status FROM comments WHERE id = ?", String.class, commentId);
    }

    private UUID createPost(String token, String title, String content, String visibility) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title,
                                "content", content,
                                "visibility", visibility,
                                "tagNames", List.of("测试")))))
                .andExpect(status().isOk())
                .andReturn();
        UUID postId = UUID.fromString(jsonText(result, "/data/postId"));
        createdPostIds.add(postId);
        return postId;
    }

    private UUID createComment(String token, UUID postId, String content) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", content))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(jsonText(result, "/data/commentId"));
    }

    private void registerSensitiveWord(String adminToken, String word, String level) throws Exception {
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("word", word, "level", level))))
                .andExpect(status().isOk());
        createdSensitiveWords.add(word);
    }

    private UUID createRoleWithPermissions(String code, List<String> permissionCodes) {
        UUID roleId = UuidV7Generator.generate();
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, code, name, description, is_builtin) VALUES (?, ?, ?, ?, false)",
                roleId,
                code,
                code,
                "测试角色");
        createdRoleIds.add(roleId);
        for (String permCode : permissionCodes) {
            UUID permId =
                    jdbcTemplate.queryForObject("SELECT id FROM sys_permission WHERE code = ?", UUID.class, permCode);
            jdbcTemplate.update(
                    "INSERT INTO sys_role_permission (id, role_id, permission_id) VALUES (?, ?, ?)",
                    UuidV7Generator.generate(),
                    roleId,
                    permId);
        }
        return roleId;
    }

    private void bindRole(UUID userId, UUID roleId) {
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                roleId);
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "email", email,
                                "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(jsonText(result, "/data/userId"));
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return jsonText(result, "/data/token");
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private String jsonText(MvcResult result, String pointer) throws Exception {
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at(pointer)
                .asText();
    }

    private List<String> extractFieldList(MvcResult result, String arrayPointer, String fieldName) throws Exception {
        JsonNode array =
                objectMapper.readTree(result.getResponse().getContentAsString()).at(arrayPointer);
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            values.add(item.path(fieldName).asText());
        }
        return values;
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }

    private record MockLlmResponse(int status, String body) {}
}
