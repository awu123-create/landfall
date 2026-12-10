import { createPost, isApiError, updatePost, type CreatePostReq } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { handleUnauthorizedAuthError } from "@/features/auth";
import { feedKeys } from "@/features/feed";
import { useAuthSessionStore } from "@/stores/auth-session";

export interface SavePostVariables {
  /** 为空表示新建；非空表示编辑该作品。 */
  postId?: string;
  req: CreatePostReq;
}

/** 新建与编辑共用一条写链路：成功后失效信息流缓存并跳详情。 */
export function useSavePostMutation() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const authSession = useAuthSessionStore();

  return useMutation({
    mutationFn: async ({ postId, req }: SavePostVariables) => {
      if (postId) {
        await updatePost(postId, req);
        return postId;
      }
      const created = await createPost(req);
      return created.postId;
    },
    onSuccess: (postId) => {
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
      void router.push({ name: "post-detail", params: { postId } });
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
