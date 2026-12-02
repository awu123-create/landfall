import { createRouter, createWebHistory } from "vue-router";

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: "/",
      name: "home",
      component: () => import("@/views/HomePlaceholderView.vue"),
    },
    {
      path: "/u/:userId",
      name: "profile",
      component: () => import("@/views/ProfileView.vue"),
    },
    {
      path: "/u/:userId/followers",
      name: "profile-followers",
      component: () => import("@/views/FollowListView.vue"),
    },
    {
      path: "/u/:userId/following",
      name: "profile-following",
      component: () => import("@/views/FollowListView.vue"),
    },
  ],
});
