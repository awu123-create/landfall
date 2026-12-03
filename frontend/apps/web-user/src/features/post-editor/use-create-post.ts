import { createPost, isApiError, type CreatePostReq } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { handleUnauthorizedAuthError } from "@/features/auth";
import { feedKeys } from "@/features/feed";
import { useAuthSessionStore } from "@/stores/auth-session";

export function useCreatePostMutation() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const authSession = useAuthSessionStore();

  return useMutation({
    mutationFn: (req: CreatePostReq) => createPost(req),
    onSuccess: (resp) => {
      // 新作品发布后，让列表/详情缓存失效；#24 接入真实读接口后会自动刷新
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
      void router.push({ name: "post-detail", params: { postId: resp.postId } });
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
