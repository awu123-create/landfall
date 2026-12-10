import { deletePost, isApiError } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { handleUnauthorizedAuthError } from "@/features/auth";
import { feedKeys } from "@/features/feed";
import { useAuthSessionStore } from "@/stores/auth-session";

/** 逻辑删除：只置 status=DELETED，服务端保留可见性与素材绑定。 */
export function useDeletePostMutation() {
  const queryClient = useQueryClient();
  const authSession = useAuthSessionStore();

  return useMutation({
    mutationFn: (postId: string) => deletePost(postId),
    onSuccess: (_result, postId) => {
      queryClient.removeQueries({ queryKey: feedKeys.detail(postId) });
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
    },
    onError: (error) => {
      if (
        isApiError(error) &&
        (error.httpStatus === 401 || error.code === 20001 || error.code === 20006)
      ) {
        handleUnauthorizedAuthError(error, authSession, queryClient);
      }
    },
  });
}
