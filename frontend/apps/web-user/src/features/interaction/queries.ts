import {
  collect as collectPost,
  interactionState,
  like as likePost,
  uncollect as uncollectPost,
  unlike as unlikePost,
  type PostInteractionStateResp,
} from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { feedKeys, isMockFeedEnabled } from "@/features/feed";
import {
  mockInteractionState,
  toggleMockInteraction,
  type MockInteractionSeed,
} from "./mock-interaction";

export type InteractionAction = "like" | "unlike" | "collect" | "uncollect";

export const interactionKeys = {
  all: ["interaction"] as const,
  state: (postId: string) => [...interactionKeys.all, "state", postId] as const,
};

/**
 * 作品互动状态：公开读接口，游客同样可读（liked / collected 恒为 false）。
 *
 * <p>与发现流共用演示开关：`isMockFeedEnabled()` 为真时读本地演示状态，
 * 详情页会把 `post.stats` 作为初始计数传进来，保证离线演示时数字与页面一致。
 */
export function useInteractionStateQuery(
  postId: MaybeRefOrGetter<string>,
  seed?: MaybeRefOrGetter<MockInteractionSeed | undefined>,
) {
  return useQuery({
    queryKey: computed(() => interactionKeys.state(toValue(postId))),
    queryFn: () => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockInteractionState(id, toValue(seed)));
      }
      return interactionState(id);
    },
  });
}

/**
 * 点赞/收藏写操作：后端返回最新状态，成功后就地回写详情页缓存，按钮与计数无需重新拉取。
 */
export function useInteractionMutation(
  postId: MaybeRefOrGetter<string>,
  seed?: MaybeRefOrGetter<MockInteractionSeed | undefined>,
) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (action: InteractionAction): Promise<PostInteractionStateResp> => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(toggleMockInteraction(id, action, toValue(seed)));
      }
      switch (action) {
        case "like":
          return likePost(id);
        case "unlike":
          return unlikePost(id);
        case "collect":
          return collectPost(id);
        case "uncollect":
          return uncollectPost(id);
      }
    },
    onSuccess: (state) => {
      queryClient.setQueryData(interactionKeys.state(toValue(postId)), state);
      if (!isMockFeedEnabled()) {
        // posts.like_count / collect_count 已在同事务更新：失效详情缓存，让统计行与操作栏同一口径。
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(toValue(postId)) });
      }
    },
  });
}
