<script setup lang="ts">
import type { SensitiveWordResp, SensitiveWordRespLevel } from "@landfall/shared";
import { Button, DialogFooter, Input, Label } from "@landfall/ui";
import { reactive, ref } from "vue";
import { describeModerationError, validateWordDraft, type WordDraftInput } from "./word-helpers";

const props = defineProps<{
  initialWord: SensitiveWordResp | null;
  isSubmitting: boolean;
  submitError: unknown;
}>();

const emit = defineEmits<{
  cancel: [];
  submit: [payload: WordDraftInput];
}>();

const form = reactive<WordDraftInput>({
  word: props.initialWord?.word ?? "",
  level: props.initialWord?.level ?? "HIGH",
  category: props.initialWord?.category ?? "GENERAL",
  enabled: props.initialWord?.enabled ?? true,
});

const wordError = ref<string | null>(null);
const categoryError = ref<string | null>(null);

const levelOptions: { value: SensitiveWordRespLevel; label: string }[] = [
  { value: "HIGH", label: "高危拦截 (HIGH)" },
  { value: "NORMAL", label: "一般敏感 (NORMAL)" },
];

function handleSubmit(): void {
  const validation = validateWordDraft(form);
  wordError.value = validation.wordError;
  categoryError.value = validation.categoryError;
  if (!validation.valid) {
    return;
  }
  emit("submit", {
    word: form.word.trim(),
    level: form.level,
    category: form.category.trim() || "GENERAL",
    enabled: form.enabled,
  });
}
</script>

<template>
  <form class="space-y-4" @submit.prevent="handleSubmit">
    <div class="space-y-1.5">
      <Label for="sensitive-word-input">敏感词文本</Label>
      <Input
        id="sensitive-word-input"
        v-model="form.word"
        placeholder="输入敏感词（自动去空格转小写）"
        maxlength="64"
        autocomplete="off"
      />
      <p v-if="wordError" class="text-xs text-destructive">{{ wordError }}</p>
    </div>

    <div class="grid grid-cols-1 gap-4 sm:grid-cols-2">
      <div class="space-y-1.5">
        <Label for="sensitive-word-level">处置级别</Label>
        <select
          id="sensitive-word-level"
          v-model="form.level"
          class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground shadow-xs outline-none focus-visible:border-ring focus-visible:ring-ring/50 focus-visible:ring-[3px]"
        >
          <option v-for="option in levelOptions" :key="option.value" :value="option.value">
            {{ option.label }}
          </option>
        </select>
      </div>

      <div class="space-y-1.5">
        <Label for="sensitive-word-category">词条分类</Label>
        <Input
          id="sensitive-word-category"
          v-model="form.category"
          placeholder="如 ILLEGAL / SPAM / ABUSE"
          maxlength="32"
          autocomplete="off"
        />
        <p v-if="categoryError" class="text-xs text-destructive">{{ categoryError }}</p>
      </div>
    </div>

    <label class="flex items-center gap-2 text-sm text-foreground">
      <input
        v-model="form.enabled"
        type="checkbox"
        class="size-4 rounded border-input accent-primary"
      />
      保存后立即启用并热更新至 DFA 前缀树
    </label>

    <div
      v-if="submitError"
      role="alert"
      class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive"
    >
      {{ describeModerationError(submitError).detail }}
    </div>

    <DialogFooter>
      <Button type="button" variant="outline" :disabled="isSubmitting" @click="emit('cancel')">
        取消
      </Button>
      <Button type="submit" :disabled="isSubmitting">
        {{ isSubmitting ? "保存中..." : initialWord ? "保存修改" : "确认新增" }}
      </Button>
    </DialogFooter>
  </form>
</template>
