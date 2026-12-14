package com.landfall.module.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
    private final OpenAiSdkClient openAiSdkClient;
    private final AiQuotaService aiQuotaService;

    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<String> createdSensitiveWords = new ArrayList<>();
    private HttpServer mockLlmServer;

    @Autowired
    AiModuleIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            OpenAiSdkClient openAiSdkClient,
            AiQuotaService aiQuotaService) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.openAiSdkClient = openAiSdkClient;
        this.aiQuotaService = aiQuotaService;
    }

    @AfterEach
    void cleanup() {
        openAiSdkClient.resetForTest();
        aiQuotaService.resetForTest();
        if (mockLlmServer != null) {
            mockLlmServer.stop(0);
            mockLlmServer = null;
        }
        for (String word : createdSensitiveWords) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE word = ?", word);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdSensitiveWords.clear();
        createdPostIds.clear();
        createdUserIds.clear();
    }

    @Test
    void publishAssistAndSummary_enforcesAuthDegradationTimeoutAndDailyLimit30() throws Exception {
        UUID alice = registerUser("ai_alice_");
        UUID bob = registerUser("ai_bob_");
        UUID quotaUser = registerUser("ai_quota_");
        String aliceToken = login(accountOf(alice), "Pass123456");
        String bobToken = login(accountOf(bob), "Pass123456");
        String quotaUserToken = login(accountOf(quotaUser), "Pass123456");

        UUID publicPost = createPost(aliceToken, "青岛海岸散步", "沿着栈桥吹海风喝手冲咖啡", "PUBLIC");

        // 1. 未登录访问两个接口均返回 401 / 20001
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"测试标题\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", publicPost))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));

        // 2. 标题与正文均为空返回 400 / 10400
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"   \",\"content\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        // 3. 未配置密钥时两个接口统一优雅降级 503 / 60002
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"海风日记\",\"content\":\"傍晚海边散步\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", publicPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));

        // 4. 挂载本地 JDK HttpServer 模拟上游超时、502 与正常生成（禁用自动重试）
        AtomicInteger upstreamMode = new AtomicInteger(0);
        AtomicInteger upstreamHits = new AtomicInteger(0);
        startMockLlm(Duration.ofMillis(300), body -> {
            upstreamHits.incrementAndGet();
            int mode = upstreamMode.get();
            if (mode == 1) {
                return new MockLlmResponse(502, "{\"error\":{\"message\":\"bad gateway\"}}");
            }
            if (mode == 2) {
                try {
                    Thread.sleep(700L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return new MockLlmResponse(200, wrapCompletion("{\"summary\":\"late\"}"));
            }
            if (body.contains("作品正文核心要点总结")) {
                return new MockLlmResponse(
                        200, wrapCompletion("{\"postSummary\":\"作者在青岛栈桥散步并品尝手冲咖啡。\",\"commentSummary\":\"评论氛围友好。\"}"));
            }
            return new MockLlmResponse(
                    200,
                    wrapCompletion(
                            "{\"suggestedTags\":[\"#Travel\",\"QingDao\",\"travel\",\"超长标签超过二十个字符直接忽略不保留而且超过上限\"],\"polishedContent\":\"润色后的青岛海岸漫步记录。\",\"summary\":\"记录青岛栈桥海风与手冲咖啡。\"}"));
        });

        // 4.1 上游非 2xx -> 503 / 60002，零自动重试
        upstreamMode.set(1);
        upstreamHits.set(0);
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"只有正文也可以触发助手\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));
        assertThat(upstreamHits.get()).isEqualTo(1);

        // 4.2 上游超时 -> 503 / 60002，零自动重试
        upstreamMode.set(2);
        upstreamHits.set(0);
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"超时验证\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(60002));
        assertThat(upstreamHits.get()).isEqualTo(1);

        // 5. 默认每用户每日 30 次共用限额：前 30 次成功，第 31 次返回 429 / 60001
        upstreamMode.set(0);
        startMockLlm(Duration.ofSeconds(5), body -> {
            upstreamHits.incrementAndGet();
            if (body.contains("作品正文核心要点总结")) {
                return new MockLlmResponse(
                        200, wrapCompletion("{\"postSummary\":\"作者在青岛栈桥散步并品尝手冲咖啡。\",\"commentSummary\":\"评论氛围友好。\"}"));
            }
            return new MockLlmResponse(
                    200,
                    wrapCompletion(
                            "{\"suggestedTags\":[\"#Travel\",\"QingDao\",\"travel\",\"超长标签超过二十个字符直接忽略不保留而且超过上限\"],\"polishedContent\":\"润色后的青岛海岸漫步记录。\",\"summary\":\"记录青岛栈桥海风与手冲咖啡。\"}"));
        });
        upstreamHits.set(0);

        for (int i = 0; i < 20; i++) {
            mockMvc.perform(post("/api/v1/ai/publish-assist")
                            .header(HttpHeaders.AUTHORIZATION, bearer(quotaUserToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"title\":\"青岛海风\",\"content\":\"周末在栈桥散步\",\"existingTags\":[\"travel\"]}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.suggestedTags.length()").value(1))
                    .andExpect(jsonPath("$.data.suggestedTags[0]").value("qingdao"))
                    .andExpect(jsonPath("$.data.polishedContent").value("润色后的青岛海岸漫步记录。"))
                    .andExpect(jsonPath("$.data.summary").value("记录青岛栈桥海风与手冲咖啡。"));
        }
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", publicPost)
                            .header(HttpHeaders.AUTHORIZATION, bearer(quotaUserToken)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.postSummary").value("作者在青岛栈桥散步并品尝手冲咖啡。"))
                    .andExpect(jsonPath("$.data.commentSummary").value("暂无公开评论可供总结"));
        }
        assertThat(upstreamHits.get()).isEqualTo(30);

        // 第 31 次（任一 AI 接口）触发 429 / 60001 且不发上游请求
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(quotaUserToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"第31次超限\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(60001));
        assertThat(upstreamHits.get()).isEqualTo(30);

        // 其他用户 Bob 额度相互独立
        mockMvc.perform(post("/api/v1/ai/publish-assist")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"独立额度测试\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void summarizePost_enforcesPostAccessPolicyAndExcludesOthersShadowHiddenAndTakedownComments() throws Exception {
        String adminToken = login("admin", "Admin123456");
        String softWord = "ai软隐藏词_" + suffix();
        registerSensitiveWord(adminToken, softWord, "NORMAL");

        UUID alice = registerUser("sum_alice_");
        UUID mutualBob = registerUser("sum_bob_");
        UUID oneWayFollower = registerUser("sum_oneway_");
        UUID stranger = registerUser("sum_stranger_");
        String aliceToken = login(accountOf(alice), "Pass123456");
        String bobToken = login(accountOf(mutualBob), "Pass123456");
        String oneWayToken = login(accountOf(oneWayFollower), "Pass123456");
        String strangerToken = login(accountOf(stranger), "Pass123456");

        // Alice <-> Bob 互关；oneWayFollower 仅单向关注 Alice
        mockMvc.perform(post("/api/v1/users/{userId}/follow", mutualBob)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/users/{userId}/follow", alice)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/users/{userId}/follow", alice)
                        .header(HttpHeaders.AUTHORIZATION, bearer(oneWayToken)))
                .andExpect(status().isOk());

        UUID privatePost = createPost(aliceToken, "私密笔记", "仅作者可见私密正文", "PRIVATE");
        UUID friendsPost = createPost(aliceToken, "互关好友露营计划", "仅互关好友可见内容", "FRIENDS");
        UUID takedownPost = createPost(aliceToken, "将被下架作品", "下架后对他人不可见", "PUBLIC");
        UUID deletedPost = createPost(aliceToken, "将被删除作品", "删除后对所有人不可见", "PUBLIC");
        UUID publicPost = createPost(aliceToken, "老城区咖啡漫游", "老城区散步与手冲咖啡体验", "PUBLIC");
        UUID noCommentPost = createPost(aliceToken, "纯文本无评论作品", "安静记录清晨阳光", "PUBLIC");

        mockMvc.perform(post("/api/v1/admin/posts/{postId}/takedown", takedownPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/posts/{postId}", deletedPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isOk());

        // 在公开帖写入：1 条公开 NORMAL 评论、1 条他人 SHADOW_HIDDEN 评论、1 条后台 TAKEDOWN 评论、1 条 DELETED 评论
        createComment(bobToken, publicPost, "公开评论：老城区咖啡馆氛围很棒");
        createComment(strangerToken, publicPost, "他人影子评论：含" + softWord + "绝不应发送给模型");
        UUID takedownComment = createComment(bobToken, publicPost, "下架评论：违规文本绝不应发送给模型");
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", takedownComment)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        UUID deletedComment = createComment(bobToken, publicPost, "删除评论：已删文本绝不应发送给模型");
        mockMvc.perform(delete("/api/v1/comments/{commentId}", deletedComment)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk());

        List<String> capturedBodies = new CopyOnWriteArrayList<>();
        startMockLlm(Duration.ofSeconds(5), body -> {
            capturedBodies.add(body);
            return new MockLlmResponse(
                    200, wrapCompletion("{\"postSummary\":\"分享老城区散步与咖啡体验。\",\"commentSummary\":\"评论称赞老城区咖啡馆氛围。\"}"));
        });

        // 1. 无权访问矩阵：统一返 404 / 30001 且伪上游零请求
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", privatePost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(oneWayToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", takedownPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", deletedPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        assertThat(capturedBodies).isEmpty();

        // 2. 作者本人看私密帖、互关好友看 FRIENDS 帖可正常总结；取关打破互关后立即 404 / 30001 且零请求
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", privatePost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(aliceToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commentSummary").value("暂无公开评论可供总结"));
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.postSummary").value("分享老城区散步与咖啡体验。"));

        mockMvc.perform(delete("/api/v1/users/{userId}/follow", alice)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk());
        capturedBodies.clear();
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", friendsPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        assertThat(capturedBodies).isEmpty();

        // 3. 公开帖：仅发送当前访问者可见评论，他人 SHADOW_HIDDEN / TAKEDOWN / DELETED 绝不进入模型请求体
        capturedBodies.clear();
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", publicPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.postSummary").value("分享老城区散步与咖啡体验。"))
                .andExpect(jsonPath("$.data.commentSummary").value("评论称赞老城区咖啡馆氛围。"));
        assertThat(capturedBodies).hasSize(1);
        String sentToLlm = capturedBodies.getFirst();
        assertThat(sentToLlm).contains("老城区咖啡馆氛围很棒");
        assertThat(sentToLlm).doesNotContain("他人影子评论");
        assertThat(sentToLlm).doesNotContain(softWord);
        assertThat(sentToLlm).doesNotContain("下架评论");
        assertThat(sentToLlm).doesNotContain("删除评论");

        // 4. 无可见评论的作品返回固定文案
        mockMvc.perform(post("/api/v1/ai/posts/{postId}/summary", noCommentPost)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bobToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commentSummary").value("暂无公开评论可供总结"));
    }

    private void startMockLlm(Duration clientTimeout, Function<String, MockLlmResponse> handler) throws Exception {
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
        openAiSdkClient.overrideForTest(baseUrl, "sk-it-mock", "deepseek-chat", clientTimeout);
    }

    private String wrapCompletion(String contentJson) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "id",
                    "chatcmpl-it-mock",
                    "object",
                    "chat.completion",
                    "created",
                    1734145200L,
                    "model",
                    "deepseek-chat",
                    "choices",
                    List.of(Map.of(
                            "index",
                            0,
                            "message",
                            Map.of("role", "assistant", "content", contentJson),
                            "finish_reason",
                            "stop"))));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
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

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }

    private record MockLlmResponse(int status, String body) {}
}
