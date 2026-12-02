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
import { computed, ref, watch } from "vue";
import type { AuthDialogMode } from "@/stores/auth-session";
import { useLoginMutation, useRegisterMutation } from "./queries";
import {
  formatAuthError,
  type LoginFieldErrors,
  type RegisterFieldErrors,
  validateLoginForm,
  validateRegisterForm,
} from "./validation";

const props = defineProps<{
  mode: AuthDialogMode;
  notice: string | null;
}>();

const emit = defineEmits<{
  "update:mode": [mode: AuthDialogMode];
}>();

const account = ref("");
const loginPassword = ref("");
const username = ref("");
const email = ref("");
const nickname = ref("");
const registerPassword = ref("");
const confirmPassword = ref("");
const loginErrors = ref<LoginFieldErrors>({});
const registerErrors = ref<RegisterFieldErrors>({});
const submitError = ref<string | null>(null);

const loginMutation = useLoginMutation();
const registerMutation = useRegisterMutation();

const isSubmitting = computed(
  () => loginMutation.isPending.value || registerMutation.isPending.value,
);

watch(
  () => props.mode,
  () => {
    loginErrors.value = {};
    registerErrors.value = {};
    submitError.value = null;
  },
);

function switchMode(nextMode: AuthDialogMode): void {
  if (props.mode === nextMode || isSubmitting.value) {
    return;
  }
  emit("update:mode", nextMode);
}

async function handleLoginSubmit(): Promise<void> {
  submitError.value = null;
  const validated = validateLoginForm({
    account: account.value,
    password: loginPassword.value,
  });
  if (!validated.ok) {
    loginErrors.value = validated.errors;
    return;
  }
  loginErrors.value = {};

  try {
    await loginMutation.mutateAsync(validated.data);
  } catch (error) {
    submitError.value = formatAuthError(error);
  }
}

async function handleRegisterSubmit(): Promise<void> {
  submitError.value = null;
  const validated = validateRegisterForm({
    username: username.value,
    email: email.value,
    password: registerPassword.value,
    confirmPassword: confirmPassword.value,
    nickname: nickname.value,
  });
  if (!validated.ok) {
    registerErrors.value = validated.errors;
    return;
  }
  registerErrors.value = {};

  try {
    await registerMutation.mutateAsync(validated.data);
  } catch (error) {
    submitError.value = formatAuthError(error);
  }
}
</script>

<template>
  <DialogHeader>
    <DialogTitle>{{ props.mode === "login" ? "登录见屿" : "注册见屿账号" }}</DialogTitle>
    <DialogDescription>
      {{
        props.mode === "login"
          ? "使用用户名或邮箱登录，继续发布作品与关注创作者。"
          : "创建你的社区账号，注册完成后将自动登录。"
      }}
    </DialogDescription>
  </DialogHeader>

  <div class="grid grid-cols-2 gap-1 rounded-lg bg-muted p-1" role="tablist" aria-label="认证模式">
    <Button
      type="button"
      size="sm"
      role="tab"
      :aria-selected="props.mode === 'login'"
      :variant="props.mode === 'login' ? 'default' : 'ghost'"
      :disabled="isSubmitting"
      @click="switchMode('login')"
    >
      密码登录
    </Button>
    <Button
      type="button"
      size="sm"
      role="tab"
      :aria-selected="props.mode === 'register'"
      :variant="props.mode === 'register' ? 'default' : 'ghost'"
      :disabled="isSubmitting"
      @click="switchMode('register')"
    >
      注册新账号
    </Button>
  </div>

  <p
    v-if="props.notice"
    role="status"
    class="rounded-md border border-border bg-muted/60 px-3 py-2 text-sm text-foreground"
  >
    {{ props.notice }}
  </p>

  <form
    v-if="props.mode === 'login'"
    class="space-y-4"
    novalidate
    @submit.prevent="handleLoginSubmit"
  >
    <div class="space-y-1.5">
      <Label for="auth-login-account">用户名或邮箱</Label>
      <Input
        id="auth-login-account"
        v-model="account"
        type="text"
        autocomplete="username"
        placeholder="请输入用户名或邮箱"
        :aria-invalid="Boolean(loginErrors.account)"
      />
      <p v-if="loginErrors.account" class="text-xs text-destructive">
        {{ loginErrors.account }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-login-password">密码</Label>
      <Input
        id="auth-login-password"
        v-model="loginPassword"
        type="password"
        autocomplete="current-password"
        placeholder="请输入登录密码"
        :aria-invalid="Boolean(loginErrors.password)"
      />
      <p v-if="loginErrors.password" class="text-xs text-destructive">
        {{ loginErrors.password }}
      </p>
    </div>

    <p v-if="submitError" role="alert" class="text-sm text-destructive">
      {{ submitError }}
    </p>

    <DialogFooter>
      <Button type="submit" class="w-full" :disabled="isSubmitting">
        {{ loginMutation.isPending.value ? "登录中..." : "立即登录" }}
      </Button>
    </DialogFooter>
  </form>

  <form v-else class="space-y-3" novalidate @submit.prevent="handleRegisterSubmit">
    <div class="space-y-1.5">
      <Label for="auth-register-username">用户名</Label>
      <Input
        id="auth-register-username"
        v-model="username"
        type="text"
        autocomplete="username"
        placeholder="3~32 位字母、数字或下划线"
        :aria-invalid="Boolean(registerErrors.username)"
      />
      <p v-if="registerErrors.username" class="text-xs text-destructive">
        {{ registerErrors.username }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-register-email">邮箱</Label>
      <Input
        id="auth-register-email"
        v-model="email"
        type="email"
        autocomplete="email"
        placeholder="name@example.com"
        :aria-invalid="Boolean(registerErrors.email)"
      />
      <p v-if="registerErrors.email" class="text-xs text-destructive">
        {{ registerErrors.email }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-register-nickname">昵称（选填）</Label>
      <Input
        id="auth-register-nickname"
        v-model="nickname"
        type="text"
        autocomplete="nickname"
        placeholder="不填则默认使用用户名"
        :aria-invalid="Boolean(registerErrors.nickname)"
      />
      <p v-if="registerErrors.nickname" class="text-xs text-destructive">
        {{ registerErrors.nickname }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-register-password">密码</Label>
      <Input
        id="auth-register-password"
        v-model="registerPassword"
        type="password"
        autocomplete="new-password"
        placeholder="8~64 位登录密码"
        :aria-invalid="Boolean(registerErrors.password)"
      />
      <p v-if="registerErrors.password" class="text-xs text-destructive">
        {{ registerErrors.password }}
      </p>
    </div>

    <div class="space-y-1.5">
      <Label for="auth-register-confirm-password">确认密码</Label>
      <Input
        id="auth-register-confirm-password"
        v-model="confirmPassword"
        type="password"
        autocomplete="new-password"
        placeholder="请再次输入密码"
        :aria-invalid="Boolean(registerErrors.confirmPassword)"
      />
      <p v-if="registerErrors.confirmPassword" class="text-xs text-destructive">
        {{ registerErrors.confirmPassword }}
      </p>
    </div>

    <p v-if="submitError" role="alert" class="text-sm text-destructive">
      {{ submitError }}
    </p>

    <DialogFooter>
      <Button type="submit" class="w-full" :disabled="isSubmitting">
        {{ registerMutation.isPending.value ? "注册中..." : "注册并登录" }}
      </Button>
    </DialogFooter>
  </form>
</template>
