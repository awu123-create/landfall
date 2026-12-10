import { isApiError } from "@landfall/shared";
import { computed, ref, type MaybeRefOrGetter } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import type { MockInteractionSeed } from "./mock-interaction";
import { useInteractionMutation, type InteractionAction } from "./queries";

/**
 * 点赞/收藏按钮的点击逻辑：游客先引导登录、登录后幂等写入、401 统一弹登录框。
 */
export function useInteractionAction(
  postId: MaybeRefOrGetter<string>,
  seed?: MaybeRefOrGetter<MockInteractionSeed | undefined>,
) {
  const authSession = useAuthSessionStore();
  const interactionMutation = useInteractionMutation(postId, seed);
  const errorMessage = ref<string | null>(null);

  async function run(action: InteractionAction, loginNotice: string): Promise<void> {
    errorMessage.value = null;
    if (!authSession.token) {
      authSession.openAuthDialog("login", loginNotice);
      return;
    }
    try {
      await interactionMutation.mutateAsync(action);
    } catch (error) {
      if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
        authSession.openAuthDialog("login", error.message);
        return;
      }
      errorMessage.value = isApiError(error) ? error.message : "操作失败，请稍后重试";
    }
  }

  return {
    errorMessage,
    isPending: computed(() => interactionMutation.isPending.value),
    toggleLike: (isLiked: boolean) => run(isLiked ? "unlike" : "like", "登录后即可点赞"),
    toggleCollect: (isCollected: boolean) =>
      run(isCollected ? "uncollect" : "collect", "登录后即可收藏"),
  };
}
