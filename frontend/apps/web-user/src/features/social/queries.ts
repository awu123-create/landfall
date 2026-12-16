import {
  follow as followUser,
  followers,
  following,
  profile,
  unfollow as unfollowUser,
  updateProfile,
  type PageResultUserSummaryResp,
  type UpdateProfileReq,
} from "@landfall/shared";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { authKeys } from "@/features/auth";
import { feedKeys } from "@/features/feed";
import { interactionKeys } from "@/features/interaction";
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
      // 详情页/关注流的关注按钮同样依赖服务端 viewerState，一次失效即可同步。
      void queryClient.invalidateQueries({ queryKey: feedKeys.details() });
      void queryClient.invalidateQueries({ queryKey: feedKeys.lists() });
      // 关注关系变化会影响检索结果和「我的收藏」里 FRIENDS 作品的可访问性。
      void queryClient.invalidateQueries({ queryKey: feedKeys.searches() });
      void queryClient.invalidateQueries({ queryKey: interactionKeys.collectionsAll() });
    },
  });
}

/**
 * 修改个人资料：成功后同步 `me` 缓存并刷新主页 / 信息流里的昵称。
 */
export function useUpdateProfileMutation() {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (req: UpdateProfileReq) => updateProfile(req),
    onSuccess: (user) => {
      queryClient.setQueryData(authKeys.me(), user);
      void queryClient.invalidateQueries({ queryKey: socialKeys.profile(user.userId) });
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
    },
  });
}
