<script setup lang="ts">
import { ArrowLeft, Heart, MessageCircle, Star } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { RouterLink, useRoute } from "vue-router";
import { useCurrentUserQuery } from "@/features/auth";
import { usePostDetailQuery, useOpenAuthorProfile } from "@/features/feed";
import { FollowButton } from "@/features/social";
import { AppShell } from "@/layouts";

const route = useRoute();
const openAuthorProfile = useOpenAuthorProfile();
const postId = computed(() => String(route.params.postId ?? ""));
const detailQuery = usePostDetailQuery(postId);
const currentUserQuery = useCurrentUserQuery();
const currentUserId = computed(() => currentUserQuery.data.value?.userId ?? null);

const post = computed(() => detailQuery.data.value ?? null);
const isLoading = computed(() => detailQuery.isPending.value);
const isNotFound = computed(() => detailQuery.isSuccess.value && post.value === null);
const initial = computed(() => post.value?.author.nickname.slice(0, 1).toUpperCase() ?? "");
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
        <!-- 媒体区：图片直接展示；视频在 HLS/Range 播放器接入前先用封面 + 播放标记占位 -->
        <div v-if="post.media.length > 0" class="relative bg-muted" data-testid="post-media">
          <img
            :src="post.media[0]?.coverUrl ?? post.media[0]?.rawUrl ?? ''"
            :alt="`${post.title} 的封面`"
            class="max-h-[640px] w-full object-cover"
          />
          <span
            v-if="post.media[0]?.mediaType === 'VIDEO'"
            class="absolute inset-0 grid place-items-center bg-foreground/20"
            aria-hidden="true"
          >
            <span
              class="grid size-14 place-items-center rounded-full bg-foreground/70 text-background"
            >
              ▶
            </span>
          </span>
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
            <FollowButton
              class="ml-auto"
              :user-id="post.author.userId"
              :is-following="post.currentUser?.followingAuthor ?? false"
              :is-mutual-follow="post.currentUser?.mutualFollow ?? false"
              :is-self="currentUserId === post.author.userId"
            />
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

          <!-- 包 4 的互动操作栏挂载点；#21 批量互动状态与点赞收藏合入后替换为 <ActionBar /> -->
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
