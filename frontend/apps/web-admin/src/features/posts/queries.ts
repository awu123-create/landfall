import {
  deletePost1,
  listPosts,
  restorePost,
  takedownPost,
  type ListPostsParams,
} from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";

export const adminPostKeys = {
  all: ["admin", "posts"] as const,
  list: (params: ListPostsParams) => [...adminPostKeys.all, "list", params] as const,
};

function invalidatePosts(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: adminPostKeys.all });
}

export function useAdminPostsQuery(params: MaybeRefOrGetter<ListPostsParams>) {
  return useQuery({
    queryKey: computed(() => adminPostKeys.list(toValue(params))),
    queryFn: () => listPosts(toValue(params)),
    placeholderData: (previous) => previous,
  });
}

export function useTakedownPostMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (postId: string) => takedownPost(postId),
    onSuccess: () => invalidatePosts(queryClient),
  });
}

export function useRestorePostMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (postId: string) => restorePost(postId),
    onSuccess: () => invalidatePosts(queryClient),
  });
}

export function useDeleteAdminPostMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (postId: string) => deletePost1(postId),
    onSuccess: () => invalidatePosts(queryClient),
  });
}
