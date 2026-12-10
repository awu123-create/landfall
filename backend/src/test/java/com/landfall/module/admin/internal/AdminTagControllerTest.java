package com.landfall.module.admin.internal;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.module.post.TagAdminQuery;
import com.landfall.module.post.TagModerationService;
import com.landfall.module.post.TagSummary;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AdminTagControllerTest {

    @Mock
    private TagModerationService tagModerationService;

    @InjectMocks
    private AdminTagController controller;

    @Test
    void listTags_mapsKeywordAndPaginationIntoQuery() {
        PageResult<TagSummary> page = PageResult.of(List.of(), new PageQuery(1, 10), 0);
        when(tagModerationService.search(any(TagAdminQuery.class))).thenReturn(page);

        var response = controller.listTags("露营", 1, 10);

        ArgumentCaptor<TagAdminQuery> captor = ArgumentCaptor.forClass(TagAdminQuery.class);
        verify(tagModerationService).search(captor.capture());
        TagAdminQuery query = captor.getValue();
        assertSame("露营", query.keyword());
        assertSame(1, query.page());
        assertSame(10, query.pageSize());
        assertSame(page, response.data());
    }

    @Test
    void renameTag_delegatesNormalizedName() {
        UUID tagId = UUID.randomUUID();

        controller.renameTag(tagId, new UpdateAdminTagReq("#Camping "));

        verify(tagModerationService).rename(tagId, "#Camping ");
    }

    @Test
    void deleteTag_delegatesToFacade() {
        UUID tagId = UUID.randomUUID();

        controller.deleteTag(tagId);

        verify(tagModerationService).delete(tagId);
    }
}
