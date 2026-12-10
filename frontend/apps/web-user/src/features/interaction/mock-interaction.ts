/**
 * 演示模式下的互动状态（不连后端）。
 *
 * <p>与 `features/feed/mock-posts.ts` 配合使用：当 `isMockFeedEnabled()` 为真时，
 * 详情页展示的是演示作品，点赞/收藏也走本模块的内存状态，避免在离线演示时打真实接口报错。
 * 计数以详情页带入的 `post.stats` 作为初始值，点一下本地 +1 / -1。
 */

import type { PostInteractionStateResp } from "@landfall/shared";

export interface MockInteractionSeed {
  likeCount?: number;
  collectCount?: number;
}

export type MockInteractionAction = "like" | "unlike" | "collect" | "uncollect";

const states = new Map<string, PostInteractionStateResp>();

export function mockInteractionState(
  postId: string,
  seed?: MockInteractionSeed,
): PostInteractionStateResp {
  const existing = states.get(postId);
  if (existing) {
    return existing;
  }
  const initial: PostInteractionStateResp = {
    liked: false,
    likeCount: seed?.likeCount ?? 0,
    collected: false,
    collectCount: seed?.collectCount ?? 0,
  };
  states.set(postId, initial);
  return initial;
}

export function toggleMockInteraction(
  postId: string,
  action: MockInteractionAction,
  seed?: MockInteractionSeed,
): PostInteractionStateResp {
  const current = mockInteractionState(postId, seed);
  const next: PostInteractionStateResp = { ...current };
  switch (action) {
    case "like":
      if (!current.liked) {
        next.liked = true;
        next.likeCount = current.likeCount + 1;
      }
      break;
    case "unlike":
      if (current.liked) {
        next.liked = false;
        next.likeCount = Math.max(0, current.likeCount - 1);
      }
      break;
    case "collect":
      if (!current.collected) {
        next.collected = true;
        next.collectCount = current.collectCount + 1;
      }
      break;
    case "uncollect":
      if (current.collected) {
        next.collected = false;
        next.collectCount = Math.max(0, current.collectCount - 1);
      }
      break;
  }
  states.set(postId, next);
  return next;
}
