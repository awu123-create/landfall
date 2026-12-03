package com.landfall.module.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 纯逻辑单测：互关门面的空输入短路、查询次数与单对语义，不启动 Spring。
 */
class MutualFollowDirectoryTest {

    private static final UUID VIEWER = UUID.fromString("019ac0d6-d400-7000-8000-000000000101");
    private static final UUID MUTUAL = UUID.fromString("019ac0d6-d400-7000-8000-000000000102");
    private static final UUID ONE_WAY = UUID.fromString("019ac0d6-d400-7000-8000-000000000103");

    @Test
    void findMutualFollows_returnsEmptyWithoutCallingLookupForGuestOrEmptyCandidates() {
        List<Object> calls = new ArrayList<>();
        MutualFollowDirectory directory = new MutualFollowDirectory((viewerId, candidateIds) -> {
            calls.add(viewerId);
            return Set.of(MUTUAL);
        });

        assertTrue(directory.findMutualFollows(null, Set.of(MUTUAL)).isEmpty());
        assertTrue(directory.findMutualFollows(VIEWER, Set.of()).isEmpty());
        assertEquals(List.of(), calls);
    }

    @Test
    void findMutualFollows_returnsLookupResultAsImmutableCopy() {
        MutualFollowDirectory directory = new MutualFollowDirectory((viewerId, candidateIds) -> Set.of(MUTUAL));

        Set<UUID> mutual = directory.findMutualFollows(VIEWER, Set.of(MUTUAL, ONE_WAY));

        assertEquals(Set.of(MUTUAL), mutual);
        assertThrows(UnsupportedOperationException.class, () -> mutual.add(ONE_WAY));
    }

    @Test
    void isMutualFollow_isFalseForGuestSelfOrNonMutualPair() {
        MutualFollowDirectory directory = new MutualFollowDirectory((viewerId, candidateIds) -> Set.of(MUTUAL));

        assertFalse(directory.isMutualFollow(null, MUTUAL));
        assertFalse(directory.isMutualFollow(VIEWER, null));
        assertFalse(directory.isMutualFollow(VIEWER, VIEWER));
        assertFalse(directory.isMutualFollow(VIEWER, ONE_WAY));
        assertTrue(directory.isMutualFollow(VIEWER, MUTUAL));
    }
}
