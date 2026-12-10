import { createRouter, createWebHistory } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";
import { decideAdminRouteGate } from "./guard";

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: "/login",
      name: "admin-login",
      component: () => import("@/views/LoginView.vue"),
      meta: { title: "登录" },
    },
    {
      path: "/403",
      name: "admin-forbidden",
      component: () => import("@/views/ForbiddenView.vue"),
      meta: { title: "无访问权限" },
    },
    {
      path: "/",
      component: () => import("@/layouts/AdminShell.vue"),
      meta: { requiresAdminAccess: true },
      children: [
        {
          path: "",
          redirect: { name: "admin-dashboard" },
        },
        {
          path: "dashboard",
          name: "admin-dashboard",
          component: () => import("@/views/DashboardView.vue"),
          meta: { title: "数据概览", requiresAdminAccess: true },
        },
      ],
    },
    {
      path: "/:pathMatch(.*)*",
      redirect: { name: "admin-dashboard" },
    },
    {
      path: "/words",
      name: "admin-words",
      component: () => import("@/views/SensitiveWordsView.vue"),
    },
  ],
});

/**
 * 后台准入守卫：先补齐管理员信息（含 `admin:access` 权限点），再交给纯函数决策。
 * 令牌失效或后端不可用时清理会话并回登录页，避免停留在半登录状态。
 */
router.beforeEach(async (to) => {
  const session = useAdminSessionStore();

  if (session.token && !session.currentUser) {
    try {
      await session.ensureCurrentUser();
    } catch {
      session.clearSession();
    }
  }

  const decision = decideAdminRouteGate({
    routeName: to.name ? String(to.name) : null,
    requiresAdminAccess: Boolean(to.meta.requiresAdminAccess),
    isAuthenticated: Boolean(session.token),
    hasAdminAccess: session.hasAdminAccess,
  });

  if (decision.type === "allow") {
    return true;
  }
  if (decision.name === "admin-login" && to.name !== "admin-login") {
    return { name: decision.name, query: { redirect: to.fullPath } };
  }
  return { name: decision.name };
});
