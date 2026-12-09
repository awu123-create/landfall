<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  Label,
  Textarea,
} from "@landfall/ui";
import { ref, watch } from "vue";
import { useUpdateProfileMutation } from "./queries";

const props = defineProps<{ open: boolean; nickname: string; bio: string }>();
const emit = defineEmits<{ "update:open": [value: boolean]; saved: [] }>();

const mutation = useUpdateProfileMutation();
const nickname = ref(props.nickname);
const bio = ref(props.bio);
const errorMessage = ref<string | null>(null);

watch(
  () => props.open,
  (open) => {
    if (open) {
      nickname.value = props.nickname;
      bio.value = props.bio;
      errorMessage.value = null;
    }
  },
);

function close(): void {
  emit("update:open", false);
}

async function submit(): Promise<void> {
  errorMessage.value = null;
  try {
    await mutation.mutateAsync({ nickname: nickname.value.trim(), bio: bio.value.trim() });
    emit("saved");
    close();
  } catch (error) {
    if (isApiError(error)) {
      errorMessage.value = error.traceId
        ? `${error.message}（traceId: ${error.traceId}）`
        : error.message;
    } else {
      errorMessage.value = "保存失败，请稍后重试";
    }
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="max-w-md">
      <form class="space-y-4" @submit.prevent="submit">
        <DialogHeader>
          <DialogTitle>编辑个人资料</DialogTitle>
          <DialogDescription>昵称会显示在主页与作品卡片上；简介支持留空。</DialogDescription>
        </DialogHeader>

        <div class="space-y-2">
          <Label for="profile-nickname">昵称</Label>
          <Input id="profile-nickname" v-model="nickname" maxlength="20" required />
        </div>

        <div class="space-y-2">
          <Label for="profile-bio">个人简介</Label>
          <Textarea
            id="profile-bio"
            v-model="bio"
            maxlength="200"
            rows="3"
            placeholder="介绍一下自己"
          />
        </div>

        <p v-if="errorMessage" role="alert" class="text-sm text-destructive">{{ errorMessage }}</p>

        <DialogFooter>
          <Button type="button" variant="outline" @click="close">取消</Button>
          <Button type="submit" :disabled="mutation.isPending.value || !nickname.trim()">
            {{ mutation.isPending.value ? "保存中…" : "保存" }}
          </Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
