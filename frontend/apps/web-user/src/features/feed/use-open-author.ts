import { useRoute, useRouter } from "vue-router";

/**
 * 打开某个用户的主页。
 *
 * <p>三个分支，避免历史栈里堆出重复条目：
 * <ol>
 *   <li>当前已经在该用户主页 → 不动作（点了没反应比跳回自己更符合直觉）；</li>
 *   <li>上一页就是该用户主页（从主页点进作品再点头像）→ 回退，而不是再压一条；</li>
 *   <li>其余情况 → 正常跳转到 `/u/:userId`。</li>
 * </ol>
 */
export function useOpenAuthorProfile(): (authorId: string) => void {
  const router = useRouter();
  const route = useRoute();

  return (authorId: string) => {
    const target = `/u/${authorId}`;
    if (!authorId || route.path === target) {
      return;
    }

    const previous = router.options.history.state.back;
    if (typeof previous === "string" && previous === target) {
      router.back();
      return;
    }

    void router.push({ name: "profile", params: { userId: authorId } });
  };
}
