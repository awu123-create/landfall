import { createRouter, createWebHistory } from "vue-router";
import { ADMIN_PERMISSIONS, type AdminPermission } from "@/auth/permissions";
import { useAdminSessionStore } from "@/stores/admin-session";
import { decideAdminRouteGate, resolveFirstPermittedAdminRoute } from "./guard";

function resolveAdminEntryRedirect() {
  const session = useAdminSessionStore();
  if (!session.token || !session.currentUser) {
    return { name: "admin-login" };
  }
  return {
    name: resolveFirstPermittedAdminRoute(session.permissions)?.name ?? "admin-forbidden",
  };
}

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
          name: "admin-root",
          redirect: resolveAdminEntryRedirect,
        },
        {
          path: "dashboard",
          name: "admin-dashboard",
          component: () => import("@/views/DashboardView.vue"),
          meta: { title: "数据概览", permission: ADMIN_PERMISSIONS.stat },
        },
        {
          path: "users",
          name: "admin-users",
          component: () => import("@/views/UsersView.vue"),
          meta: { title: "用户管理", permission: ADMIN_PERMISSIONS.user },
        },
        {
          path: "roles",
          name: "admin-roles",
          component: () => import("@/views/RbacView.vue"),
          meta: { title: "角色权限", permission: ADMIN_PERMISSIONS.role },
        },
        {
          path: "posts",
          name: "admin-posts",
          component: () => import("@/views/PostsView.vue"),
          meta: { title: "作品管理", permission: ADMIN_PERMISSIONS.post },
        },
        {
          path: "comments",
          name: "admin-comments",
          component: () => import("@/views/CommentsView.vue"),
          meta: { title: "评论管理", permission: ADMIN_PERMISSIONS.comment },
        },
        {
          path: "audit-queue",
          name: "admin-audit-queue",
          component: () => import("@/views/AuditQueueView.vue"),
          meta: { title: "内容复审", permission: ADMIN_PERMISSIONS.audit },
        },
        {
          path: "tags",
          name: "admin-tags",
          component: () => import("@/views/TagsView.vue"),
          meta: { title: "标签管理", permission: ADMIN_PERMISSIONS.tag },
        },
        {
          path: "words",
          name: "admin-words",
          component: () => import("@/views/SensitiveWordsView.vue"),
          meta: { title: "敏感词库", permission: ADMIN_PERMISSIONS.word },
        },
      ],
    },
    {
      path: "/:pathMatch(.*)*",
      redirect: resolveAdminEntryRedirect,
    },
  ],
});

/**
 * 后台准入守卫：先补齐管理员信息（含 `admin:access` 与细粒度权限点），再交给纯函数决策。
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

  const requiredPermission = (to.meta.permission as AdminPermission | undefined) ?? null;
  const decision = decideAdminRouteGate({
    routeName: to.name ? String(to.name) : null,
    requiresAdminAccess: Boolean(to.meta.requiresAdminAccess),
    requiredPermission,
    isAuthenticated: Boolean(session.token),
    permissions: session.permissions,
  });

  if (decision.type === "allow") {
    return true;
  }
  if (decision.name === "admin-login" && to.name !== "admin-login") {
    return { name: decision.name, query: { redirect: to.fullPath } };
  }
  if (decision.name === "admin-forbidden") {
    return {
      name: decision.name,
      query: {
        from: to.fullPath,
        ...(requiredPermission === null ? {} : { perm: requiredPermission }),
      },
    };
  }
  return { name: decision.name };
});
