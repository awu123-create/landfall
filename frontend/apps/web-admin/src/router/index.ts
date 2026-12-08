import { createRouter, createWebHistory } from "vue-router";

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: "/",
      name: "admin-home",
      component: () => import("@/views/AdminPlaceholderView.vue"),
    },
    {
      path: "/dashboard",
      name: "admin-dashboard",
      component: () => import("@/views/DashboardView.vue"),
    },
    {
      path: "/words",
      name: "admin-words",
      component: () => import("@/views/SensitiveWordsView.vue"),
    },
  ],
});
