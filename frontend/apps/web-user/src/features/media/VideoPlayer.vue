<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { HlsInstance, HlsModule, PlayableMedia } from "./models";

const props = defineProps<{
  media: PlayableMedia;
  hlsLoader?: () => Promise<HlsModule>;
}>();

const emit = defineEmits<{ reload: [] }>();

const loadHlsFromBundle = async (): Promise<HlsModule> => {
  const module = await import("hls.js");
  return (module.default ?? module) as unknown as HlsModule;
};

const videoElement = ref<HTMLVideoElement | null>(null);
const playerError = ref<string | null>(null);

const isHls = computed(() => props.media.playMode === "HLS" && Boolean(props.media.hlsUrl));
const canPlayNativeHls = computed(() => {
  if (typeof document === "undefined") return false;
  return document.createElement("video").canPlayType("application/vnd.apple.mpegurl") !== "";
});
const usesNativeSource = computed(() => !isHls.value || canPlayNativeHls.value);
const sourceUrl = computed(() => (isHls.value ? (props.media.hlsUrl ?? "") : props.media.rawUrl));
const posterUrl = computed(() => props.media.coverUrl ?? undefined);

let hlsInstance: HlsInstance | null = null;

function destroyHls(): void {
  hlsInstance?.destroy();
  hlsInstance = null;
}

async function attachHls(): Promise<void> {
  destroyHls();
  playerError.value = null;
  if (!isHls.value || canPlayNativeHls.value) return;

  const loader = props.hlsLoader ?? loadHlsFromBundle;
  try {
    const Hls = await loader();
    if (!Hls.isSupported()) {
      playerError.value = "当前浏览器无法播放该视频，请更换浏览器后重试";
      return;
    }
    const element = videoElement.value;
    if (!element) return;
    const instance = new Hls({ enableWorker: true });
    instance.loadSource(props.media.hlsUrl ?? "");
    instance.attachMedia(element);
    hlsInstance = instance;
  } catch {
    playerError.value = "视频加载失败，请稍后重试";
  }
}

function handleReload(): void {
  playerError.value = null;
  emit("reload");
  if (usesNativeSource.value) {
    if (typeof videoElement.value?.load === "function") {
      videoElement.value.load();
    }
    return;
  }
  void attachHls();
}

onMounted(() => {
  void attachHls();
});

watch(
  () => [props.media.assetId, props.media.playMode, props.media.hlsUrl, props.media.rawUrl],
  () => {
    void attachHls();
  },
);

onBeforeUnmount(destroyHls);
</script>

<template>
  <div class="relative bg-black" data-testid="video-player">
    <video
      v-show="!playerError"
      ref="videoElement"
      :src="usesNativeSource ? sourceUrl : undefined"
      :poster="posterUrl"
      class="max-h-[640px] w-full"
      controls
      playsinline
      preload="metadata"
      aria-label="视频播放器"
      @error="playerError = '视频加载失败，请稍后重试'"
    />
    <div
      v-if="playerError"
      class="flex aspect-video w-full flex-col items-center justify-center gap-3 px-6 text-center text-xs leading-6 text-white/70"
      role="alert"
    >
      <p>{{ playerError }}</p>
      <Button type="button" variant="outline" size="sm" @click="handleReload">
        重新加载媒体
      </Button>
    </div>
  </div>
</template>
