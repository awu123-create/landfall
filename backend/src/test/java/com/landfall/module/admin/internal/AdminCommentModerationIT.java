package com.landfall.module.admin.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 阿瓦伦 {@code SHADOW_HIDDEN} 与后台评论治理真库回归：软隐藏仅本人与后台可见且公开计数不变、
 * 根评论下架支配子树计数、前台删除仅作者本人、后台恢复拒绝用户自删终态、
 * {@code /api/v1/admin/comments} 权限矩阵与 {@code PRIVATE} 作品评论彻底隔离，
 * 并通过 DataSource 代理计数验证一级评论分页的 comments 表 SQL 恒定不随行数膨胀。
 */
@AutoConfigureMockMvc
class AdminCommentModerationIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";
    /** 一级评论分页固定的 comments 表数据 SQL 数：计数、根切片、回复预览窗口。 */
    private static final int EXPECTED_COMMENT_SQL_PER_LISTING = 3;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();
    private final List<String> createdSensitiveWords = new ArrayList<>();

    @Autowired
    AdminCommentModerationIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (String word : createdSensitiveWords) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE word = ?", word);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (UUID tagId : createdTagIds) {
            jdbcTemplate.update("DELETE FROM post_tags WHERE tag_id = ?", tagId);
            jdbcTemplate.update("DELETE FROM tags WHERE id = ?", tagId);
        }
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role_permission WHERE role_id = ?", roleId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", roleId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdSensitiveWords.clear();
        createdPostIds.clear();
        createdTagIds.clear();
        createdRoleIds.clear();
        createdUserIds.clear();
    }

    @Test
    void normalSensitiveWordFallsIntoShadowHiddenVisibleOnlyToAuthorAndAdmin() throws Exception {
        String adminToken = login("admin", "Admin123456");
        String softWord = "软隐藏词_" + suffix();
        registerSensitiveWord(adminToken, softWord, "NORMAL");

        UUID author = registerUser("sh_post_author_");
        UUID commenter = registerUser("sh_commenter_");
        UUID stranger = registerUser("sh_stranger_");
        UUID postId = insertPost(author, "PUBLIC");
        String commenterToken = login(accountOf(commenter));
        String strangerToken = login(accountOf(stranger));

        MvcResult created = comment(commenterToken, postId, "这条评论包含" + softWord + "内容")
                .andExpect(status().isOk())
                .andReturn();
        UUID commentId = UUID.fromString(objectMapper
                .readTree(created.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());

        // 阿瓦隆软隐藏：200 返回给作者本人，但公开 comment_count 不计入（保持 0）
        assertThat(commentStatus(commentId)).isEqualTo("SHADOW_HIDDEN");
        assertThat(countComments(postId)).isEqualTo(0);

        // 陌生人看不到；评论作者本人能看到自己的软隐藏评论
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(commenterToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].commentId").value(commentId.toString()));

        // 后台评论列表可见软隐藏记录
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("postId", postId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].status").value("SHADOW_HIDDEN"));

        // 高危词仍然当场拦截
        String highWord = "高危词_" + suffix();
        registerSensitiveWord(adminToken, highWord, "HIGH");
        comment(commenterToken, postId, "触发" + highWord + "拦截")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30004));
    }

    @Test
    void rootTakedownDominatesSubtreeCountAndRestoreRevivesOnlyNormalReplies() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID author = registerUser("tk_author_");
        UUID commenter = registerUser("tk_commenter_");
        UUID replier = registerUser("tk_replier_");
        UUID postId = insertPost(author, "PUBLIC");
        String commenterToken = login(accountOf(commenter));
        String replierToken = login(accountOf(replier));

        UUID rootId = createComment(commenterToken, postId, null, "正常根评论");
        createComment(replierToken, postId, rootId, "正常子回复");
        // 评论作者自己的一条软隐藏子回复
        String normalWord = "软隐藏子词_" + suffix();
        registerSensitiveWord(adminToken, normalWord, "NORMAL");
        createComment(commenterToken, postId, rootId, "子回复也包含" + normalWord);

        // 公开计数 = 根 + 正常子回复 = 2（软隐藏子回复不计入）
        assertThat(countComments(postId)).isEqualTo(2);

        // 根评论下架支配整棵子树：公开计数归零，前台列表清空
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", rootId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        assertThat(commentStatus(rootId)).isEqualTo("TAKEDOWN");
        assertThat(countComments(postId)).isEqualTo(0);
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 恢复后：正常根与正常子回复回到公开计数，软隐藏子回复保持隐藏
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", rootId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        assertThat(commentStatus(rootId)).isEqualTo("NORMAL");
        assertThat(countComments(postId)).isEqualTo(2);
        MvcResult replyListing = mockMvc.perform(
                        get("/api/v1/public/posts/{postId}/comments", postId).param("rootId", rootId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andReturn();
        assertThat(objectMapper
                        .readTree(replyListing.getResponse().getContentAsString())
                        .at("/data/items/0/content")
                        .asText())
                .isEqualTo("正常子回复");

        // 已是 TAKEDOWN 的根重复下架幂等成功
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", rootId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", rootId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
    }

    @Test
    void frontDeleteIsAuthorOnlyEvenForCommentAdminAndDeletedCannotBeRestored() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID author = registerUser("fd_author_");
        UUID commenter = registerUser("fd_commenter_");
        UUID postId = insertPost(author, "PUBLIC");
        String commenterToken = login(accountOf(commenter));

        UUID commentId = createComment(commenterToken, postId, null, "待删除的本人评论");

        // 超级管理员（持有 admin:comment:manage）走前台删除他人可见评论同样 20003
        mockMvc.perform(delete("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        // 评论被下架对他人隐藏后，非评论作者调前台删除统一返 404 / 10404（防 403/404 存在性探测）
        UUID bystander = registerUser("fd_bystander_");
        String bystanderToken = login(accountOf(bystander));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(bystanderToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());

        // 评论作者本人可删；删除后公开计数归零
        mockMvc.perform(delete("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(commenterToken)))
                .andExpect(status().isOk());
        assertThat(commentStatus(commentId)).isEqualTo("DELETED");
        assertThat(countComments(postId)).isEqualTo(0);

        // 用户自删终态不可下架、不可恢复：下架 404 / 10404，恢复 400 / 10400
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400))
                .andExpect(jsonPath("$.message").value("用户已删除的评论不可恢复"));
    }

    @Test
    void adminCommentsEndpoint_enforcesFullPermissionMatrixAndPrivateIsolation() throws Exception {
        String adminToken = login("admin", "Admin123456");

        // 未登录 20001；伪造 Token 20006
        mockMvc.perform(get("/api/v1/admin/comments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get("/api/v1/admin/comments").header(HttpHeaders.AUTHORIZATION, "Bearer forged-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));

        // 普通用户无后台准入 20007
        UUID normalUserId = registerUser("ac_norm_");
        String normalToken = login(accountOf(normalUserId));
        mockMvc.perform(get("/api/v1/admin/comments").header(HttpHeaders.AUTHORIZATION, bearer(normalToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        // 仅 admin:access 无 admin:comment:manage 返回 20003
        UUID accessOnlyRoleId = createRoleWithPermissions("ROLE_CMT_ACCESS_" + suffix(), List.of("admin:access"));
        UUID accessOnlyUserId = registerUser("ac_access_");
        bindRole(accessOnlyUserId, accessOnlyRoleId);
        String accessOnlyToken = login(accountOf(accessOnlyUserId));
        mockMvc.perform(get("/api/v1/admin/comments").header(HttpHeaders.AUTHORIZATION, bearer(accessOnlyToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", UuidV7Generator.generate())
                        .header(HttpHeaders.AUTHORIZATION, bearer(accessOnlyToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        // PRIVATE 作品评论彻底隔离：按 postId 过滤直接空页，全量列表不含其评论
        UUID privateAuthor = registerUser("ac_priv_author_");
        UUID publicAuthor = registerUser("ac_pub_author_");
        String privateKeyword = "私密隔离_" + suffix();
        UUID privatePost = insertPost(privateAuthor, "PRIVATE");
        UUID publicPost = insertPost(publicAuthor, "PUBLIC");
        jdbcTemplate.update("UPDATE posts SET title = ? WHERE id = ?", "含" + privateKeyword + "的公开作品", publicPost);
        String privateToken = login(accountOf(privateAuthor));
        String publicToken = login(accountOf(publicAuthor));
        createComment(privateToken, privatePost, "私密作品下的评论 " + privateKeyword);
        createComment(publicToken, publicPost, "公开作品下的评论 " + privateKeyword);

        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("postId", privatePost.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("keyword", privateKeyword)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].postId").value(publicPost.toString()));

        // PRIVATE 作品的评论禁改：下架 / 恢复 / 他人前台探测删除一律 404 / 10404（即便已自删也禁返回 400 侧信道）
        UUID privateCommentId = jdbcTemplate.queryForObject(
                "SELECT id FROM comments WHERE post_id = ? LIMIT 1", UUID.class, privatePost);
        mockMvc.perform(delete("/api/v1/comments/{commentId}", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(publicToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));
        mockMvc.perform(delete("/api/v1/comments/{commentId}", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(privateToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/admin/comments/{commentId}/restore", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10404));

        // 非法 status 显式 400 / 10400；有权限用户正常拿到列表
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("status", "ARCHIVED")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("postId", publicPost.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].nickname").isNotEmpty());
    }

    @Test
    void adminPostsAndTagsEndpoints_enforceFullPermissionMatrix() throws Exception {
        UUID authorId = registerUser("pt_author_");
        UUID postId = insertPost(authorId, "PUBLIC");
        UUID tagId = insertTag("矩阵标签_" + suffix());

        // 未登录 20001
        mockMvc.perform(get("/api/v1/admin/posts"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get("/api/v1/admin/tags"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));

        // 普通用户 20007
        UUID normalUserId = registerUser("pt_norm_");
        String normalToken = login(accountOf(normalUserId));
        mockMvc.perform(get("/api/v1/admin/posts").header(HttpHeaders.AUTHORIZATION, bearer(normalToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));
        mockMvc.perform(get("/api/v1/admin/tags").header(HttpHeaders.AUTHORIZATION, bearer(normalToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        // 仅 admin:access 无 admin:post:manage / admin:tag:manage 返回 20003
        UUID accessOnlyRoleId = createRoleWithPermissions("ROLE_PT_ACCESS_" + suffix(), List.of("admin:access"));
        UUID accessOnlyUserId = registerUser("pt_access_");
        bindRole(accessOnlyUserId, accessOnlyRoleId);
        String accessOnlyToken = login(accountOf(accessOnlyUserId));
        for (String path : List.of("/api/v1/admin/posts", "/api/v1/admin/tags")) {
            mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(accessOnlyToken)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20003));
        }
        mockMvc.perform(post("/api/v1/admin/posts/{postId}/takedown", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(accessOnlyToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        mockMvc.perform(delete("/api/v1/admin/tags/{tagId}", tagId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(accessOnlyToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        // 超级管理员正常操作：作品列表、下架、恢复、删除；标签列表、删除
        String adminToken = login("admin", "Admin123456");
        mockMvc.perform(get("/api/v1/admin/posts")
                        .param("authorId", authorId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].postId").value(postId.toString()));
        mockMvc.perform(post("/api/v1/admin/posts/{postId}/takedown", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/admin/posts/{postId}/restore", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/admin/posts/{postId}", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/tags").header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/admin/tags/{tagId}", tagId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        createdTagIds.remove(tagId);
    }

    @Test
    void reportedOnlyFilter_returnsReportedCommentsByCountAndIsolatesPrivatePosts() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID author = registerUser("rp_author_");
        UUID commenter = registerUser("rp_commenter_");
        UUID reporter = registerUser("rp_reporter_");
        UUID publicPost = insertPost(author, "PUBLIC");
        UUID privatePost = insertPost(author, "PRIVATE");
        String commenterToken = login(accountOf(commenter));
        String authorToken = login(accountOf(author));

        UUID lowReported = createComment(commenterToken, publicPost, "被举报一次的评论");
        UUID highReported = createComment(commenterToken, publicPost, "被举报两次的评论");
        createComment(commenterToken, publicPost, "从未被举报的评论");
        // 私密作品只有作者本人可见与评论，因此由作者发表这条评论
        UUID privateReported = createComment(authorToken, privatePost, "私密作品下的被举报评论");

        seedCommentReport(lowReported, author, "广告营销", 30);
        seedCommentReport(highReported, author, "较旧原因", 20);
        seedCommentReport(highReported, reporter, "最新举报原因", 5);
        seedCommentReport(privateReported, reporter, "私密评论原因", 10);

        // reportedOnly=true：只返回被举报评论，按举报次数倒序，并带出最近一条举报原因
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("reportedOnly", "true")
                        .param("postId", publicPost.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].commentId").value(highReported.toString()))
                .andExpect(jsonPath("$.data.items[0].reportCount").value(2))
                .andExpect(jsonPath("$.data.items[0].latestReportReason").value("最新举报原因"))
                .andExpect(jsonPath("$.data.items[1].commentId").value(lowReported.toString()))
                .andExpect(jsonPath("$.data.items[1].reportCount").value(1))
                .andExpect(jsonPath("$.data.items[1].latestReportReason").value("广告营销"));

        // 私密作品下的被举报评论在全局列表与精确作品过滤中都被彻底隔离
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("reportedOnly", "true")
                        .param("keyword", "私密作品下的被举报评论")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/admin/comments")
                        .param("reportedOnly", "true")
                        .param("postId", privatePost.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void rootCommentPagination_keepsCommentsSqlBudgetConstantRegardlessOfRows() throws Exception {
        UUID author = registerUser("budget_author_");
        UUID postId = insertPost(author, "PUBLIC");
        List<UUID> commenterIds = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            commenterIds.add(registerUser("budget_user_"));
        }
        for (UUID commenterId : commenterIds) {
            String token = login(accountOf(commenterId));
            UUID rootId = createComment(token, postId, null, "一级评论 by " + commenterId);
            for (int r = 0; r < 3; r++) {
                createComment(token, postId, rootId, "子回复 " + r + " by " + commenterId);
            }
        }

        // 两轮不同数据量下单次一级评论分页的 comments 表 SQL 次数恒定
        int smallRun = countCommentsSqlDuringListing(postId, 5);
        int largeRun = countCommentsSqlDuringListing(postId, 20);
        assertThat(smallRun).isEqualTo(EXPECTED_COMMENT_SQL_PER_LISTING);
        assertThat(largeRun).isEqualTo(EXPECTED_COMMENT_SQL_PER_LISTING);
        // 分页内容与计数完整
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId).param("pageSize", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(20))
                .andExpect(jsonPath("$.data.items[0].replyCount").value(3));
    }

    private int countCommentsSqlDuringListing(UUID postId, int rootRows) throws Exception {
        CommentSqlCounter.reset();
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .param("pageSize", String.valueOf(rootRows)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(rootRows));
        int count = CommentSqlCounter.currentCount();
        CommentSqlCounter.clear();
        return count;
    }

    /** DataSource 代理：全程包一层，仅在计数窗口内统计命中 comments 表的 SQL。 */
    @TestConfiguration
    static class CommentSqlCounterConfig {

        @Bean
        static BeanPostProcessor commentSqlCounterDataSourceWrapper() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof DataSource dataSource) {
                        return Proxy.newProxyInstance(
                                DataSource.class.getClassLoader(),
                                new Class<?>[] {DataSource.class},
                                new DataSourceInvocationHandler(dataSource));
                    }
                    return bean;
                }
            };
        }
    }

    private static final class DataSourceInvocationHandler implements InvocationHandler {

        private final DataSource delegate;

        private DataSourceInvocationHandler(DataSource delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(delegate, args);
            if ("getConnection".equals(method.getName()) && result instanceof Connection connection) {
                return Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        new ConnectionInvocationHandler(connection));
            }
            return result;
        }
    }

    private static final class ConnectionInvocationHandler implements InvocationHandler {

        private final Connection delegate;

        private ConnectionInvocationHandler(Connection delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(delegate, args);
            if (args != null
                    && args.length == 1
                    && args[0] instanceof String sql
                    && sql.contains("comments")
                    && (sql.contains("FROM comments")
                            || sql.contains("INTO comments")
                            || sql.contains("UPDATE comments"))) {
                CommentSqlCounter.record();
            }
            return result;
        }
    }

    static final class CommentSqlCounter {

        private static final AtomicInteger COUNT = new AtomicInteger();
        private static final AtomicInteger ACTIVE = new AtomicInteger();

        private CommentSqlCounter() {}

        static void reset() {
            COUNT.set(0);
            ACTIVE.set(1);
        }

        static void clear() {
            ACTIVE.set(0);
            COUNT.set(0);
        }

        static boolean active() {
            return ACTIVE.get() == 1;
        }

        static void record() {
            if (active()) {
                COUNT.incrementAndGet();
            }
        }

        static int currentCount() {
            return COUNT.get();
        }
    }

    private void registerSensitiveWord(String adminToken, String word, String level) throws Exception {
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("word", word, "level", level))))
                .andExpect(status().isOk());
        createdSensitiveWords.add(word);
    }

    private UUID createComment(String token, UUID postId, UUID parentId, String content) throws Exception {
        Map<String, Object> body = parentId == null
                ? Map.of("content", content)
                : Map.of("parentId", parentId.toString(), "content", content);
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
    }

    private UUID createComment(String token, UUID postId, String content) throws Exception {
        return createComment(token, postId, null, content);
    }

    private org.springframework.test.web.servlet.ResultActions comment(String token, UUID postId, String content)
            throws Exception {
        return mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("content", content))));
    }

    private String commentStatus(UUID commentId) {
        return jdbcTemplate.queryForObject("SELECT status FROM comments WHERE id = ?", String.class, commentId);
    }

    private int countComments(UUID postId) {
        Integer rows =
                jdbcTemplate.queryForObject("SELECT comment_count FROM posts WHERE id = ?", Integer.class, postId);
        return rows == null ? 0 : rows;
    }

    /** 直接写入一条举报明细并同步 comments.report_count，模拟前台举报接口落库后的状态。 */
    private void seedCommentReport(UUID commentId, UUID reporterId, String reason, int minutesAgo) {
        jdbcTemplate.update(
                """
                INSERT INTO comment_reports (id, comment_id, reporter_id, reason, created_at)
                VALUES (?, ?, ?, ?, now() - (? * interval '1 minute'))
                """,
                UuidV7Generator.generate(),
                commentId,
                reporterId,
                reason,
                minutesAgo);
        jdbcTemplate.update(
                """
                UPDATE comments
                   SET report_count = (SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?)
                 WHERE id = ?
                """,
                commentId,
                commentId);
    }

    private UUID insertPost(UUID authorId, String visibility) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, 'PUBLISHED', 'AI_PASSED')
                """,
                postId.toString(),
                authorId.toString(),
                "评论治理矩阵作品",
                "正文",
                visibility);
        createdPostIds.add(postId);
        return postId;
    }

    private UUID insertTag(String name) {
        UUID tagId = UuidV7Generator.generate();
        jdbcTemplate.update("INSERT INTO tags (id, name) VALUES (?::uuid, ?)", tagId.toString(), name);
        createdTagIds.add(tagId);
        return tagId;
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

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", org.hamcrest.Matchers.matchesPattern(TOKEN_REGEX)))
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String login(String account) throws Exception {
        return login(account, "Pass123456");
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
