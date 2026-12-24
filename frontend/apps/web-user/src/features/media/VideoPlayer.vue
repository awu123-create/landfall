<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { HlsErrorData, HlsInstance, HlsModule, PlayableMedia } from "./models";

const props = defineProps<{
  media: PlayableMedia;
  hlsLoader?: () => Promise<HlsModule>;
  requestReload?: () => Promise<boolean>;
}>();

const loadHlsFromBundle = async (): Promise<HlsModule> => {
  const module = await import("hls.js");
  return (module.default ?? module) as unknown as HlsModule;
};

const videoElement = ref<HTMLVideoElement | null>(null);
const playerError = ref<string | null>(null);

const isHls = computed(() => props.media.playMode === "HLS" && Boolean(props.media.hlsUrl));
/**
 * 是否交给原生 <video> 播 HLS：只在完全没有 MediaSource 的环境（旧版 iOS Safari）才走原生。
 *
 * <p>Chromium 系（Edge/Chrome）的 canPlayType 可能返回非空，但它们并不会 demux HLS，
 * 交给原生只会得到空画面 + error；因此以 MediaSource 是否存在为准。
 */
const prefersNativeHls = computed(() => {
  if (typeof window === "undefined") return false;
  const mediaSourceCtor = (window as unknown as { MediaSource?: unknown }).MediaSource;
  return mediaSourceCtor === undefined;
});
const usesNativeSource = computed(() => !isHls.value || prefersNativeHls.value);
const sourceUrl = computed(() => (isHls.value ? (props.media.hlsUrl ?? "") : props.media.rawUrl));
const posterUrl = computed(() => props.media.coverUrl ?? undefined);

let hlsInstance: HlsInstance | null = null;
/** 同一素材是否已经用过自动恢复；只有换素材、实际播放或手动重载才重置。 */
let recoveryUsed = false;
/** 重签前的播放位置：重载会重建播放器，不记录就会从头播。 */
let pendingSeekSeconds: number | null = null;
let lastAssetId = props.media.assetId;
let attachGeneration = 0;
let reloadGeneration = 0;
let unmounted = false;

/** 记录当前位置，供重载后续播。 */
function capturePosition(): void {
  const element = videoElement.value;
  if (element && Number.isFinite(element.currentTime) && element.currentTime > 0) {
    pendingSeekSeconds = element.currentTime;
  }
}

/** 新地址就绪后（native 的 loadedmetadata / hls.js 的 MANIFEST_PARSED）回到原位置。 */
function applyPendingSeek(): void {
  const element = videoElement.value;
  if (!element || pendingSeekSeconds === null) return;
  const target = pendingSeekSeconds;
  pendingSeekSeconds = null;
  try {
    element.currentTime = target;
  } catch {
    // 浏览器拒绝 seek（如时长未知）时放弃续播，不影响正常播放
  }
}

function destroyHls(): void {
  const instance = hlsInstance;
  hlsInstance = null;
  instance?.destroy();
}

async function attachHls(): Promise<void> {
  const generation = ++attachGeneration;
  const assetId = props.media.assetId;
  const url = props.media.hlsUrl ?? "";
  destroyHls();
  playerError.value = null;
  if (unmounted || !isHls.value || prefersNativeHls.value) return;

  const loader = props.hlsLoader ?? loadHlsFromBundle;
  try {
    const Hls = await loader();
    if (unmounted || generation !== attachGeneration || assetId !== props.media.assetId) return;
    if (!Hls.isSupported()) {
      playerError.value = "当前浏览器无法播放该视频，请更换浏览器后重试";
      return;
    }
    const element = videoElement.value;
    if (!element) return;
    const instance = new Hls({ enableWorker: true });
    hlsInstance = instance;
    // hls.js 的致命错误不会冒泡成 <video> 的 error 事件（Chrome/Edge/Firefox 尤其），必须显式订阅
    instance.on?.("hlsError", (_event, data) => {
      if (unmounted || generation !== attachGeneration || hlsInstance !== instance) return;
      handlePlaybackError(data);
    });
    instance.loadSource(url);
    instance.attachMedia(element);
  } catch {
    if (unmounted || generation !== attachGeneration || assetId !== props.media.assetId) return;
    destroyHls();
    playerError.value = "视频加载失败，请稍后重试";
  }
}

function isCurrentReload(generation: number, assetId: string): boolean {
  return !unmounted && generation === reloadGeneration && assetId === props.media.assetId;
}

async function recoverMedia(automatic: boolean): Promise<void> {
  const assetId = props.media.assetId;
  const previousSourceUrl = sourceUrl.value;
  const previousUsesNativeSource = usesNativeSource.value;
  const generation = ++reloadGeneration;
  capturePosition();
  // 先让旧实例及其错误回调失效，再等待父层刷新，旧签名地址不能继续拉流。
  attachGeneration += 1;
  destroyHls();
  recoveryUsed = automatic;
  playerError.value = automatic ? "视频加载失败，正在重新获取播放地址…" : null;

  const requestReload = props.requestReload;
  if (!requestReload) {
    playerError.value = "视频加载失败，请稍后重试";
    return;
  }

  try {
    const refreshed = await requestReload();
    if (!isCurrentReload(generation, assetId)) return;
    if (!refreshed) {
      playerError.value = "视频加载失败，请稍后重试";
      return;
    }

    await nextTick();
    if (!isCurrentReload(generation, assetId)) return;
    if (
      usesNativeSource.value !== previousUsesNativeSource ||
      sourceUrl.value !== previousSourceUrl
    ) {
      // 播放源已变化：watcher 已重挂 hls.js，或原生 src 绑定已触发新请求。
      // 这里不能再写 playerError，否则会抹掉 watcher 刚写入的错误态与重载按钮。
      return;
    }

    playerError.value = null;
    if (usesNativeSource.value) {
      if (typeof videoElement.value?.load === "function") {
        videoElement.value.load();
      }
      return;
    }
    await attachHls();
  } catch {
    if (isCurrentReload(generation, assetId)) {
      playerError.value = "视频加载失败，请稍后重试";
    }
  }
}

function handlePlaybackError(data?: HlsErrorData): void {
  if (data && !data.fatal) return;
  if (recoveryUsed) {
    playerError.value = "视频加载失败，请稍后重试";
    return;
  }
  void recoverMedia(true);
}

function handleReload(): void {
  // 手动重载开启新一轮恢复额度，但仍须等父层成功刷新后才请求媒体。
  void recoverMedia(false);
}

function handlePlaybackStarted(): void {
  recoveryUsed = false;
}

onMounted(() => {
  void attachHls();
});

watch(
  // 用标量键比较：数组 getter 每次求值都是新对象，props.media 一换对象就会误触发重挂；
  // 且 HLS 播放期间 rawUrl 变化与播放无关，不能触发重建。
  () => `${props.media.assetId}\u0000${usesNativeSource.value}\u0000${sourceUrl.value}`,
  () => {
    if (props.media.assetId !== lastAssetId) {
      lastAssetId = props.media.assetId;
      pendingSeekSeconds = null;
      recoveryUsed = false;
      reloadGeneration += 1;
    }
    void attachHls();
  },
);

onBeforeUnmount(() => {
  unmounted = true;
  reloadGeneration += 1;
  attachGeneration += 1;
  destroyHls();
});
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
      @loadedmetadata="applyPendingSeek"
      @loadeddata="handlePlaybackStarted"
      @playing="handlePlaybackStarted"
      @error="handlePlaybackError()"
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
