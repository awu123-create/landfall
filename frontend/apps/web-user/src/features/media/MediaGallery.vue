<script setup lang="ts">
import { ChevronLeft, ChevronRight, LayoutGrid } from "@lucide/vue";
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
const isViewingSingle = ref(false);
const failedAssetIds = ref<string[]>([]);
const isVideo = computed(() => props.media.some((item) => item.mediaType === "VIDEO"));
/** 宫格最多平铺前 4 张，超出部分以 +N 角标提示并可点进宫格浏览查看全部。 */
const gridItems = computed(() => props.media.slice(0, 4));
const remainingCount = computed(() => Math.max(0, props.media.length - 4));
const activeMedia = computed(() => props.media[activeIndex.value]);
const isActiveImageFailed = computed(() =>
  activeMedia.value ? failedAssetIds.value.includes(activeMedia.value.assetId) : false,
);

watch(
  () => props.media.map((item) => item.assetId).join(","),
  () => {
    activeIndex.value = 0;
    isViewingSingle.value = false;
    failedAssetIds.value = [];
  },
);

function move(delta: number): void {
  if (props.media.length === 0) return;
  activeIndex.value = (activeIndex.value + delta + props.media.length) % props.media.length;
}

function openSingle(index: number): void {
  activeIndex.value = index;
  isViewingSingle.value = true;
}

function markImageFailed(assetId: string): void {
  if (!failedAssetIds.value.includes(assetId)) {
    failedAssetIds.value = [...failedAssetIds.value, assetId];
  }
}

function isAssetFailed(assetId: string): boolean {
  return failedAssetIds.value.includes(assetId);
}

async function reloadActiveMedia(): Promise<void> {
  try {
    // 刷新失败时保留当前错误态，避免重新请求已过期的图片地址。
    if (await props.requestReload?.()) {
      failedAssetIds.value = [];
    }
  } catch {
    // 刷新抛错同样保留错误态。
  }
}
</script>

<template>
  <div v-if="media.length > 0" class="relative bg-transparent" data-testid="media-gallery">
    <VideoPlayer v-if="isVideo && media[0]" :media="media[0]" :request-reload="requestReload" />

    <!-- 单图：按自然比例铺满内容宽度 -->
    <template v-else-if="media.length === 1">
      <div
        v-if="activeMedia && !isActiveImageFailed"
        class="overflow-hidden rounded-xl border border-border"
      >
        <img
          :src="activeMedia.rawUrl"
          :alt="`${title} 的第 1 张图`"
          class="block max-h-[75vh] w-full object-contain"
          @error="markImageFailed(activeMedia.assetId)"
        />
      </div>
      <div
        v-else-if="isActiveImageFailed"
        class="flex min-h-48 flex-col items-center justify-center gap-3 px-6 py-10 text-center"
        role="alert"
      >
        <p class="text-sm text-muted-foreground">媒体加载失败，预签名地址可能已过期</p>
        <Button type="button" variant="outline" @click="reloadActiveMedia">重新加载媒体</Button>
      </div>
    </template>

    <!-- 推特式多图宫格：2 图双列等高，3 图左大右二，4 张及以上 2x2 -->
    <div
      v-else-if="!isViewingSingle"
      class="grid overflow-hidden rounded-xl border border-border"
      :class="
        media.length === 2
          ? 'h-52 grid-cols-2 gap-1 sm:h-64'
          : 'h-64 grid-cols-2 grid-rows-2 gap-1 sm:h-80'
      "
    >
      <button
        v-for="(item, index) in gridItems"
        :key="item.assetId"
        type="button"
        class="relative block w-full overflow-hidden bg-muted focus-visible:outline-2 focus-visible:outline-ring"
        :class="media.length >= 3 && index === 0 ? 'row-span-2 h-full' : 'h-full'"
        :aria-label="`查看第 ${index + 1} 张图`"
        @click="openSingle(index)"
      >
        <img
          v-if="!isAssetFailed(item.assetId)"
          :src="item.rawUrl"
          :alt="`${title} 的第 ${index + 1} 张图`"
          class="size-full object-cover"
          loading="lazy"
          decoding="async"
          @error="markImageFailed(item.assetId)"
        />
        <span v-else class="grid size-full place-items-center text-xs text-muted-foreground">
          加载失败
        </span>
        <span
          v-if="index === 3 && remainingCount > 0"
          class="absolute inset-0 grid place-items-center bg-black/45 text-2xl font-semibold text-white"
        >
          +{{ remainingCount }}
        </span>
      </button>
    </div>

    <!-- 宫格点选后的单图浏览：保留上一张/下一张与签名刷新回调 -->
    <template v-else>
      <div class="relative overflow-hidden rounded-xl border border-border">
        <img
          v-if="activeMedia && !isActiveImageFailed"
          :src="activeMedia.rawUrl"
          :alt="`${title} 的第 ${activeIndex + 1} 张图`"
          class="block max-h-[75vh] w-full object-contain"
          @error="markImageFailed(activeMedia.assetId)"
        />
        <div
          v-else-if="isActiveImageFailed"
          class="flex min-h-48 flex-col items-center justify-center gap-3 px-6 py-10 text-center"
          role="alert"
        >
          <p class="text-sm text-muted-foreground">媒体加载失败，预签名地址可能已过期</p>
          <Button type="button" variant="outline" @click="reloadActiveMedia">重新加载媒体</Button>
        </div>

        <button
          type="button"
          class="absolute left-2 top-2 inline-flex items-center gap-1 rounded-full bg-black/55 px-2.5 py-1 text-xs font-medium text-white hover:bg-black/70 focus-visible:outline-2 focus-visible:outline-white"
          aria-label="返回宫格"
          @click="isViewingSingle = false"
        >
          <LayoutGrid class="size-3.5" aria-hidden="true" />
          宫格
        </button>

        <button
          type="button"
          class="absolute left-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-black/55 text-white hover:bg-black/70 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
          aria-label="上一张"
          @click="move(-1)"
        >
          <ChevronLeft class="size-5" aria-hidden="true" />
        </button>
        <button
          type="button"
          class="absolute right-2 top-1/2 grid size-9 -translate-y-1/2 place-items-center rounded-full bg-black/55 text-white hover:bg-black/70 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
          aria-label="下一张"
          @click="move(1)"
        >
          <ChevronRight class="size-5" aria-hidden="true" />
        </button>
        <span
          class="absolute bottom-2 right-2 rounded-full bg-black/55 px-2 py-0.5 text-[11px] text-white"
        >
          {{ activeIndex + 1 }} / {{ media.length }}
        </span>
      </div>
    </template>
  </div>
</template>
