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
/** 同一地址的致命错误次数与「已自动请求重签」标记：签名过期只自动兜底一次，避免无限重试。 */
let fatalErrorCount = 0;
let recoveryRequested = false;
/** 重签前的播放位置：重载会重建播放器，不记录就会从头播。 */
let pendingSeekSeconds: number | null = null;
let lastAssetId = props.media.assetId;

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
  hlsInstance?.destroy();
  hlsInstance = null;
}

async function attachHls(): Promise<void> {
  destroyHls();
  playerError.value = null;
  if (!isHls.value || prefersNativeHls.value) return;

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
    // 首次致命错误多为播放列表/切片签名过期（TTL 10 / 15 分钟）：先请上层重取详情换新签名
    recoveryRequested = true;
    console.warn("[hls] fatal", data.type, data.details);
    capturePosition();
    playerError.value = "视频加载失败，正在重新获取播放地址…";
    emit("reload");
    return;
  }
  playerError.value = "视频加载失败，请稍后重试";
}

function handleReload(): void {
  playerError.value = null;
  capturePosition();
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
    if (props.media.assetId !== lastAssetId) {
      // 只有换到另一条视频才丢弃续播位置；同一素材换新签名必须保留
      lastAssetId = props.media.assetId;
      pendingSeekSeconds = null;
    }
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
      @loadedmetadata="applyPendingSeek"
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
