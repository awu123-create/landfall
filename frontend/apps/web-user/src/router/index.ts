import { createRouter, createWebHistory } from "vue-router";

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: "/",
      name: "discover",
      component: () => import("@/views/DiscoverView.vue"),
    },
    {
      path: "/following",
      name: "following",
      component: () => import("@/views/FollowingView.vue"),
    },
    {
      path: "/search",
      name: "search",
      component: () => import("@/views/SearchView.vue"),
    },
    {
      path: "/posts/:postId",
      name: "post-detail",
      component: () => import("@/views/PostDetailView.vue"),
    },
    {
      path: "/posts/:postId/edit",
      name: "post-edit",
      component: () => import("@/views/PostEditorView.vue"),
    },
    {
      path: "/my-posts",
      name: "my-posts",
      component: () => import("@/views/MyPostsView.vue"),
    },
    {
      // 「我的」入口：按设计跳个人主页，未登录拉登录框
      path: "/me",
      name: "me",
      component: () => import("@/views/MyPageRedirectView.vue"),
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
      path: "/publish",
      name: "publish",
      component: () => import("@/views/PublishView.vue"),
    },
    {
      path: "/u/:userId/following",
      name: "profile-following",
      component: () => import("@/views/FollowListView.vue"),
    },
    {
      path: "/collections",
      name: "collections",
      component: () => import("@/views/CollectionView.vue"),
    },
  ],
  // 从详情返回列表时恢复原滚动位置，否则瀑布流会跳回顶部丢失浏览进度
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition ?? { top: 0 };
  },
});
