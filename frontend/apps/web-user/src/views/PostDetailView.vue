<script setup lang="ts">
import { ArrowLeft } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed, ref } from "vue";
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
const commentSectionRef = ref<HTMLElement | null>(null);

function focusCommentComposer(): void {
  const section = commentSectionRef.value;
  if (!section) return;
  section.scrollIntoView({ behavior: "smooth", block: "start" });
  section.querySelector<HTMLTextAreaElement>('textarea[aria-label="评论内容"]')?.focus();
}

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
    <div class="mx-auto max-w-[680px] bg-background lg:my-6 lg:border-x lg:border-border">
      <div class="flex items-center gap-4 border-b border-border px-4 py-3">
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-full px-2 py-1 text-sm font-medium text-muted-foreground transition-colors hover:bg-muted hover:text-foreground"
          @click="goBack"
        >
          <ArrowLeft class="size-4" aria-hidden="true" />
          返回
        </button>
        <span class="text-base font-semibold text-foreground">作品详情</span>
      </div>

      <div v-if="isLoading" class="p-4">
        <Skeleton class="h-[360px] w-full rounded-xl" />
        <div class="mt-4 space-y-3">
          <Skeleton class="h-5 w-2/3" />
          <Skeleton class="h-4 w-full" />
          <Skeleton class="h-4 w-4/5" />
        </div>
      </div>

      <div
        v-else-if="detailQuery.isError.value"
        class="flex flex-col items-center gap-3 py-16"
        role="alert"
      >
        <p class="text-sm text-muted-foreground">作品加载失败，请检查网络后重试</p>
        <Button type="button" variant="outline" @click="detailQuery.refetch()">重新加载</Button>
      </div>

      <div
        v-else-if="isNotFound"
        class="flex flex-col items-center gap-2 py-16"
        data-testid="post-not-found"
        role="status"
      >
        <p class="text-base font-medium text-foreground">作品不存在或无权查看</p>
        <p class="text-sm text-muted-foreground">它可能已被删除，或作者设置了不可见</p>
      </div>

      <article v-else-if="post" class="flex flex-col">
        <div class="flex flex-col gap-3 px-4 pt-4 sm:px-6">
          <div class="flex items-center gap-3">
            <button
              type="button"
              class="flex min-w-0 items-center gap-3 rounded-full hover:opacity-80 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
              :aria-label="`查看 ${post.author.nickname} 的主页`"
              @click="openAuthorProfile(post.author.userId)"
            >
              <Avatar class="size-11">
                <AvatarImage
                  v-if="post.author.avatarUrl"
                  :src="post.author.avatarUrl"
                  :alt="`${post.author.nickname}的头像`"
                />
                <AvatarFallback>{{ initial }}</AvatarFallback>
              </Avatar>
              <div class="min-w-0 text-left">
                <p class="truncate text-base font-semibold text-foreground">
                  {{ post.author.nickname }}
                </p>
                <p class="text-xs text-muted-foreground">{{ post.createdAt.slice(0, 10) }}</p>
              </div>
            </button>

            <div class="ml-auto">
              <FollowButton
                :user-id="post.author.userId"
                :is-following="isFollowing"
                :is-mutual-follow="isMutualFollow"
                :is-self="isSelf"
              />
            </div>
          </div>

          <h1 class="text-lg font-semibold leading-7 text-foreground">{{ post.title }}</h1>
          <p v-if="post.content" class="whitespace-pre-line text-base leading-7 text-foreground/90">
            {{ post.content }}
          </p>

          <div v-if="post.tags?.length" class="flex flex-wrap gap-2">
            <RouterLink
              v-for="tag in post.tags"
              :key="tag.tagId"
              :to="{ name: 'search', query: { tagIds: tag.tagId, tagNames: tag.name } }"
              class="rounded-full bg-muted px-2.5 py-1 text-xs font-medium text-foreground hover:bg-muted/70"
              :aria-label="`查看标签 ${tag.name} 的作品`"
            >
              #{{ tag.name }}
            </RouterLink>
          </div>
        </div>

        <div v-if="media.length > 0" class="mt-4 px-4 sm:px-6">
          <MediaGallery :media="media" :title="post.title" :request-reload="requestMediaReload" />
        </div>

        <div
          class="mt-4 flex flex-wrap items-center justify-between gap-x-4 gap-y-2 border-y border-border px-4 py-2 sm:px-6"
          data-testid="interaction-mount"
        >
          <ActionBar
            :post-id="postId"
            :post-like-count="post.stats.likeCount"
            :post-collect-count="post.stats.collectCount"
            :post-comment-count="post.stats.commentCount"
            @comment="focusCommentComposer"
          />
          <RatingBox
            :post-id="postId"
            :post-rating-avg="post.rating.avg"
            :post-rating-count="post.rating.count"
          />
        </div>

        <div class="border-b border-border px-4 py-4 sm:px-6">
          <AiSummaryCard :post-id="postId" />
        </div>

        <div ref="commentSectionRef" class="px-4 py-4 sm:px-6">
          <CommentPanel :post-id="postId" />
        </div>
      </article>
    </div>
  </AppShell>
</template>
