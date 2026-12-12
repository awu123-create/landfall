<script setup lang="ts">
import { ChevronLeft, ChevronRight, Play, Plus, Trash2, X } from "@lucide/vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { MediaUploadTask, UploadedMedia, UploadLimits } from "./models";
import { toUploadedMedia, useUploadMediaMutation } from "./queries";
import { formatBytes, validateFiles } from "./validation";
import { exceedsDurationLimit, formatDuration, probeVideoDuration } from "./video-duration";

const props = defineProps<{
  modelValue: UploadedMedia[];
  limits: UploadLimits;
  disabled?: boolean;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: UploadedMedia[]];
  "update:busy": [busy: boolean];
}>();

const fileInput = ref<HTMLInputElement | null>(null);
const tasks = ref<MediaUploadTask[]>([]);
const errorMessage = ref<string | null>(null);
const uploadMutation = useUploadMediaMutation();

/** 本地副本：并发上传完成时不能依赖 props 的下一帧更新，否则后完成的会覆盖先完成的。 */
const assets = ref<UploadedMedia[]>([...props.modelValue]);
const pendingFiles = new Map<string, File>();
let nextPickOrder = 0;
const taskOrders = new Map<string, number>();
const assetOrders = new Map<string, number>();
const imageFallbackAssetIds = ref<Set<string>>(new Set());

watch(
  () => props.modelValue,
  (value) => {
    assets.value = [...value];
  },
);

const hasVideo = computed(() => assets.value.some((item) => item.mediaType === "VIDEO"));
const isFull = computed(
  () => hasVideo.value || assets.value.length >= props.limits.maxImagesPerPost,
);
const isBusy = computed(() => tasks.value.some((task) => task.status === "UPLOADING"));
const accept = computed(() =>
  [...props.limits.allowedImageTypes, ...props.limits.allowedVideoTypes].join(","),
);

function commit(next: UploadedMedia[]): void {
  assets.value = next;
  emit("update:modelValue", next);
}

function syncBusy(): void {
  emit("update:busy", isBusy.value);
}

function imagePreviewUrl(asset: UploadedMedia): string {
  if (imageFallbackAssetIds.value.has(asset.assetId)) return asset.rawUrl;
  return asset.thumbUrl ?? asset.coverUrl ?? asset.rawUrl;
}

function fallbackToRawImage(assetId: string): void {
  if (imageFallbackAssetIds.value.has(assetId)) return;
  const next = new Set(imageFallbackAssetIds.value);
  next.add(assetId);
  imageFallbackAssetIds.value = next;
}

function openPicker(): void {
  if (props.disabled || isFull.value || isBusy.value) return;
  fileInput.value?.click();
}

async function onFilesPicked(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const picked = Array.from(input.files ?? []);
  input.value = "";
  if (picked.length === 0) return;

  errorMessage.value = validateFiles(
    picked,
    { imageCount: assets.value.length, hasVideo: hasVideo.value },
    props.limits,
  );
  if (errorMessage.value) return;

  const videoFile = picked.find((file) => file.type.startsWith("video/"));
  if (videoFile) {
    const duration = await probeVideoDuration(videoFile);
    if (duration !== null && exceedsDurationLimit(duration, props.limits.maxVideoDurationSeconds)) {
      errorMessage.value = `视频时长 ${formatDuration(duration)}，超过 ${props.limits.maxVideoDurationSeconds} 秒上限`;
      return;
    }
  }

  for (const file of picked) {
    const task: MediaUploadTask = {
      localId: `${Date.now()}-${file.name}-${Math.random().toString(36).slice(2, 8)}`,
      fileName: file.name,
      previewUrl: URL.createObjectURL(file),
      isVideo: file.type.startsWith("video/"),
      status: "UPLOADING",
      progress: 0,
      error: null,
    };
    taskOrders.set(task.localId, ++nextPickOrder);
    tasks.value = [...tasks.value, task];
    pendingFiles.set(task.localId, file);
    void startUpload(task, file);
  }
  syncBusy();
}

async function startUpload(task: MediaUploadTask, file: File): Promise<void> {
  try {
    const resp = await uploadMutation.mutateAsync({
      file,
      onProgress: (percent) => {
        patchTask(task.localId, { progress: percent });
      },
    });
    const uploaded = toUploadedMedia(resp);
    const order = taskOrders.get(task.localId);
    const next = [...assets.value];
    if (order !== undefined) {
      assetOrders.set(uploaded.assetId, order);
      const insertAt = next.findIndex((item) => {
        const existingOrder = assetOrders.get(item.assetId);
        return existingOrder !== undefined && existingOrder > order;
      });
      if (insertAt >= 0) {
        next.splice(insertAt, 0, uploaded);
      } else {
        next.push(uploaded);
      }
    } else {
      next.push(uploaded);
    }
    commit(next);
    discardTask(task);
  } catch (error) {
    patchTask(task.localId, {
      status: "FAILED",
      error: error instanceof Error ? error.message : "上传失败",
    });
  } finally {
    syncBusy();
  }
}

function patchTask(localId: string, patch: Partial<MediaUploadTask>): void {
  tasks.value = tasks.value.map((task) =>
    task.localId === localId ? { ...task, ...patch } : task,
  );
}

function discardTask(task: MediaUploadTask): void {
  URL.revokeObjectURL(task.previewUrl);
  pendingFiles.delete(task.localId);
  taskOrders.delete(task.localId);
  tasks.value = tasks.value.filter((item) => item.localId !== task.localId);
  syncBusy();
}

function retryTask(task: MediaUploadTask): void {
  const file = pendingFiles.get(task.localId);
  if (!file) return;
  patchTask(task.localId, { status: "UPLOADING", progress: 0, error: null });
  syncBusy();
  void startUpload(task, file);
}

function removeAsset(index: number): void {
  commit(assets.value.filter((_, current) => current !== index));
}

// 页面直接关闭时回收未完成任务的本地预览地址，避免 objectURL 泄漏
onBeforeUnmount(() => {
  tasks.value.forEach((task) => URL.revokeObjectURL(task.previewUrl));
});

function moveAsset(index: number, delta: number): void {
  const target = index + delta;
  if (target < 0 || target >= assets.value.length) return;
  const next = [...assets.value];
  const current = next[index];
  const swapped = next[target];
  if (!current || !swapped) return;
  const currentOrder = assetOrders.get(current.assetId);
  const swappedOrder = assetOrders.get(swapped.assetId);
  if (currentOrder !== undefined && swappedOrder !== undefined) {
    assetOrders.set(current.assetId, swappedOrder);
    assetOrders.set(swapped.assetId, currentOrder);
  }
  next[index] = swapped;
  next[target] = current;
  commit(next);
}
</script>

<template>
  <div class="flex flex-col gap-2" data-testid="media-uploader">
    <div class="flex items-baseline justify-between">
      <span class="text-sm font-medium text-foreground">图片 / 视频</span>
      <span class="text-xs text-muted-foreground">
        {{ assets.length }} / {{ limits.maxImagesPerPost }}
      </span>
    </div>

    <ul class="grid grid-cols-3 gap-2">
      <li
        v-for="(asset, index) in assets"
        :key="asset.assetId"
        class="relative aspect-square overflow-hidden rounded-lg bg-muted"
      >
        <img
          v-if="asset.mediaType === 'IMAGE'"
          :src="imagePreviewUrl(asset)"
          :alt="`第 ${index + 1} 张图片`"
          class="size-full object-cover"
          @error="fallbackToRawImage(asset.assetId)"
        />
        <div v-else class="relative grid size-full place-items-center bg-black text-white/80">
          <img
            v-if="asset.coverUrl && !imageFallbackAssetIds.has(asset.assetId)"
            :src="asset.coverUrl"
            :alt="`第 ${index + 1} 个视频封面`"
            class="absolute inset-0 size-full object-cover"
            @error="fallbackToRawImage(asset.assetId)"
          />
          <Play class="relative size-6" aria-hidden="true" />
        </div>

        <span
          class="absolute left-1 top-1 rounded bg-foreground/60 px-1 text-[10px] text-background"
        >
          {{ index + 1 }}
        </span>

        <div
          class="absolute inset-x-0 bottom-0 flex items-center justify-between bg-foreground/50 p-1"
        >
          <div class="flex gap-1">
            <button
              type="button"
              class="grid size-5 place-items-center rounded bg-background/80 text-foreground disabled:opacity-40"
              :aria-label="`第 ${index + 1} 张前移`"
              :disabled="index === 0"
              @click="moveAsset(index, -1)"
            >
              <ChevronLeft class="size-3.5" aria-hidden="true" />
            </button>
            <button
              type="button"
              class="grid size-5 place-items-center rounded bg-background/80 text-foreground disabled:opacity-40"
              :aria-label="`第 ${index + 1} 张后移`"
              :disabled="index === assets.length - 1"
              @click="moveAsset(index, 1)"
            >
              <ChevronRight class="size-3.5" aria-hidden="true" />
            </button>
          </div>
          <button
            type="button"
            class="grid size-5 place-items-center rounded bg-background/80 text-destructive"
            :aria-label="`删除第 ${index + 1} 张`"
            @click="removeAsset(index)"
          >
            <Trash2 class="size-3.5" aria-hidden="true" />
          </button>
        </div>
      </li>

      <li
        v-for="task in tasks"
        :key="task.localId"
        class="relative aspect-square overflow-hidden rounded-lg bg-muted"
      >
        <img
          v-if="!task.isVideo"
          :src="task.previewUrl"
          :alt="task.fileName"
          class="size-full object-cover opacity-50"
        />
        <div
          class="absolute inset-0 grid place-items-center bg-foreground/30 text-[11px] text-background"
        >
          <span v-if="task.status === 'UPLOADING'">{{ task.progress }}%</span>
          <span v-else class="text-destructive">上传失败</span>
        </div>
        <div class="absolute inset-x-0 bottom-0 h-1 bg-background/40">
          <div
            class="h-full bg-brand transition-all"
            :style="{ width: `${task.progress}%` }"
            role="progressbar"
            :aria-valuenow="task.progress"
            aria-valuemin="0"
            aria-valuemax="100"
            :aria-label="`${task.fileName} 上传进度`"
          />
        </div>
        <div
          v-if="task.status === 'FAILED'"
          class="absolute inset-x-0 top-0 flex justify-between p-1"
        >
          <button
            type="button"
            class="rounded bg-background/90 px-1 text-[10px] text-foreground"
            :aria-label="`重试上传 ${task.fileName}`"
            @click="retryTask(task)"
          >
            重试
          </button>
          <button
            type="button"
            class="grid size-5 place-items-center rounded bg-background/90 text-foreground"
            :aria-label="`放弃上传 ${task.fileName}`"
            @click="discardTask(task)"
          >
            <X class="size-3" aria-hidden="true" />
          </button>
        </div>
      </li>

      <li v-if="!isFull && !isBusy" class="aspect-square">
        <button
          type="button"
          class="flex size-full flex-col items-center justify-center gap-1 rounded-lg border border-dashed border-input bg-card text-xs text-muted-foreground transition-colors hover:border-brand hover:text-brand disabled:opacity-50"
          :disabled="disabled"
          aria-label="添加图片或视频"
          @click="openPicker"
        >
          <Plus class="size-5" aria-hidden="true" />
          <span>添加</span>
        </button>
      </li>
    </ul>

    <p v-if="errorMessage" role="alert" class="text-xs text-destructive">{{ errorMessage }}</p>

    <p class="text-[11px] leading-5 text-muted-foreground">
      支持 JPG / PNG（单张 ≤ {{ formatBytes(limits.maxImageBytes) }}，最多
      {{ limits.maxImagesPerPost }} 张）或 MP4（≤ {{ formatBytes(limits.maxVideoBytes) }}、≤
      {{ limits.maxVideoDurationSeconds }} 秒），图文与视频不能混排。
    </p>

    <input
      ref="fileInput"
      class="hidden"
      type="file"
      :accept="accept"
      multiple
      @change="onFilesPicked"
    />
  </div>
</template>
