<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { HlsErrorData, HlsInstance, HlsModule, PlayableMedia } from "./models";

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
/** 同一地址的致命错误次数与「已自动请求重签」标记：签名过期只自动兜底一次，避免无限重试。 */
let fatalErrorCount = 0;
let recoveryRequested = false;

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
    // hls.js 的致命错误不会冒泡成 <video> 的 error 事件（Chrome/Edge/Firefox 尤其），必须显式订阅
    instance.on?.("hlsError", (_event, data) => handleHlsError(data));
    hlsInstance = instance;
  } catch {
    playerError.value = "视频加载失败，请稍后重试";
  }
}

function handleHlsError(data: HlsErrorData): void {
  if (!data?.fatal) return;
  fatalErrorCount += 1;
  if (fatalErrorCount === 1 && !recoveryRequested) {
    // 首次致命错误多为播放列表签名过期（TTL 10 分钟）：先请上层重取详情换新签名
    recoveryRequested = true;
    playerError.value = "视频加载失败，正在重新获取播放地址…";
    emit("reload");
    return;
  }
  playerError.value = "视频加载失败，请稍后重试";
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
    fatalErrorCount = 0;
    recoveryRequested = false;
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
