<script setup lang="ts">
import { ADMIN_PERMISSIONS } from "@/auth/permissions";
import { AdminAccountCard } from "@/features/admin-auth";
import { Button } from "@landfall/ui";
import {
  ChevronRight,
  FileText,
  LayoutDashboard,
  Menu,
  MessageSquare,
  ShieldAlert,
  ShieldCheck,
  Tags,
  Users,
  X,
} from "@lucide/vue";
import { computed, ref } from "vue";
import { RouterLink, RouterView, useRoute, useRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";

const route = useRoute();
const router = useRouter();
const session = useAdminSessionStore();

const isMobileNavOpen = ref(false);

const pageTitle = computed(() =>
  typeof route.meta.title === "string" ? route.meta.title : "管理后台",
);

const ALL_NAV_ITEMS = [
  {
    name: "admin-dashboard",
    label: "数据概览",
    to: "/dashboard",
    icon: LayoutDashboard,
    permission: ADMIN_PERMISSIONS.stat,
  },
  {
    name: "admin-users",
    label: "用户管理",
    to: "/users",
    icon: Users,
    permission: ADMIN_PERMISSIONS.user,
  },
  {
    name: "admin-roles",
    label: "角色权限",
    to: "/roles",
    icon: ShieldCheck,
    permission: ADMIN_PERMISSIONS.role,
  },
  {
    name: "admin-posts",
    label: "作品管理",
    to: "/posts",
    icon: FileText,
    permission: ADMIN_PERMISSIONS.post,
  },
  {
    name: "admin-comments",
    label: "评论管理",
    to: "/comments",
    icon: MessageSquare,
    permission: ADMIN_PERMISSIONS.comment,
  },
  {
    name: "admin-tags",
    label: "标签管理",
    to: "/tags",
    icon: Tags,
    permission: ADMIN_PERMISSIONS.tag,
  },
  {
    name: "admin-words",
    label: "敏感词库",
    to: "/words",
    icon: ShieldAlert,
    permission: ADMIN_PERMISSIONS.word,
  },
];

const navItems = computed(() => ALL_NAV_ITEMS.filter((item) => session.has(item.permission)));

function isActiveNav(name: string): boolean {
  return route.name === name;
}

function closeMobileNav(): void {
  isMobileNavOpen.value = false;
}

function handleSignedOut(): void {
  closeMobileNav();
  void router.replace({ name: "admin-login" });
}
</script>

<template>
  <div class="flex min-h-screen bg-muted/30">
    <aside
      class="sticky top-0 hidden h-screen w-60 shrink-0 flex-col border-r border-border bg-background lg:flex"
    >
      <div class="flex h-14 items-center border-b border-border px-3">
        <RouterLink
          :to="{ name: 'admin-dashboard' }"
          aria-label="返回数据概览"
          class="flex w-full items-center gap-3 rounded-md px-2 py-1.5 transition-colors hover:bg-muted focus-visible:outline-2 focus-visible:outline-ring"
        >
          <span
            class="flex size-7 items-center justify-center rounded-md bg-primary text-primary-foreground"
            aria-hidden="true"
          >
            <ShieldCheck class="size-5" />
          </span>
          <div class="leading-tight">
            <p class="text-sm font-semibold text-foreground">见屿 Landfall</p>
            <p class="text-xs text-muted-foreground">管理后台</p>
          </div>
        </RouterLink>
      </div>

      <nav class="flex-1 space-y-0.5 p-2" aria-label="后台主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="item.to"
          class="flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] transition-colors"
          :class="
            isActiveNav(item.name)
              ? 'bg-muted font-medium text-foreground'
              : 'text-muted-foreground hover:bg-muted/60 hover:text-foreground'
          "
        >
          <component :is="item.icon" class="size-4" aria-hidden="true" />
          {{ item.label }}
        </RouterLink>
      </nav>

      <div class="border-t border-border p-3">
        <AdminAccountCard @signed-out="handleSignedOut" />
      </div>
    </aside>

    <div class="flex min-w-0 flex-1 flex-col">
      <header
        class="sticky top-0 z-20 flex h-14 items-center gap-3 border-b border-border bg-background px-4 sm:px-6"
      >
        <Button
          type="button"
          variant="ghost"
          size="icon"
          class="lg:hidden"
          aria-label="打开后台导航"
          @click="isMobileNavOpen = true"
        >
          <Menu class="size-5" aria-hidden="true" />
        </Button>

        <nav aria-label="面包屑" class="min-w-0">
          <ol class="flex items-center gap-1.5 text-sm">
            <li>
              <RouterLink
                :to="{ name: 'admin-dashboard' }"
                class="text-muted-foreground transition-colors hover:text-foreground"
              >
                管理后台
              </RouterLink>
            </li>
            <li class="text-muted-foreground/70" aria-hidden="true">
              <ChevronRight class="size-3.5" />
            </li>
            <li class="truncate font-medium text-foreground" aria-current="page">
              {{ pageTitle }}
            </li>
          </ol>
        </nav>

        <p class="ml-auto hidden text-xs text-muted-foreground sm:block">
          需 <code class="font-mono">admin:access</code> 权限
        </p>
      </header>

      <main class="min-w-0 flex-1 bg-muted/20 px-4 py-5 sm:px-6">
        <RouterView />
      </main>
    </div>

    <div v-if="isMobileNavOpen" class="fixed inset-0 z-40 lg:hidden">
      <div class="absolute inset-0 bg-black/40" aria-hidden="true" @click="closeMobileNav" />
      <div class="absolute inset-y-0 left-0 flex w-72 flex-col bg-background shadow-xl">
        <div class="flex h-14 items-center justify-between border-b border-border px-4">
          <span class="text-sm font-semibold text-foreground">后台导航</span>
          <Button
            type="button"
            variant="ghost"
            size="icon"
            aria-label="关闭后台导航"
            @click="closeMobileNav"
          >
            <X class="size-4" aria-hidden="true" />
          </Button>
        </div>

        <nav class="flex-1 space-y-0.5 p-2" aria-label="后台主导航（移动端）">
          <RouterLink
            v-for="item in navItems"
            :key="item.name"
            :to="item.to"
            class="flex h-8 items-center gap-2.5 rounded-md px-2.5 text-[13px] transition-colors"
            :class="
              isActiveNav(item.name)
                ? 'bg-muted font-medium text-foreground'
                : 'text-muted-foreground hover:bg-muted/60 hover:text-foreground'
            "
            @click="closeMobileNav"
          >
            <component :is="item.icon" class="size-4" aria-hidden="true" />
            {{ item.label }}
          </RouterLink>
        </nav>

        <div class="border-t border-border p-3">
          <AdminAccountCard @signed-out="handleSignedOut" />
        </div>
      </div>
    </div>
  </div>
</template>
