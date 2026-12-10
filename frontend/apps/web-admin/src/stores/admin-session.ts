import { createTokenStorage, me, type AuthUserResp } from "@landfall/shared";
import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { ADMIN_ACCESS_PERMISSION } from "@/auth/permissions";

export { ADMIN_ACCESS_PERMISSION };

const TOKEN_STORAGE_KEY = "landfall:admin:token";

const tokenStorage = createTokenStorage(TOKEN_STORAGE_KEY);

export const useAdminSessionStore = defineStore("admin-session", () => {
  const token = ref<string | null>(tokenStorage.get());
  const currentUser = ref<AuthUserResp | null>(null);
  const permissions = ref<readonly string[]>([]);

  let pendingUserLoad: Promise<AuthUserResp> | null = null;

  const hasAdminAccess = computed(() => permissions.value.includes(ADMIN_ACCESS_PERMISSION));

  function has(permission: string): boolean {
    return permissions.value.includes(permission);
  }

  function applySession(nextToken: string, user: AuthUserResp): void {
    tokenStorage.set(nextToken);
    token.value = nextToken;
    currentUser.value = user;
    permissions.value = user.permissions;
  }

  function clearSession(): void {
    tokenStorage.clear();
    token.value = null;
    currentUser.value = null;
    permissions.value = [];
  }

  /**
   * 懒加载当前管理员信息（路由守卫与页面共用）。
   * 并发调用复用同一次请求；失败（令牌失效/后端不可用）直接抛出，由调用方清理会话。
   */
  async function ensureCurrentUser(): Promise<AuthUserResp> {
    if (currentUser.value) {
      return currentUser.value;
    }
    if (!token.value) {
      throw new Error("当前没有后台登录会话，无法加载管理员信息");
    }
    pendingUserLoad ??= me()
      .then((user) => {
        currentUser.value = user;
        permissions.value = user.permissions;
        return user;
      })
      .finally(() => {
        pendingUserLoad = null;
      });
    return pendingUserLoad;
  }

  return {
    token,
    currentUser,
    permissions,
    hasAdminAccess,
    has,
    applySession,
    clearSession,
    ensureCurrentUser,
  };
});
