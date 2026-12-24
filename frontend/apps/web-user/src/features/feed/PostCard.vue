<script setup lang="ts">
import { Play } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import type { CoverAspect, PostCardItem } from "./models";

const props = defineProps<{ post: PostCardItem }>();
const emit = defineEmits<{ select: [postId: string]; author: [authorId: string] }>();

const ASPECT_RATIO: Record<CoverAspect, string> = {
  "1:1": "1 / 1",
  "3:4": "3 / 4",
  "4:5": "4 / 5",
  "16:9": "16 / 9",
  "9:16": "9 / 16",
};

const isText = computed(() => props.post.contentType === "TEXT");
const hasCover = computed(() => !isText.value && Boolean(props.post.coverUrl));
/** 图文/视频还没有封面时渲染占位块，避免卡片高度塌陷或图片裂开。 */
const isCoverMissing = computed(() => !isText.value && !props.post.coverUrl);
// 后端卡片摘要暂未下发 coverAspect：图片加载后按真实宽高比贴合画框，避免 object-cover 裁掉横图两侧。
const loadedAspectRatio = ref<string | null>(null);
watch(
  () => props.post.coverUrl,
  () => {
    loadedAspectRatio.value = null;
  },
);

const coverStyle = computed(() => ({
  aspectRatio:
    loadedAspectRatio.value ??
    ASPECT_RATIO[props.post.coverAspect ?? (props.post.contentType === "VIDEO" ? "9:16" : "4:5")],
}));

function updateCoverAspect(event: Event): void {
  const img = event.currentTarget as HTMLImageElement;
  if (img.naturalWidth <= 0 || img.naturalHeight <= 0) {
    return;
  }
  const ratio = img.naturalWidth / img.naturalHeight;
  if (ratio < 3 / 4) {
    loadedAspectRatio.value = ASPECT_RATIO["3:4"];
  } else if (ratio > 16 / 9) {
    loadedAspectRatio.value = ASPECT_RATIO["16:9"];
  } else {
    loadedAspectRatio.value = `${img.naturalWidth} / ${img.naturalHeight}`;
  }
}

const initial = computed(() => props.post.author.nickname.slice(0, 1).toUpperCase());

function formatCount(value: number): string {
  if (value < 10000) return String(value);
  return `${(value / 10000).toFixed(1).replace(/\.0$/, "")}万`;
}
</script>

<template>
  <!--
    根节点是 article 而不是 button：卡片里有两个独立可点的目标（进详情 / 进作者主页），
    button 内再嵌可聚焦控件是非法 HTML，读屏也会把两个动作混成一个。
  -->
  <article
    :data-testid="'post-card'"
    class="group flex w-full flex-col overflow-hidden rounded-card bg-card shadow-card transition-[transform,box-shadow] hover:-translate-y-0.5 hover:shadow-card-hover"
  >
    <button
      type="button"
      class="block w-full text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
      :aria-label="`查看${post.contentType === 'VIDEO' ? '视频' : ''}作品：${post.title}`"
      @click="emit('select', post.postId)"
    >
      <div v-if="hasCover" class="relative w-full overflow-hidden bg-muted" :style="coverStyle">
        <img
          :src="post.coverUrl ?? ''"
          :alt="`${post.title} 的封面`"
          class="size-full object-cover"
          loading="lazy"
          decoding="async"
          @load="updateCoverAspect"
        />
        <span
          v-if="post.contentType === 'VIDEO'"
          class="absolute right-2 top-2 grid size-7 place-items-center rounded-full bg-foreground/60 text-background"
          aria-hidden="true"
        >
          <Play class="size-3.5 fill-current" />
        </span>
      </div>

      <div
        v-else-if="isCoverMissing"
        class="grid w-full place-items-center bg-muted text-xs text-muted-foreground"
        :style="coverStyle"
        aria-hidden="true"
      >
        封面生成中
      </div>

      <div class="flex flex-col gap-2 px-3 pt-2.5">
        <p class="line-clamp-2 text-[13px] font-medium leading-snug text-card-foreground">
          {{ post.title }}
        </p>
        <p
          v-if="isText && post.excerpt"
          class="line-clamp-3 text-[13px] leading-relaxed text-muted-foreground"
        >
          {{ post.excerpt }}
        </p>
      </div>
    </button>

    <div class="flex items-center gap-1.5 px-3 pb-3 pt-2 text-[11.5px] text-muted-foreground">
      <button
        type="button"
        class="flex min-w-0 items-center gap-1.5 rounded-full hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
        :aria-label="`查看 ${post.author.nickname} 的主页`"
        @click="emit('author', post.author.userId)"
      >
        <Avatar class="size-[18px] shrink-0">
          <AvatarImage
            v-if="post.author.avatarUrl"
            :src="post.author.avatarUrl"
            :alt="`${post.author.nickname}的头像`"
          />
          <AvatarFallback>{{ initial }}</AvatarFallback>
        </Avatar>
        <span class="truncate">{{ post.author.nickname }}</span>
      </button>
      <span class="ml-auto shrink-0 tabular-nums">
        <span aria-hidden="true">♥ </span>
        <span class="sr-only">点赞数</span>{{ formatCount(post.stats.likeCount) }}
      </span>
    </div>
  </article>
</template>
