package com.landfall.module.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class MediaAssetBinderTest {

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final MediaAssetBinder binder =
            new MediaAssetBinder(jdbcTemplate, new MediaProperties(640, 9, 60, 24, 200));

    @Test
    void inspect_rejectsNullAssetIdElementWithoutQuerying() {
        UUID uploaderId = UUID.randomUUID();

        BusinessException ex = assertThrows(
                BusinessException.class, () -> binder.inspect(uploaderId, Arrays.asList(UUID.randomUUID(), null)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("素材 ID 不能为空"));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void inspect_rejectsMoreThanMaxImagesBeforeQuerying() {
        UUID uploaderId = UUID.randomUUID();
        List<UUID> tenIds = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            tenIds.add(UUID.randomUUID());
        }

        BusinessException ex = assertThrows(BusinessException.class, () -> binder.inspect(uploaderId, tenIds));

        assertEquals(ErrorCode.MEDIA_COUNT_INVALID, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("最多 9 张图片"));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void inspect_rejectsNullElementBeforeExceedingCountCheck() {
        // null 元素优先按 400 拒绝，而不是先落入数量校验或 SQL 拼接
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            ids.add(UUID.randomUUID());
        }
        ids.set(5, null);

        BusinessException ex = assertThrows(BusinessException.class, () -> binder.inspect(UUID.randomUUID(), ids));

        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void emptyOrNullList_selectsNothing() {
        // 契约边界：空列表直接返回无素材，不查库
        assertEquals(MediaSelection.none(), binder.inspect(UUID.randomUUID(), List.of()));
        assertEquals(MediaSelection.none(), binder.inspect(UUID.randomUUID(), null));
        verifyNoInteractions(jdbcTemplate);
    }
}
