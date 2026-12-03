package com.landfall.module.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Test;

/**
 * 纯逻辑单测：关注/互关门面的空输入短路、查询次数与单对语义，不启动 Spring。
 */
class MutualFollowDirectoryTest {

    private static final UUID VIEWER = UUID.fromString("019ac0d6-d400-7000-8000-000000000101");
    private static final UUID MUTUAL = UUID.fromString("019ac0d6-d400-7000-8000-000000000102");
    private static final UUID ONE_WAY = UUID.fromString("019ac0d6-d400-7000-8000-000000000103");

    @Test
    void findMutualFollows_returnsEmptyWithoutCallingLookupForGuestOrEmptyCandidates() {
        List<Object> mutualCalls = new ArrayList<>();
        List<Object> followCalls = new ArrayList<>();
        MutualFollowDirectory directory = new MutualFollowDirectory(
                (viewerId, candidateIds) -> {
                    mutualCalls.add(viewerId);
                    return Set.of(MUTUAL);
                },
                (viewerId, targetUserId) -> {
                    followCalls.add(viewerId);
                    return true;
                });

        assertTrue(directory.findMutualFollows(null, Set.of(MUTUAL)).isEmpty());
        assertTrue(directory.findMutualFollows(VIEWER, Set.of()).isEmpty());
        assertEquals(List.of(), mutualCalls);
        assertEquals(List.of(), followCalls);
    }

    @Test
    void findMutualFollows_returnsLookupResultAsImmutableCopy() {
        MutualFollowDirectory directory = directory(Set.of(MUTUAL), Set.of(MUTUAL));

        Set<UUID> mutual = directory.findMutualFollows(VIEWER, Set.of(MUTUAL, ONE_WAY));

        assertEquals(Set.of(MUTUAL), mutual);
        assertThrows(UnsupportedOperationException.class, () -> mutual.add(ONE_WAY));
    }

    @Test
    void isMutualFollow_isFalseForGuestSelfOrNonMutualPair() {
        MutualFollowDirectory directory = directory(Set.of(MUTUAL), Set.of(MUTUAL, ONE_WAY));

        assertFalse(directory.isMutualFollow(null, MUTUAL));
        assertFalse(directory.isMutualFollow(VIEWER, null));
        assertFalse(directory.isMutualFollow(VIEWER, VIEWER));
        assertFalse(directory.isMutualFollow(VIEWER, ONE_WAY));
        assertTrue(directory.isMutualFollow(VIEWER, MUTUAL));
    }

    @Test
    void isFollowing_isFalseForGuestSelfOrNotFollowed() {
        MutualFollowDirectory directory = directory(Set.of(MUTUAL), Set.of(MUTUAL, ONE_WAY));

        assertFalse(directory.isFollowing(null, MUTUAL));
        assertFalse(directory.isFollowing(VIEWER, null));
        assertFalse(directory.isFollowing(VIEWER, VIEWER));
        assertTrue(directory.isFollowing(VIEWER, MUTUAL));
        assertTrue(directory.isFollowing(VIEWER, ONE_WAY));
        assertFalse(directory.isFollowing(VIEWER, UUID.randomUUID()));
    }

    @Test
    void lookupsAreNotCalledForGuestOrSelfChecks() {
        List<Object> followCalls = new ArrayList<>();
        BiPredicate<UUID, UUID> followLookup = (viewerId, targetUserId) -> {
            followCalls.add(viewerId);
            return true;
        };
        MutualFollowDirectory directory = new MutualFollowDirectory((viewerId, candidateIds) -> Set.of(), followLookup);

        directory.isFollowing(null, MUTUAL);
        directory.isFollowing(VIEWER, VIEWER);

        assertEquals(List.of(), followCalls);
    }

    private static MutualFollowDirectory directory(Set<UUID> mutuals, Set<UUID> followed) {
        return new MutualFollowDirectory(
                (viewerId, candidateIds) -> mutuals, (viewerId, targetUserId) -> followed.contains(targetUserId));
    }
}
