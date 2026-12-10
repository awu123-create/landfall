<script setup lang="ts">
import { ArrowLeft, ChevronLeft, ChevronRight, Heart, MessageCircle, Star } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import { RouterLink, useRoute } from "vue-router";
import { useCurrentUserQuery } from "@/features/auth";
import { useOpenAuthorProfile, usePostDetailQuery } from "@/features/feed";
import { FollowButton } from "@/features/social";
import { AppShell } from "@/layouts";

const route = useRoute();
const openAuthorProfile = useOpenAuthorProfile();
const postId = computed(() => String(route.params.postId ?? ""));
const detailQuery = usePostDetailQuery(postId);
const currentUserQuery = useCurrentUserQuery();

const post = computed(() => detailQuery.data.value ?? null);
const isLoading = computed(() => detailQuery.isPending.value);
const isNotFound = computed(() => detailQuery.isSuccess.value && post.value === null);
const initial = computed(() => post.value?.author.nickname.slice(0, 1).toUpperCase() ?? "");

/** 媒体轮播：图文作品按 1~9 图逐张切换；视频作品走播放器分支。 */
const activeIndex = ref(0);
const media = computed(() => post.value?.media ?? []);
const activeMedia = computed(() => media.value[activeIndex.value] ?? null);
const hasManyImages = computed(
  () => media.value.length > 1 && media.value.every((item) => item.mediaType === "IMAGE"),
);

watch(media, () => {
  activeIndex.value = 0;
});

function previousImage(): void {
  if (media.value.length === 0) return;
  activeIndex.value = (activeIndex.value - 1 + media.value.length) % media.value.length;
}

function nextImage(): void {
  if (media.value.length === 0) return;
  activeIndex.value = (activeIndex.value + 1) % media.value.length;
}

const viewerId = computed(() => currentUserQuery.data.value?.userId ?? null);
const isSelf = computed(() => Boolean(post.value && viewerId.value === post.value.author.userId));
const isFollowing = computed(() => post.value?.currentUser?.followingAuthor === true);
const isMutualFollow = computed(() => post.value?.currentUser?.mutualFollow === true);

/** 视频能否直接用原生播放器播放 HLS（Safari 可以，Chrome 需要 hls.js）。 */
const canPlayHls = computed(() => {
  if (typeof document === "undefined") return false;
  const probe = document.createElement("video");
  return Boolean(probe.canPlayType("application/vnd.apple.mpegurl"));
});
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-3xl px-3 py-4 lg:px-6 lg:py-6">
      <RouterLink
        to="/"
        class="mb-4 inline-flex items-center gap-1.5 text-sm text-muted-foreground hover:text-foreground"
      >
        <ArrowLeft class="size-4" aria-hidden="true" />
        返回发现
      </RouterLink>

      <div v-if="isLoading" class="overflow-hidden rounded-card bg-card shadow-card">
        <Skeleton class="h-[420px] w-full rounded-none" />
        <div class="space-y-3 p-6">
          <Skeleton class="h-5 w-2/3" />
          <Skeleton class="h-4 w-full" />
          <Skeleton class="h-4 w-4/5" />
        </div>
      </div>

      <div
        v-else-if="detailQuery.isError.value"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 shadow-card"
        role="alert"
      >
        <p class="text-sm text-muted-foreground">作品加载失败，请检查网络后重试</p>
        <Button type="button" variant="outline" @click="detailQuery.refetch()">重新加载</Button>
      </div>

      <div
        v-else-if="isNotFound"
        class="flex flex-col items-center gap-2 rounded-card bg-card py-16 shadow-card"
        data-testid="post-not-found"
        role="status"
      >
        <p class="text-sm font-medium text-foreground">作品不存在或无权查看</p>
        <p class="text-xs text-muted-foreground">它可能已被删除，或作者设置了不可见</p>
      </div>

      <article v-else-if="post" class="overflow-hidden rounded-card bg-card shadow-card">
        <!-- 媒体区：图文逐张轮播；视频走播放器（HLS 在不支持的浏览器上给出提示） -->
        <div v-if="media.length > 0" class="relative bg-muted" data-testid="post-media">
          <template v-if="activeMedia?.mediaType === 'VIDEO'">
            <video
              v-if="activeMedia.playMode === 'RANGE' || canPlayHls"
              class="max-h-[640px] w-full bg-black"
              :src="
                activeMedia.playMode === 'HLS' ? (activeMedia.hlsUrl ?? '') : activeMedia.rawUrl
              "
              :poster="activeMedia.coverUrl ?? undefined"
              controls
              preload="metadata"
            />
            <div
              v-else
              class="flex aspect-video w-full flex-col items-center justify-center gap-2 bg-black text-xs text-white/70"
            >
              <img
                v-if="activeMedia.coverUrl"
                :src="activeMedia.coverUrl"
                :alt="`${post.title} 的封面`"
                class="absolute inset-0 size-full object-cover opacity-60"
              />
              <p class="relative">当前浏览器不支持 HLS 播放，请用 Safari 打开或等待播放器接入</p>
            </div>
          </template>

          <img
            v-else
            :src="activeMedia?.rawUrl ?? ''"
            :alt="`${post.title} 的第 ${activeIndex + 1} 张图`"
            class="max-h-[640px] w-full object-contain"
          />

          <template v-if="hasManyImages">
            <button
              type="button"
              class="absolute left-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-foreground/60 text-background focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              aria-label="上一张"
              @click="previousImage"
            >
              <ChevronLeft class="size-5" />
            </button>
            <button
              type="button"
              class="absolute right-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-foreground/60 text-background focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              aria-label="下一张"
              @click="nextImage"
            >
              <ChevronRight class="size-5" />
            </button>
            <span
              class="absolute bottom-2 right-2 rounded-full bg-foreground/60 px-2 py-0.5 text-[11px] text-background"
            >
              {{ activeIndex + 1 }} / {{ media.length }}
            </span>
          </template>
        </div>

        <div class="flex flex-col gap-4 p-5 lg:p-6">
          <div class="flex items-center gap-3">
            <button
              type="button"
              class="flex min-w-0 items-center gap-3 rounded-full hover:opacity-80 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              :aria-label="`查看 ${post.author.nickname} 的主页`"
              @click="openAuthorProfile(post.author.userId)"
            >
              <Avatar class="size-9">
                <AvatarImage
                  v-if="post.author.avatarUrl"
                  :src="post.author.avatarUrl"
                  :alt="`${post.author.nickname}的头像`"
                />
                <AvatarFallback>{{ initial }}</AvatarFallback>
              </Avatar>
              <div class="min-w-0 text-left">
                <p class="truncate text-sm font-medium text-foreground">
                  {{ post.author.nickname }}
                </p>
                <p class="text-xs text-muted-foreground">{{ post.createdAt.slice(0, 10) }}</p>
              </div>
            </button>

            <!-- 未登录时仍显示按钮：点击会由包 5 的组件拉起登录流程 -->
            <div class="ml-auto">
              <FollowButton
                :user-id="post.author.userId"
                :is-following="isFollowing"
                :is-mutual-follow="isMutualFollow"
                :is-self="isSelf"
              />
            </div>
          </div>

          <h1 class="text-xl font-semibold leading-relaxed text-foreground">{{ post.title }}</h1>
          <p v-if="post.content" class="whitespace-pre-line text-sm leading-7 text-foreground/90">
            {{ post.content }}
          </p>

          <div v-if="post.tags?.length" class="flex flex-wrap gap-2">
            <span
              v-for="tag in post.tags"
              :key="tag.tagId"
              class="rounded-full bg-brand-soft px-2.5 py-1 text-xs text-brand"
            >
              #{{ tag.name }}
            </span>
          </div>

          <div
            class="flex flex-wrap items-center gap-x-5 gap-y-2 border-y border-border py-3 text-xs text-muted-foreground"
          >
            <span class="inline-flex items-center gap-1.5">
              <Heart class="size-3.5" aria-hidden="true" />{{ post.stats.likeCount }}
            </span>
            <span class="inline-flex items-center gap-1.5">
              <Star class="size-3.5" aria-hidden="true" />{{ post.stats.collectCount }}
            </span>
            <span class="inline-flex items-center gap-1.5">
              <MessageCircle class="size-3.5" aria-hidden="true" />{{ post.stats.commentCount }}
            </span>
            <span class="ml-auto">
              <span class="text-amber-500" aria-hidden="true">★★★★★</span>
              {{ post.rating.avg.toFixed(1) }} 分（{{ post.rating.count }} 人评）
            </span>
          </div>

          <!-- 包 4 的互动操作栏挂载点；点赞/收藏/评分合入后替换 -->
          <div class="flex flex-wrap gap-2" data-testid="interaction-mount">
            <Button type="button" variant="outline" size="sm" disabled title="点赞待接入（包 4）">
              <Heart class="size-4" aria-hidden="true" />点赞
            </Button>
            <Button type="button" variant="outline" size="sm" disabled title="收藏待接入（包 4）">
              <Star class="size-4" aria-hidden="true" />收藏
            </Button>
            <Button type="button" variant="outline" size="sm" disabled title="评论待接入（包 4）">
              <MessageCircle class="size-4" aria-hidden="true" />评论
            </Button>
          </div>
        </div>
      </article>
    </div>
  </AppShell>
</template>
