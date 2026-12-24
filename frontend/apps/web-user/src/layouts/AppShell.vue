<script setup lang="ts">
import { AuthAccountMenu } from "@/features/auth";
import { isMockFeedEnabled } from "@/features/feed";
import { computed } from "vue";
import { RouterLink, useRoute } from "vue-router";
import { APP_NAV_ITEMS } from "./nav-items";

/**
 * 用户端全局导航壳。
 *
 * 断点策略（与 layouts/nav-items.ts 上的说明、以及 #26 的原型一致）：
 * - ≥1024px：左侧固定一屏导航栏 + 右侧内容区（顶部右侧统一放账号入口）；
 * - <1024px：顶部品牌栏 + 底部标签栏，左侧导航隐藏。
 *
 * 内容区只负责留白与滚动，页面结构由插槽传入的 views/ 薄壳决定。
 */
const route = useRoute();

const activeKey = computed(
  () => APP_NAV_ITEMS.find((item) => item.to !== undefined && item.to === route.path)?.key ?? null,
);

/** 演示数据角标：避免把本地演示数据误当成真实接口返回。 */
const showDemoBadge = computed(() => isMockFeedEnabled());
</script>

<template>
  <div class="flex min-h-screen bg-background">
    <a
      href="#app-main"
      class="sr-only focus:not-sr-only focus:absolute focus:left-3 focus:top-3 focus:z-50 focus:rounded-md focus:bg-background focus:px-3 focus:py-2 focus:text-sm focus:shadow-card"
    >
      跳到主要内容
    </a>

    <aside
      class="sticky top-0 hidden h-screen w-rail shrink-0 flex-col border-r border-border bg-background lg:flex"
      aria-label="站点导航"
    >
      <div class="flex h-16 items-center px-3">
        <RouterLink
          :to="{ name: 'discover' }"
          aria-label="返回首页"
          class="flex w-full items-center gap-2.5 rounded-full px-4 py-2 transition-colors hover:bg-muted focus-visible:outline-2 focus-visible:outline-ring"
        >
          <span
            class="grid size-8 place-items-center rounded-lg bg-primary text-sm font-bold text-primary-foreground"
            aria-hidden="true"
          >
            屿
          </span>
          <span class="text-base font-semibold tracking-wide text-foreground">见屿</span>
        </RouterLink>
      </div>

      <nav aria-label="主导航" class="flex flex-col gap-1 px-3 py-2">
        <template v-for="item in APP_NAV_ITEMS" :key="item.key">
          <RouterLink
            v-if="item.to"
            :to="item.to"
            :aria-current="activeKey === item.key ? 'page' : undefined"
            class="flex items-center gap-3 rounded-full px-4 py-2.5 text-base font-medium text-muted-foreground transition-colors hover:bg-muted/70 hover:text-foreground aria-[current=page]:bg-muted aria-[current=page]:font-semibold aria-[current=page]:text-foreground"
          >
            <component :is="item.icon" class="size-5 shrink-0" aria-hidden="true" />
            <span>{{ item.label }}</span>
          </RouterLink>

          <span
            v-else
            class="flex cursor-not-allowed items-center gap-3 rounded-full px-4 py-2.5 text-base text-muted-foreground/60"
            aria-disabled="true"
            :title="`${item.label}（即将上线）`"
          >
            <component :is="item.icon" class="size-5 shrink-0" aria-hidden="true" />
            <span>{{ item.label }}</span>
            <span class="ml-auto text-xs font-normal text-muted-foreground/60">待上线</span>
          </span>
        </template>
      </nav>
    </aside>

    <div class="flex min-w-0 flex-1 flex-col">
      <!-- 全端唯一挂载的顶栏账号入口：桌面位于主内容右上，移动端位于顶栏右侧 -->
      <header
        class="sticky top-0 z-20 flex min-h-16 flex-wrap items-center gap-x-3 gap-y-2 border-b border-border bg-background/95 px-4 py-2 backdrop-blur lg:h-16 lg:flex-nowrap lg:px-6 lg:py-0"
      >
        <RouterLink
          :to="{ name: 'discover' }"
          class="order-1 flex items-center gap-2 rounded-lg px-1.5 py-1 transition-colors hover:bg-muted lg:hidden"
        >
          <span
            class="grid size-7 place-items-center rounded-lg bg-primary text-xs font-bold text-primary-foreground"
            aria-hidden="true"
          >
            屿
          </span>
          <span class="text-sm font-semibold tracking-wide">见屿</span>
        </RouterLink>

        <div
          v-if="$slots['header-left']"
          class="order-3 flex w-full min-w-0 flex-wrap items-center gap-x-3 gap-y-2 lg:order-none lg:w-auto lg:flex-1 lg:flex-nowrap"
        >
          <slot name="header-left" />
        </div>

        <div class="order-2 ml-auto flex items-center lg:order-none">
          <AuthAccountMenu compact />
        </div>
      </header>

      <main id="app-main" class="min-w-0 flex-1 pb-tabbar lg:pb-0">
        <slot />
      </main>
    </div>

    <span
      v-if="showDemoBadge"
      class="pointer-events-none fixed bottom-2 left-2 z-40 rounded-full bg-amber-500 px-2 py-0.5 text-[10px] font-medium text-white shadow"
    >
      演示数据
    </span>

    <nav
      aria-label="主导航"
      class="fixed inset-x-0 bottom-0 z-30 flex h-tabbar border-t border-border bg-background/95 backdrop-blur lg:hidden"
    >
      <template v-for="item in APP_NAV_ITEMS" :key="item.key">
        <RouterLink
          v-if="item.to"
          :to="item.to"
          :aria-current="activeKey === item.key ? 'page' : undefined"
          class="flex flex-1 flex-col items-center justify-center gap-1 text-[11px] text-muted-foreground aria-[current=page]:font-semibold aria-[current=page]:text-foreground"
        >
          <component :is="item.icon" class="size-5" aria-hidden="true" />
          <span>{{ item.label }}</span>
        </RouterLink>

        <span
          v-else
          class="flex flex-1 cursor-not-allowed flex-col items-center justify-center gap-1 text-[11px] text-muted-foreground/50"
          aria-disabled="true"
          :aria-label="`${item.label}（即将上线）`"
        >
          <component :is="item.icon" class="size-5" aria-hidden="true" />
          <span>{{ item.label }}</span>
        </span>
      </template>
    </nav>
  </div>
</template>
