import { isApiError } from "@landfall/shared";
import { computed, ref, toValue, type MaybeRefOrGetter } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { useSetFollowMutation } from "./queries";

export interface FollowActionOptions {
  userId: MaybeRefOrGetter<string>;
  isFollowing: MaybeRefOrGetter<boolean>;
  isMutualFollow: MaybeRefOrGetter<boolean>;
  isSelf: MaybeRefOrGetter<boolean>;
}

/**
 * 三态关注按钮的状态与点击逻辑：游客引导登录、登录后幂等关注/取关、401 统一弹登录。
 */
export function useFollowAction(
  options: FollowActionOptions,
  onChange?: (following: boolean) => void,
) {
  const authSession = useAuthSessionStore();
  const followMutation = useSetFollowMutation(options.userId);
  const errorMessage = ref<string | null>(null);

  const label = computed(() => {
    if (toValue(options.isSelf)) {
      return "本人主页";
    }
    if (!toValue(options.isFollowing)) {
      return "关注";
    }
    return toValue(options.isMutualFollow) ? "互相关注" : "已关注";
  });

  const hint = computed(() => {
    if (toValue(options.isSelf)) {
      return "这是你自己的主页";
    }
    return toValue(options.isFollowing) ? "点击取消关注" : "关注该用户";
  });

  async function handleClick(): Promise<void> {
    if (toValue(options.isSelf) || followMutation.isPending.value) {
      return;
    }
    errorMessage.value = null;
    if (!authSession.token) {
      authSession.openAuthDialog("login", "登录后即可关注 TA");
      return;
    }
    try {
      const shouldFollow = !toValue(options.isFollowing);
      await followMutation.mutateAsync(shouldFollow);
      onChange?.(shouldFollow);
    } catch (error) {
      if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
        authSession.openAuthDialog("login", error.message);
        return;
      }
      errorMessage.value = isApiError(error) ? error.message : "操作失败，请稍后重试";
    }
  }

  return {
    label,
    hint,
    errorMessage,
    isPending: computed(() => followMutation.isPending.value),
    handleClick,
  };
}
