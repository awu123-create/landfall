import { listComments1, restoreComment, takedownComment } from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import {
  isValidCommentPostId,
  toListComments1Params,
  type CommentFilters,
} from "./comment-filters";

export const adminCommentKeys = {
  all: ["admin", "comments"] as const,
  list: (filters: CommentFilters) => [...adminCommentKeys.all, "list", filters] as const,
};

function invalidateComments(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: adminCommentKeys.all });
}

export function useAdminCommentsQuery(filters: MaybeRefOrGetter<CommentFilters>) {
  return useQuery({
    queryKey: computed(() => adminCommentKeys.list(toValue(filters))),
    queryFn: ({ signal }) => listComments1(toListComments1Params(toValue(filters)), { signal }),
    enabled: computed(() => isValidCommentPostId(toValue(filters).postId)),
    placeholderData: (previous) => previous,
  });
}

export function useTakedownCommentMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (commentId: string) => takedownComment(commentId),
    onSuccess: () => invalidateComments(queryClient),
  });
}

export function useRestoreCommentMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (commentId: string) => restoreComment(commentId),
    onSuccess: () => invalidateComments(queryClient),
  });
}
