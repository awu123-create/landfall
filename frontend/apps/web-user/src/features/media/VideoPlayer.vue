<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { HlsErrorData, HlsInstance, HlsModule, PlayableMedia } from "./models";

const props = defineProps<{
  media: PlayableMedia;
  hlsLoader?: () => Promise<HlsModule>;
  /** 向上层索取新签名地址；返回是否成功取得有效详情。缺省时不做自动恢复。 */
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
/**
 * 连续致命错误次数与「已请求重签」标记：只在 <video> 真正进入可播状态（playing / loadeddata）后清零。
 * 持久 404 时签名 URL 即使变化也不清零，确保最多自动重签一次后停在错误态，不出现无限重拉风暴。
 */
let fatalErrorCount = 0;
let recoveryRequested = false;
/** 重签前的播放位置：重载会重建播放器，不记录就会从头播。 */
let pendingSeekSeconds: number | null = null;
let lastAssetId = props.media.assetId;
/** 异步加载 hls.js 的挂载代际：await 期间卸载或重新挂载时，过期实例直接丢弃。 */
let attachGeneration = 0;
/** 恢复流程代际：等待父层刷新期间又发生换源或卸载时，过期恢复直接作废。 */
let reloadGeneration = 0;
let isUnmounted = false;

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

/** 视频真正进入可播状态后才清零失败计数：持久 404 下 loadeddata / playing 不会触发，自动重签不连环。 */
function markPlayable(): void {
  fatalErrorCount = 0;
  recoveryRequested = false;
}

function destroyHls(): void {
  hlsInstance?.destroy();
  hlsInstance = null;
}

function isCurrentReload(generation: number, assetId: string): boolean {
  return !isUnmounted && generation === reloadGeneration && assetId === props.media.assetId;
}

/**
 * 向上层请求新签名地址（自动重签与手动重试共用），并记录续播位置。
 *
 * <p>必须等父层刷新成功后才允许重新拉流：刷新失败停在错误态并保留重载按钮；
 * 刷新成功但播放源未变（同一秒内签出的地址相同）时 watcher 不会触发，这里显式重挂。
 */
async function requestRenewedSource(): Promise<void> {
  capturePosition();
  recoveryRequested = true;
  playerError.value = "视频加载失败，正在重新获取播放地址…";

  const assetId = props.media.assetId;
  const previousSourceUrl = sourceUrl.value;
  const previousUsesNativeSource = usesNativeSource.value;
  const generation = ++reloadGeneration;
  // 等待父层刷新期间，旧实例及其错误回调必须失效：不能用已过期的签名继续拉流。
  attachGeneration += 1;
  destroyHls();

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

async function attachHls(): Promise<void> {
  destroyHls();
  playerError.value = null;
  if (!isHls.value || prefersNativeHls.value) return;

  const generation = ++attachGeneration;
  const loader = props.hlsLoader ?? loadHlsFromBundle;
  try {
    const Hls = await loader();
    // await 期间可能已卸载或重新挂载：丢弃过期结果，避免旧实例吸附到新播放器上
    if (isUnmounted || generation !== attachGeneration) return;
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
    instance.on?.("hlsError", (_event, data) => {
      if (isUnmounted || generation !== attachGeneration) return;
      handleHlsError(data);
    });
    hlsInstance = instance;
  } catch {
    if (isUnmounted || generation !== attachGeneration) return;
    playerError.value = "视频加载失败，请稍后重试";
  }
}

function handleHlsError(data: HlsErrorData): void {
  if (!data?.fatal) return;
  fatalErrorCount += 1;
  if (fatalErrorCount === 1 && !recoveryRequested) {
    // 首次致命错误多为播放列表/切片签名过期（TTL 10 / 15 分钟）：先请上层重取详情换新签名
    console.warn("[hls] fatal", data.type, data.details);
    void requestRenewedSource();
    return;
  }
  playerError.value = "视频加载失败，请稍后重试";
}

/** 原生 <video> 的错误分支：Safari 原生 HLS 首次过期同样自动重签一次；RANGE 仍只提示。 */
function handleNativeError(): void {
  if (isHls.value && prefersNativeHls.value) {
    fatalErrorCount += 1;
    if (fatalErrorCount === 1 && !recoveryRequested) {
      void requestRenewedSource();
      return;
    }
  }
  playerError.value = "视频加载失败，请稍后重试";
}

function handleReload(): void {
  // 手动重试也先向上层索取新签名 URL，等新地址到达后再重挂，绝不拿已过期的旧链接触发加载
  void requestRenewedSource();
}

onMounted(() => {
  isUnmounted = false;
  void attachHls();
});

watch(
  // 用标量键比较：数组 getter 每次求值都是新对象，props.media 一换对象就会误触发重挂；
  // 且 HLS 播放期间 rawUrl 变化与播放无关，不能触发重建。
  () => `${props.media.assetId}\u0000${usesNativeSource.value}\u0000${sourceUrl.value}`,
  () => {
    if (props.media.assetId !== lastAssetId) {
      // 换到另一条视频：丢弃续播位置并重置失败计数；同一素材换新签名必须保留计数与续播位置
      lastAssetId = props.media.assetId;
      pendingSeekSeconds = null;
      fatalErrorCount = 0;
      recoveryRequested = false;
    }
    playerError.value = null;
    void attachHls();
  },
);

onBeforeUnmount(() => {
  isUnmounted = true;
  attachGeneration += 1;
  reloadGeneration += 1;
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
      @playing="markPlayable"
      @loadeddata="markPlayable"
      @loadedmetadata="applyPendingSeek"
      @error="handleNativeError"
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
