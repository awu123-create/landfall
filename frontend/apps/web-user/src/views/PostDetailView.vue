<script setup lang="ts">
import { ArrowLeft, Heart, MessageCircle, Star } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { AiSummaryCard } from "@/features/ai-assist";
import { useCurrentUserQuery } from "@/features/auth";
import { useOpenAuthorProfile, usePostDetailQuery } from "@/features/feed";
import { ActionBar, CommentPanel, RatingBox } from "@/features/interaction";
import { MediaGallery } from "@/features/media";
import { FollowButton } from "@/features/social";
import { AppShell } from "@/layouts";

const route = useRoute();
const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();
const postId = computed(() => String(route.params.postId ?? ""));
const detailQuery = usePostDetailQuery(postId);
const currentUserQuery = useCurrentUserQuery();

const post = computed(() => detailQuery.data.value ?? null);
const isLoading = computed(() => detailQuery.isPending.value);
const isNotFound = computed(() => detailQuery.isSuccess.value && post.value === null);
const initial = computed(() => post.value?.author.nickname.slice(0, 1).toUpperCase() ?? "");

/** 媒体展示交给 features/media 的 MediaGallery：多图切换与视频播放都在那里实现。 */
const media = computed(() => post.value?.media ?? []);

const viewerId = computed(() => currentUserQuery.data.value?.userId ?? null);
const isSelf = computed(() => Boolean(post.value && viewerId.value === post.value.author.userId));
const isFollowing = computed(() => post.value?.currentUser?.followingAuthor === true);
const isMutualFollow = computed(() => post.value?.currentUser?.mutualFollow === true);

function goBack(): void {
  if (router.options.history.state.back) {
    router.back();
    return;
  }
  void router.push({ name: "discover" });
}

/** 媒体恢复入口：重新拉取详情换新签名地址，并告知调用方是否取得有效详情。 */
async function requestMediaReload(): Promise<boolean> {
  try {
    const result = await detailQuery.refetch();
    return result.isSuccess && Boolean(result.data);
  } catch {
    return false;
  }
}
</script>

<template>
  <AppShell>
    <div
      class="mx-auto px-3 py-4 lg:px-6 lg:py-6"
      :class="media.length > 0 ? 'max-w-3xl lg:max-w-6xl' : 'max-w-3xl'"
    >
      <button
        type="button"
        class="mb-4 inline-flex items-center gap-1.5 text-sm text-muted-foreground hover:text-foreground"
        @click="goBack"
      >
        <ArrowLeft class="size-4" aria-hidden="true" />
        返回
      </button>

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

      <article
        v-else-if="post"
        class="overflow-clip rounded-card bg-card shadow-card"
        :class="media.length > 0 ? 'lg:grid lg:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]' : ''"
      >
        <div v-if="media.length > 0" class="bg-muted lg:flex lg:items-center">
          <MediaGallery
            :media="media"
            :title="post.title"
            :request-reload="requestMediaReload"
            class="w-full lg:sticky lg:top-6 lg:[&_img]:max-h-[calc(100vh-4rem)] lg:[&_video]:max-h-[calc(100vh-4rem)]"
          />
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
            <RouterLink
              v-for="tag in post.tags"
              :key="tag.tagId"
              :to="{ name: 'search', query: { tagIds: tag.tagId, tagNames: tag.name } }"
              class="rounded-full bg-brand-soft px-2.5 py-1 text-xs text-brand hover:underline"
              :aria-label="`查看标签 ${tag.name} 的作品`"
            >
              #{{ tag.name }}
            </RouterLink>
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

          <AiSummaryCard :post-id="postId" />

          <!-- 包 4 的互动区：点赞/收藏（#18）、五星评分（#20）、两级评论（#19） -->
          <div class="flex flex-col gap-4" data-testid="interaction-mount">
            <div class="flex flex-wrap items-center gap-2">
              <ActionBar
                :post-id="postId"
                :post-like-count="post.stats.likeCount"
                :post-collect-count="post.stats.collectCount"
              />
              <RatingBox
                :post-id="postId"
                :post-rating-avg="post.rating.avg"
                :post-rating-count="post.rating.count"
              />
            </div>
            <CommentPanel :post-id="postId" />
          </div>
        </div>
      </article>
    </div>
  </AppShell>
</template>
