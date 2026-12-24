<script setup lang="ts">
import { ChevronLeft, ChevronRight } from "@lucide/vue";
import { Button } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import type { PlayableMedia } from "./models";
import VideoPlayer from "./VideoPlayer.vue";

const props = defineProps<{
  media: PlayableMedia[];
  title: string;
  /** 向上层索取新签名地址；返回是否成功取得有效详情。 */
  requestReload?: () => Promise<boolean>;
}>();

const activeIndex = ref(0);
const failedAssetId = ref<string | null>(null);
const isVideo = computed(() => props.media.some((item) => item.mediaType === "VIDEO"));
const hasManyImages = computed(() => !isVideo.value && props.media.length > 1);
const activeMedia = computed(() => props.media[activeIndex.value]);
const hasActiveImageError = computed(
  () => Boolean(activeMedia.value) && failedAssetId.value === activeMedia.value?.assetId,
);

watch(
  () => props.media.map((item) => item.assetId).join(","),
  () => {
    activeIndex.value = 0;
    failedAssetId.value = null;
  },
);

function move(delta: number): void {
  if (props.media.length === 0) return;
  activeIndex.value = (activeIndex.value + delta + props.media.length) % props.media.length;
  failedAssetId.value = null;
}

function markActiveImageFailed(): void {
  failedAssetId.value = activeMedia.value?.assetId ?? null;
}

async function reloadActiveMedia(): Promise<void> {
  try {
    // 刷新失败时保留当前错误态，避免重新请求已过期的图片地址。
    if (await props.requestReload?.()) {
      failedAssetId.value = null;
    }
  } catch {
    // 刷新抛错同样保留错误态。
  }
}
</script>

<template>
  <div v-if="media.length > 0" class="relative bg-muted" data-testid="media-gallery">
    <VideoPlayer v-if="isVideo && media[0]" :media="media[0]" :request-reload="requestReload" />

    <template v-else>
      <img
        v-if="activeMedia && !hasActiveImageError"
        :src="activeMedia.rawUrl"
        :alt="`${title} 的第 ${activeIndex + 1} 张图`"
        class="max-h-[640px] w-full object-contain"
        @error="markActiveImageFailed"
      />
      <div
        v-else-if="hasActiveImageError"
        class="flex min-h-48 flex-col items-center justify-center gap-3 px-6 py-10 text-center"
        role="alert"
      >
        <p class="text-sm text-muted-foreground">媒体加载失败，预签名地址可能已过期</p>
        <Button type="button" variant="outline" @click="reloadActiveMedia">重新加载媒体</Button>
      </div>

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
