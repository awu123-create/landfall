package com.landfall.module.auth.internal.account;

import java.util.Collection;
import java.util.UUID;

public interface RbacCache {

    RbacSnapshot loadForUser(UUID userId, long expectedRbacVersion);

    void evict(UUID userId);

    void evictAll(Collection<UUID> userIds);
}
