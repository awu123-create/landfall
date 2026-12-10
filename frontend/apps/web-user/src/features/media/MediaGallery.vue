<script setup lang="ts">
import { ChevronLeft, ChevronRight } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import type { PlayableMedia } from "./models";
import { mediaStreamUrl } from "./urls";
import VideoPlayer from "./VideoPlayer.vue";

const props = defineProps<{
  media: PlayableMedia[];
  title: string;
}>();

const activeIndex = ref(0);
const isVideo = computed(() => props.media.some((item) => item.mediaType === "VIDEO"));
const hasManyImages = computed(() => !isVideo.value && props.media.length > 1);

watch(
  () => props.media,
  () => {
    activeIndex.value = 0;
  },
);

function move(delta: number): void {
  if (props.media.length === 0) return;
  activeIndex.value = (activeIndex.value + delta + props.media.length) % props.media.length;
}

function imageUrl(index: number): string {
  const item = props.media[index];
  // 展示用原图（瀑布流卡片才用缩略图），保证详情页清晰度
  return item ? mediaStreamUrl(item.assetId, "raw") : "";
}
</script>

<template>
  <div v-if="media.length > 0" class="relative bg-muted" data-testid="media-gallery">
    <VideoPlayer v-if="isVideo && media[0]" :media="media[0]" />

    <template v-else>
      <img
        :src="imageUrl(activeIndex)"
        :alt="`${title} 的第 ${activeIndex + 1} 张图`"
        class="max-h-[640px] w-full object-contain"
      />

      <template v-if="hasManyImages">
        <button
          type="button"
          class="absolute left-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-foreground/60 text-background focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          aria-label="上一张"
          @click="move(-1)"
        >
          <ChevronLeft class="size-5" aria-hidden="true" />
        </button>
        <button
          type="button"
          class="absolute right-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-foreground/60 text-background focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          aria-label="下一张"
          @click="move(1)"
        >
          <ChevronRight class="size-5" aria-hidden="true" />
        </button>
        <span
          class="absolute bottom-2 right-2 rounded-full bg-foreground/60 px-2 py-0.5 text-[11px] text-background"
        >
          {{ activeIndex + 1 }} / {{ media.length }}
        </span>
      </template>
    </template>
  </div>
</template>
