package com.landfall.module.social.internal;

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

@AutoConfigureMockMvc
class ProfileQueryIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    ProfileQueryIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void guestProfile_exposesPublicFieldsAndCountsWithoutViewerState() throws Exception {
        UUID target = registerUser("profile_t_");
        UUID followerA = registerUser("profile_a_");
        UUID followerB = registerUser("profile_b_");
        followAs(followerA, target);
        followAs(followerB, target);
        followAs(target, followerA);

        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", target))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.userId").value(target.toString()))
                .andExpect(jsonPath("$.data.nickname").isNotEmpty())
                .andExpect(jsonPath("$.data.bio").isString())
                .andExpect(jsonPath("$.data.followerCount").value(2))
                .andExpect(jsonPath("$.data.followingCount").value(1))
                .andExpect(jsonPath("$.data.following").value(false))
                .andExpect(jsonPath("$.data.mutualFollow").value(false))
                .andExpect(jsonPath("$.data.self").value(false));
    }

    @Test
    void loggedInProfile_overlaysFollowingAndMutualFollowRelativeToViewer() throws Exception {
        UUID target = registerUser("view_t_");
        UUID followerA = registerUser("view_a_");
        UUID stranger = registerUser("view_c_");
        followAs(followerA, target);
        followAs(target, followerA);

        String tokenA = login(accountOf(followerA));
        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", target)
                        .header(HttpHeaders.AUTHORIZATION, bearer(tokenA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.following").value(true))
                .andExpect(jsonPath("$.data.mutualFollow").value(true))
                .andExpect(jsonPath("$.data.self").value(false));

        String tokenStranger = login(accountOf(stranger));
        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", target)
                        .header(HttpHeaders.AUTHORIZATION, bearer(tokenStranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.following").value(false))
                .andExpect(jsonPath("$.data.mutualFollow").value(false));
    }

    @Test
    void selfProfile_marksSelfAndNeverReportsFollowingSelf() throws Exception {
        UUID target = registerUser("self_t_");
        UUID followerA = registerUser("self_a_");
        followAs(target, followerA);

        String token = login(accountOf(target));
        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", target)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.self").value(true))
                .andExpect(jsonPath("$.data.following").value(false))
                .andExpect(jsonPath("$.data.mutualFollow").value(false))
                .andExpect(jsonPath("$.data.followingCount").value(1));
    }

    @Test
    void followersList_pagesLatestFirstAndCarriesViewerStatePerRow() throws Exception {
        UUID target = registerUser("flwr_t_");
        UUID firstFollower = registerUser("flwr_a_");
        UUID secondFollower = registerUser("flwr_b_");
        followAs(firstFollower, target);
        followAs(secondFollower, target);

        // 游客：能看到两行，状态恒为 false
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", target)
                        .param("page", "1")
                        .param("pageSize", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.hasMore").value(false))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].following").value(false))
                .andExpect(jsonPath("$.data.items[0].mutualFollow").value(false));

        // 分页：pageSize=1 时第一页是最后关注的人，hasMore=true
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", target)
                        .param("page", "1")
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].userId").value(secondFollower.toString()))
                .andExpect(jsonPath("$.data.hasMore").value(true));

        // 目标用户视角：他关注了 firstFollower，因此该行 following=true 且互关 true；secondFollower 行仍为 false
        String tokenTarget = login(accountOf(target));
        followAs(target, firstFollower);
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", target)
                        .param("page", "1")
                        .param("pageSize", "10")
                        .header(HttpHeaders.AUTHORIZATION, bearer(tokenTarget)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].userId").value(secondFollower.toString()))
                .andExpect(jsonPath("$.data.items[0].following").value(false))
                .andExpect(jsonPath("$.data.items[1].userId").value(firstFollower.toString()))
                .andExpect(jsonPath("$.data.items[1].following").value(true))
                .andExpect(jsonPath("$.data.items[1].mutualFollow").value(true));
    }

    @Test
    void followingList_returnsUsersFollowedByTarget() throws Exception {
        UUID target = registerUser("fwing_t_");
        UUID followee = registerUser("fwing_a_");
        followAs(target, followee);

        String tokenTarget = login(accountOf(target));
        mockMvc.perform(get("/api/v1/public/users/{userId}/following", target)
                        .header(HttpHeaders.AUTHORIZATION, bearer(tokenTarget)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].userId").value(followee.toString()))
                .andExpect(jsonPath("$.data.items[0].following").value(true))
                .andExpect(jsonPath("$.data.items[0].mutualFollow").value(false));
    }

    @Test
    void emptyLists_returnEmptyPageWithoutError() throws Exception {
        UUID loner = registerUser("loner_");
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", loner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mockMvc.perform(get("/api/v1/public/users/{userId}/following", loner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    void paginationContract_clampsOversizedPageSizeAndRejectsNonPositivePage() throws Exception {
        UUID target = registerUser("page_t_");
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", target).param("pageSize", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(100));

        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", target).param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        mockMvc.perform(get("/api/v1/public/users/{userId}/following", target).param("pageSize", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
    }

    @Test
    void missingOrSoftDeletedTarget_returns50002() throws Exception {
        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", UuidV7Generator.generate()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));

        UUID softDeleted = registerUser("gone_");
        jdbcTemplate.update("UPDATE sys_user SET deleted_at = now() WHERE id = ?", softDeleted);
        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", softDeleted))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", softDeleted))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));
    }

    private void followAs(UUID followerId, UUID followeeId) throws Exception {
        String token = login(accountOf(followerId));
        mockMvc.perform(post("/api/v1/users/{userId}/follow", followeeId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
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

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
