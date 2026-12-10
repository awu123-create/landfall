package com.landfall.module.admin.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.module.post.PostAdminQuery;
import com.landfall.module.post.PostAdminSummary;
import com.landfall.module.post.PostModerationService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AdminPostControllerTest {

    @Mock
    private PostModerationService postModerationService;

    @InjectMocks
    private AdminPostController controller;

    @Test
    void listPosts_mapsEveryFilterIntoAdminQuery() {
        UUID authorId = UUID.randomUUID();
        PageResult<PostAdminSummary> page = PageResult.of(List.of(), new PageQuery(2, 20), 0);
        when(postModerationService.search(any(PostAdminQuery.class))).thenReturn(page);

        var response = controller.listPosts("TAKEDOWN", "露营", "IMAGE", authorId, 2, 20);

        ArgumentCaptor<PostAdminQuery> captor = ArgumentCaptor.forClass(PostAdminQuery.class);
        verify(postModerationService).search(captor.capture());
        PostAdminQuery query = captor.getValue();
        assertEquals("TAKEDOWN", query.status());
        assertEquals("露营", query.keyword());
        assertEquals("IMAGE", query.postType());
        assertEquals(authorId, query.authorId());
        assertEquals(2, query.page());
        assertEquals(20, query.pageSize());
        assertSame(page, response.data());
    }

    @Test
    void takedownPost_delegatesToModerationFacade() {
        UUID postId = UUID.randomUUID();

        controller.takedownPost(postId);

        verify(postModerationService).takedown(postId);
    }

    @Test
    void restorePost_delegatesToModerationFacade() {
        UUID postId = UUID.randomUUID();

        controller.restorePost(postId);

        verify(postModerationService).restore(postId);
    }

    @Test
    void deletePost_delegatesToSoftDelete() {
        UUID postId = UUID.randomUUID();

        controller.deletePost(postId);

        verify(postModerationService).softDelete(postId);
    }
}
