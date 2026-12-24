<script setup lang="ts">
import type { CreatePostReq, CreatePostReqVisibility } from "@landfall/shared";
import { Button, Input, Label, Textarea } from "@landfall/ui";
import { computed, ref } from "vue";
import { AiPublishHelper, appendSummaryToContent, mergeAdoptedTags } from "@/features/ai-assist";
import { useHotTagsQuery } from "@/features/feed";
import {
  FALLBACK_LIMITS,
  MediaUploader,
  useUploadLimitsQuery,
  type PlayableMedia,
  type UploadedMedia,
} from "@/features/media";
import type { EditorInitialValues } from "./use-edit-draft";
import { useSavePostMutation } from "./use-save-post";

const props = defineProps<{
  mode: "create" | "edit";
  initial?: EditorInitialValues;
}>();

const title = ref(props.initial?.title ?? "");
const content = ref(props.initial?.content ?? "");
const visibility = ref<CreatePostReqVisibility>(props.initial?.visibility ?? "PUBLIC");
const tagInput = ref((props.initial?.tagNames ?? []).join(", "));
const assets = ref<UploadedMedia[]>(toUploaded(props.initial?.media ?? []));
const isUploading = ref(false);
const fieldErrors = ref<{ title?: string; content?: string; tags?: string; media?: string }>({});
const submitError = ref<string | null>(null);

const limitsQuery = useUploadLimitsQuery();
const limits = computed(() => limitsQuery.data.value ?? FALLBACK_LIMITS);
const mutation = useSavePostMutation();

/** 热门标签快捷点选：与已填标签去重，并受「最多 10 个标签」限制。 */
const hotTagsQuery = useHotTagsQuery(20);
const hotTags = computed(() => hotTagsQuery.data.value ?? []);

/** 热门标签快捷点选：与已填标签去重；超过 10 个交给实时校验报错，不再静默截断。 */
function adoptHotTag(name: string): void {
  tagInput.value = mergeAdoptedTags(parsedTags.value, [name]).join(", ");
}
const isSubmitting = computed(() => mutation.isPending.value || isUploading.value);
const submitLabel = computed(() => {
  if (mutation.isPending.value) return props.mode === "edit" ? "保存中…" : "发布中…";
  return props.mode === "edit" ? "保存修改" : "发布";
});

function toUploaded(media: PlayableMedia[]): UploadedMedia[] {
  return media.map((item) => ({
    assetId: item.assetId,
    mediaType: item.mediaType,
    rawUrl: item.rawUrl,
    thumbUrl: item.mediaType === "IMAGE" ? item.coverUrl : null,
    coverUrl: item.coverUrl,
    playMode: item.playMode,
    width: null,
    height: null,
  }));
}

/**
 * 只按中英文逗号与换行切分，保留标签内部空格（Spring Boot、Vue 3 不被拆开）；
 * 去重大小写不敏感，保留首次出现的写法。
 */
function parseTags(): string[] {
  const seen = new Set<string>();
  const tags: string[] = [];
  for (const raw of tagInput.value.split(/[,，\n]+/)) {
    const tag = raw.trim().replace(/^#+/, "").trim();
    if (!tag) continue;
    const key = tag.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    tags.push(tag);
  }
  return tags;
}

const parsedTags = computed(() => parseTags());

/** 标签实时校验：超过 10 个或单个超 50 字直接报错并禁用提交，不等提交才提示。 */
const tagError = computed(() => {
  const tags = parsedTags.value;
  if (tags.length > 10) return "最多 10 个标签";
  if (tags.some((tag) => tag.length > 50)) return "单个标签不能超过 50 字";
  return null;
});

const tagFieldError = computed(() => fieldErrors.value.tags ?? tagError.value);

function adoptAiTag(tag: string): void {
  tagInput.value = mergeAdoptedTags(parsedTags.value, [tag]).join(", ");
}

function adoptAllAiTags(tags: string[]): void {
  tagInput.value = mergeAdoptedTags(parsedTags.value, tags).join(", ");
}

function adoptAiPolish(polishedContent: string): void {
  content.value = polishedContent;
}

function adoptAiSummary(summary: string): void {
  content.value = appendSummaryToContent(content.value, summary);
}

function validateMedia(): string | null {
  const videos = assets.value.filter((item) => item.mediaType === "VIDEO");
  if (videos.length > 0 && assets.value.length > 1) {
    return "视频作品只能包含 1 个视频，不能与图片混排";
  }
  if (videos.length === 0 && assets.value.length > limits.value.maxImagesPerPost) {
    return `最多上传 ${limits.value.maxImagesPerPost} 张图片`;
  }
  return null;
}

async function handleSubmit(): Promise<void> {
  submitError.value = null;
  fieldErrors.value = {};

  const trimmedTitle = title.value.trim();
  const trimmedContent = content.value.trim();
  const tagNames = parseTags();

  if (!trimmedTitle) fieldErrors.value.title = "标题不能为空";
  else if (trimmedTitle.length > 100) fieldErrors.value.title = "标题不能超过 100 字";
  if (!trimmedContent) fieldErrors.value.content = "正文不能为空";
  if (tagError.value) fieldErrors.value.tags = tagError.value;
  const mediaError = validateMedia();
  if (mediaError) fieldErrors.value.media = mediaError;

  if (Object.keys(fieldErrors.value).length > 0) return;

  const req: CreatePostReq = {
    title: trimmedTitle,
    content: trimmedContent,
    visibility: visibility.value,
    tagNames,
    assetIds: assets.value.map((item) => item.assetId),
  };

  try {
    await mutation.mutateAsync({ postId: props.initial?.postId, req });
  } catch (error) {
    submitError.value = error instanceof Error ? error.message : "提交失败，请稍后重试";
  }
}
</script>

<template>
  <form
    class="flex flex-col gap-5 rounded-card bg-card p-5 shadow-card lg:p-6"
    @submit.prevent="handleSubmit"
  >
    <MediaUploader
      v-model="assets"
      :limits="limits"
      :disabled="isSubmitting"
      @update:busy="isUploading = $event"
    />
    <p v-if="fieldErrors.media" class="text-xs text-destructive">{{ fieldErrors.media }}</p>

    <div class="flex flex-col gap-1.5">
      <Label for="post-title">标题</Label>
      <Input id="post-title" v-model="title" maxlength="100" placeholder="给作品起个标题" />
      <p v-if="fieldErrors.title" class="text-xs text-destructive">{{ fieldErrors.title }}</p>
    </div>

    <div class="flex flex-col gap-1.5">
      <Label for="post-content">正文</Label>
      <Textarea id="post-content" v-model="content" rows="8" placeholder="写下你想分享的内容" />
      <p v-if="fieldErrors.content" class="text-xs text-destructive">{{ fieldErrors.content }}</p>
    </div>

    <div class="flex flex-col gap-1.5">
      <Label for="post-visibility">可见性</Label>
      <select
        id="post-visibility"
        v-model="visibility"
        class="h-9 rounded-md border border-input bg-background px-3 text-sm"
      >
        <option value="PUBLIC">公开</option>
        <option value="FRIENDS">仅互关好友</option>
        <option value="PRIVATE">仅自己</option>
      </select>
    </div>

    <div class="flex flex-col gap-1.5">
      <Label for="post-tags">标签（可选，用逗号分隔）</Label>
      <Input id="post-tags" v-model="tagInput" placeholder="例如：Java, 后端" />
      <div v-if="hotTags.length > 0" class="flex flex-wrap items-center gap-1.5">
        <span class="text-xs text-muted-foreground">热门标签</span>
        <button
          v-for="tag in hotTags"
          :key="tag.tagId"
          type="button"
          class="rounded-full border border-border px-2 py-0.5 text-xs text-muted-foreground transition-colors hover:bg-muted"
          :aria-label="`添加标签 ${tag.name}`"
          @click="adoptHotTag(tag.name)"
        >
          +{{ tag.name }}
        </button>
      </div>
      <p v-if="tagFieldError" class="text-xs text-destructive">{{ tagFieldError }}</p>
    </div>

    <AiPublishHelper
      :title="title"
      :content="content"
      :existing-tags="parsedTags"
      :disabled="isSubmitting"
      @adopt-tag="adoptAiTag"
      @adopt-all-tags="adoptAllAiTags"
      @adopt-polish="adoptAiPolish"
      @adopt-summary="adoptAiSummary"
    />

    <p v-if="submitError" role="alert" class="text-sm text-destructive">{{ submitError }}</p>
    <p v-if="isUploading" class="text-xs text-muted-foreground">素材上传中，完成后即可提交</p>

    <div class="flex justify-end">
      <Button type="submit" :disabled="isSubmitting || Boolean(tagError)">{{ submitLabel }}</Button>
    </div>
  </form>
</template>
