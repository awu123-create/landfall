import {
  follow as followUser,
  followers,
  following,
  profile,
  unfollow as unfollowUser,
  type PageResultUserSummaryResp,
} from "@landfall/shared";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";

export type FollowListMode = "followers" | "following";

export const socialKeys = {
  all: ["social"] as const,
  profile: (userId: string) => [...socialKeys.all, "profile", userId] as const,
  followLists: (userId: string) => [...socialKeys.all, "follow-list", userId] as const,
  followList: (userId: string, mode: FollowListMode, page: number) =>
    [...socialKeys.followLists(userId), mode, page] as const,
};

export function useProfileQuery(userId: MaybeRefOrGetter<string>) {
  return useQuery({
    queryKey: computed(() => socialKeys.profile(toValue(userId))),
    queryFn: () => profile(toValue(userId)),
  });
}

export function useFollowListQuery(
  userId: MaybeRefOrGetter<string>,
  mode: MaybeRefOrGetter<FollowListMode>,
  page: MaybeRefOrGetter<number>,
) {
  return useQuery({
    queryKey: computed(() => socialKeys.followList(toValue(userId), toValue(mode), toValue(page))),
    queryFn: (): Promise<PageResultUserSummaryResp> => {
      const params = { page: toValue(page) };
      return toValue(mode) === "followers"
        ? followers(toValue(userId), params)
        : following(toValue(userId), params);
    },
    placeholderData: keepPreviousData,
  });
}

/**
 * 关注/取关：成功后就地回写主页缓存并失效列表，前端无需二次刷新。
 */
export function useSetFollowMutation(userId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (shouldFollow: boolean) => {
      const targetUserId = toValue(userId);
      return shouldFollow ? followUser(targetUserId) : unfollowUser(targetUserId);
    },
    onSuccess: (state) => {
      const targetUserId = toValue(userId);
      queryClient.setQueryData(socialKeys.profile(targetUserId), (previous: unknown) => {
        if (!previous || typeof previous !== "object") {
          return previous;
        }
        return {
          ...(previous as Record<string, unknown>),
          following: state.following,
          mutualFollow: state.mutualFollow,
          followerCount: state.followerCount,
        };
      });
      void queryClient.invalidateQueries({ queryKey: socialKeys.followLists(targetUserId) });
    },
  });
}
