import { deletePost } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { feedKeys } from "@/features/feed";
import { postEditorKeys } from "./use-edit-draft";

/** 逻辑删除：只置 status=DELETED，服务端保留可见性与素材绑定。 */
export function useDeletePostMutation() {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (postId: string) => deletePost(postId),
    onSuccess: (_result, postId) => {
      queryClient.removeQueries({ queryKey: postEditorKeys.draft(postId) });
      queryClient.removeQueries({ queryKey: feedKeys.detail(postId) });
      void queryClient.invalidateQueries({ queryKey: feedKeys.all });
    },
  });
}
