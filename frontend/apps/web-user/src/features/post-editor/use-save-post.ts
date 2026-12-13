import { createPost, updatePost, type CreatePostReq } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { feedKeys } from "@/features/feed";
import { postEditorKeys } from "./use-edit-draft";

export interface SavePostVariables {
  /** 为空表示新建；非空表示编辑该作品。 */
  postId?: string;
  req: CreatePostReq;
}

/** 新建与编辑共用一条写链路：成功后失效信息流缓存并跳详情。 */
export function useSavePostMutation() {
  const router = useRouter();
  const queryClient = useQueryClient();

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
      queryClient.removeQueries({ queryKey: postEditorKeys.draft(postId) });
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
      void router.push({ name: "post-detail", params: { postId } });
    },
  });
}
