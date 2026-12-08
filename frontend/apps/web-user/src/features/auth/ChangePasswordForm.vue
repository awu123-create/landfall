<script setup lang="ts">
import {
  Button,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  Label,
} from "@landfall/ui";
import { ref } from "vue";
import { useChangePasswordMutation, useIsChangingPassword } from "./queries";
import {
  type ChangePasswordFieldErrors,
  formatAuthError,
  validateChangePasswordForm,
} from "./validation";

const emit = defineEmits<{
  cancel: [];
}>();

const oldPassword = ref("");
const newPassword = ref("");
const confirmNewPassword = ref("");
const fieldErrors = ref<ChangePasswordFieldErrors>({});
const submitError = ref<string | null>(null);

const changePasswordMutation = useChangePasswordMutation();
const isSubmitting = useIsChangingPassword();

async function handleSubmit(): Promise<void> {
  if (isSubmitting.value) return;

  submitError.value = null;
  const validated = validateChangePasswordForm({
    oldPassword: oldPassword.value,
    newPassword: newPassword.value,
    confirmNewPassword: confirmNewPassword.value,
  });
  if (!validated.ok) {
    fieldErrors.value = validated.errors;
    return;
  }
  fieldErrors.value = {};

  try {
    await changePasswordMutation.mutateAsync(validated.data);
  } catch (error) {
    submitError.value = formatAuthError(error);
  }
}
</script>

<template>
  <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
    <DialogHeader>
      <DialogTitle>修改密码</DialogTitle>
      <DialogDescription>
        修改成功后将退出当前登录状态，需要使用新密码重新登录。
      </DialogDescription>
    </DialogHeader>

    <div class="space-y-1.5">
      <Label for="auth-change-old-password">原密码</Label>
      <Input
        id="auth-change-old-password"
        v-model="oldPassword"
        type="password"
        autocomplete="current-password"
        placeholder="请输入原密码"
        :aria-invalid="Boolean(fieldErrors.oldPassword)"
      />
      <p v-if="fieldErrors.oldPassword" class="text-xs text-destructive">
        {{ fieldErrors.oldPassword }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-change-new-password">新密码</Label>
      <Input
        id="auth-change-new-password"
        v-model="newPassword"
        type="password"
        autocomplete="new-password"
        placeholder="8~64 位新密码"
        :aria-invalid="Boolean(fieldErrors.newPassword)"
      />
      <p v-if="fieldErrors.newPassword" class="text-xs text-destructive">
        {{ fieldErrors.newPassword }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-change-confirm-password">确认新密码</Label>
      <Input
        id="auth-change-confirm-password"
        v-model="confirmNewPassword"
        type="password"
        autocomplete="new-password"
        placeholder="请再次输入新密码"
        :aria-invalid="Boolean(fieldErrors.confirmNewPassword)"
      />
      <p v-if="fieldErrors.confirmNewPassword" class="text-xs text-destructive">
        {{ fieldErrors.confirmNewPassword }}
      </p>
    </div>

    <p v-if="submitError" role="alert" class="text-sm text-destructive">
      {{ submitError }}
    </p>

    <DialogFooter>
      <Button type="button" variant="outline" :disabled="isSubmitting" @click="emit('cancel')">
        取消
      </Button>
      <Button type="submit" :disabled="isSubmitting">
        {{ isSubmitting ? "修改中..." : "确认修改" }}
      </Button>
    </DialogFooter>
  </form>
</template>
