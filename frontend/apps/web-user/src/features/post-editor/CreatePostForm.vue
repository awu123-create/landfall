<script setup lang="ts">
import { Button, Input, Label, Textarea } from "@landfall/ui";
import type { CreatePostReqVisibility } from "@landfall/shared";
import { computed, ref } from "vue";
import { useCreatePostMutation } from "./use-create-post";

const title = ref("");
const content = ref("");
const visibility = ref<CreatePostReqVisibility>("PUBLIC");
const tagInput = ref("");
const fieldErrors = ref<{ title?: string; content?: string; tags?: string }>({});
const submitError = ref<string | null>(null);
const mutation = useCreatePostMutation();
const isSubmitting = computed(() => mutation.isPending.value);

function parseTags(): string[] {
  return Array.from(
    new Set(
      tagInput.value
        .split(/[,，\s]+/)
        .map((tag) => tag.trim().replace(/^#+/, ""))
        .filter(Boolean),
    ),
  );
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
  if (tagNames.length > 10) fieldErrors.value.tags = "最多 10 个标签";
  else if (tagNames.some((tag) => tag.length > 50)) {
    fieldErrors.value.tags = "单个标签不能超过 50 字";
  }
  if (Object.keys(fieldErrors.value).length > 0) return;

  try {
    await mutation.mutateAsync({
      title: trimmedTitle,
      content: trimmedContent,
      visibility: visibility.value,
      tagNames,
    });
  } catch (error) {
    submitError.value = error instanceof Error ? error.message : "发布失败，请稍后重试";
  }
}
</script>

<template>
  <form
    class="flex flex-col gap-5 rounded-card bg-card p-5 shadow-card lg:p-6"
    @submit.prevent="handleSubmit"
  >
    <div class="flex flex-col gap-1.5">
      <Label for="post-title">标题</Label>
      <Input id="post-title" v-model="title" maxlength="100" placeholder="给作品起个标题" />
      <p v-if="fieldErrors.title" class="text-xs text-destructive">{{ fieldErrors.title }}</p>
    </div>

    <div class="flex flex-col gap-1.5">
      <Label for="post-content">正文</Label>
      <Textarea id="post-content" v-model="content" rows="10" placeholder="写下你想分享的内容" />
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
      <p v-if="fieldErrors.tags" class="text-xs text-destructive">{{ fieldErrors.tags }}</p>
    </div>

    <p v-if="submitError" role="alert" class="text-sm text-destructive">{{ submitError }}</p>

    <div class="flex justify-end">
      <Button type="submit" :disabled="isSubmitting">
        {{ isSubmitting ? "发布中…" : "发布" }}
      </Button>
    </div>
  </form>
</template>
