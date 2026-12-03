package com.landfall.module.post.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.post.PostAccessPolicy;
import com.landfall.module.post.PostVisibility;
import com.landfall.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 包 3 作品读接口的真库集成测试。
 *
 * <p>重点是 {@link #visibilityPolicyAndSqlAgree(...)}：同一组输入同时跑
 * {@link PostAccessPolicy#canView} 与查询层 SQL，断言两者结论一致，防止 Java 与 SQL 两份可见性实现漂移。
 */
@AutoConfigureMockMvc
class PostReadIT extends AbstractIntegrationTest {

    private final JdbcTemplate jdbcTemplate;
    private final PostQueryService postQueryService;
    private final PostAccessPolicy postAccessPolicy;
    private final MockMvc mockMvc;

    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostReadIT(
            JdbcTemplate jdbcTemplate,
            PostQueryService postQueryService,
            PostAccessPolicy postAccessPolicy,
            MockMvc mockMvc) {
        this.jdbcTemplate = jdbcTemplate;
        this.postQueryService = postQueryService;
        this.postAccessPolicy = postAccessPolicy;
        this.mockMvc = mockMvc;
    }

    @AfterEach
    void cleanUp() {
        createdPostIds.forEach(
                postId -> jdbcTemplate.update("DELETE FROM posts WHERE id = ?::uuid", postId.toString()));
        createdUserIds.forEach(
                userId -> jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?::uuid", userId.toString()));
        createdPostIds.clear();
        createdUserIds.clear();
    }

    @ParameterizedTest(name = "visibility={0} status={1} expectVisible={2}")
    @CsvSource({
        "PUBLIC,PUBLISHED,true",
        "PUBLIC,TAKEDOWN,false",
        "PUBLIC,DELETED,false",
        "FRIENDS,PUBLISHED,false",
        "PRIVATE,PUBLISHED,false",
        "PRIVATE,TAKEDOWN,false"
    })
    void visibilityPolicyAndSqlAgree(String visibility, String postStatus, boolean expectVisible) {
        UUID author = createUser("作者甲");
        UUID viewer = createUser("访客乙");
        UUID postId = createPost(author, PostVisibility.valueOf(visibility), postStatus);

        boolean policySays =
                postAccessPolicy.canView(viewer.toString(), author.toString(), postStatus, visibility, false);
        boolean sqlSays = visiblePostIds(viewer).contains(postId);

        assertEquals(expectVisible, policySays, "PostAccessPolicy 判定与预期不符");
        assertEquals(policySays, sqlSays, "查询层 SQL 与 PostAccessPolicy 的可见性结论漂移");
    }

    @Test
    void guestOnlySeesPublishedPublicPosts() {
        UUID author = createUser("作者丙");
        UUID publicPost = createPost(author, PostVisibility.PUBLIC, "PUBLISHED");
        UUID privatePost = createPost(author, PostVisibility.PRIVATE, "PUBLISHED");
        UUID friendsPost = createPost(author, PostVisibility.FRIENDS, "PUBLISHED");
        UUID takenDownPost = createPost(author, PostVisibility.PUBLIC, "TAKEDOWN");

        List<UUID> visible = visiblePostIds(null);

        assertThat(visible).contains(publicPost);
        assertThat(visible).doesNotContain(privatePost, friendsPost, takenDownPost);
    }

    @Test
    void authorSeesOwnPrivatePost() {
        UUID author = createUser("作者丁");
        UUID privatePost = createPost(author, PostVisibility.PRIVATE, "PUBLISHED");

        assertThat(visiblePostIds(author)).contains(privatePost);
    }

    @Test
    void detailOfOthersPrivatePostReturnsNotFound() throws Exception {
        UUID author = createUser("作者戊");
        UUID privatePost = createPost(author, PostVisibility.PRIVATE, "PUBLISHED");

        mockMvc.perform(get("/api/v1/public/posts/{postId}", privatePost))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void detailOfPublicPostExposesContractFields() throws Exception {
        UUID author = createUser("作者己");
        UUID postId = createPost(author, PostVisibility.PUBLIC, "PUBLISHED");

        mockMvc.perform(get("/api/v1/public/posts/{postId}", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.postId").value(postId.toString()))
                .andExpect(jsonPath("$.data.contentType").value("TEXT"))
                .andExpect(jsonPath("$.data.author.userId").value(author.toString()))
                .andExpect(jsonPath("$.data.stats.ratingCount").value(0))
                .andExpect(jsonPath("$.data.media").isArray());
    }

    @Test
    void feedReturnsContractEnvelope() throws Exception {
        UUID author = createUser("作者庚");
        createPost(author, PostVisibility.PUBLIC, "PUBLISHED");

        mockMvc.perform(get("/api/v1/public/posts").param("page", "1").param("pageSize", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.hasMore").isBoolean());
    }

    @Test
    void topRatedFallsBackWhenNoPostReachesRatingThreshold() throws Exception {
        UUID author = createUser("作者辛");
        UUID lowRated = createPost(author, PostVisibility.PUBLIC, "PUBLISHED");

        // 该作品 rating_count = 0，低于 TOP_RATED 门槛；降级后仍应返回结果而不是空列表。
        mockMvc.perform(get("/api/v1/public/posts").param("sort", "TOP_RATED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].postId").value(lowRated.toString()));
    }

    @Test
    void invalidSortIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/public/posts").param("sort", "WHATEVER"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
    }

    private List<UUID> visiblePostIds(UUID viewerId) {
        PageResult<PostSummaryResp> page = postQueryService.listFeed(viewerId, new PageQuery(1, 100), PostSort.LATEST);
        return page.items().stream().map(PostSummaryResp::postId).toList();
    }

    private UUID createUser(String nickname) {
        UUID id = UuidV7Generator.generate();
        // UUIDv7 是时间有序的：同一毫秒内生成的两个 ID 前缀相同，取尾部随机段才能保证用户名唯一。
        String suffix = id.toString().replace("-", "").substring(20);
        jdbcTemplate.update(
                """
                INSERT INTO sys_user (id, username, email, password_hash, nickname)
                VALUES (?::uuid, ?, ?, ?, ?)
                """,
                id.toString(),
                "u_" + suffix,
                "u_" + suffix + "@landfall.test",
                "not-a-real-hash",
                nickname);
        createdUserIds.add(id);
        return id;
    }

    private UUID createPost(UUID authorId, PostVisibility visibility, String postStatus) {
        UUID id = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status,
                                   rating_count, rating_avg)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, ?, 0, 0)
                """,
                id.toString(),
                authorId.toString(),
                "集成测试作品 " + id.toString().substring(0, 8),
                "用于可见性对拍的正文",
                visibility.name(),
                postStatus);
        createdPostIds.add(id);
        return id;
    }

    @Test
    void ratingAverageKeepsTwoDecimals() {
        UUID author = createUser("作者壬");
        UUID postId = createPost(author, PostVisibility.PUBLIC, "PUBLISHED");
        jdbcTemplate.update(
                "UPDATE posts SET rating_count = 4, rating_avg = ? WHERE id = ?::uuid",
                new BigDecimal("4.25"),
                postId.toString());

        PostDetailResp detail = postQueryService.getDetail(null, postId);

        assertEquals(4, detail.rating().count());
        assertEquals(0, new BigDecimal("4.25").compareTo(detail.rating().avg()));
    }
}
