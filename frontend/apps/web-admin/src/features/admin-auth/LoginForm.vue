<script setup lang="ts">
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Input,
  Label,
} from "@landfall/ui";
import { computed, ref } from "vue";
import { useAdminLoginMutation } from "./queries";
import {
  formatAdminLoginError,
  type AdminLoginFieldErrors,
  validateAdminLoginForm,
} from "./validation";

const emit = defineEmits<{
  authenticated: [];
}>();

const account = ref("");
const password = ref("");
const fieldErrors = ref<AdminLoginFieldErrors>({});
const submitError = ref<string | null>(null);

const loginMutation = useAdminLoginMutation();
const isSubmitting = computed(() => loginMutation.isPending.value);

async function handleSubmit(): Promise<void> {
  submitError.value = null;
  const validated = validateAdminLoginForm({ account: account.value, password: password.value });
  if (!validated.ok) {
    fieldErrors.value = validated.errors;
    return;
  }
  fieldErrors.value = {};

  try {
    await loginMutation.mutateAsync(validated.data);
    emit("authenticated");
  } catch (error) {
    submitError.value = formatAdminLoginError(error);
  }
}
</script>

<template>
  <Card class="w-full max-w-md">
    <CardHeader>
      <div class="flex items-center justify-between gap-2">
        <CardTitle>见屿 Landfall · 管理后台</CardTitle>
        <Badge variant="secondary">管理员入口</Badge>
      </div>
      <CardDescription>
        仅限持有 <code class="font-mono">admin:access</code>
        权限点的账号登录，普通社区账号登录后会被拦到无权限页。
      </CardDescription>
    </CardHeader>

    <CardContent>
      <form class="space-y-4" novalidate @submit.prevent="handleSubmit">
        <div class="space-y-1.5">
          <Label for="admin-login-account">管理员账号</Label>
          <Input
            id="admin-login-account"
            v-model="account"
            type="text"
            autocomplete="username"
            placeholder="用户名或邮箱"
            :aria-invalid="Boolean(fieldErrors.account)"
          />
          <p v-if="fieldErrors.account" class="text-xs text-destructive">
            {{ fieldErrors.account }}
          </p>
        </div>

        <div class="space-y-1.5">
          <Label for="admin-login-password">密码</Label>
          <Input
            id="admin-login-password"
            v-model="password"
            type="password"
            autocomplete="current-password"
            placeholder="请输入登录密码"
            :aria-invalid="Boolean(fieldErrors.password)"
          />
          <p v-if="fieldErrors.password" class="text-xs text-destructive">
            {{ fieldErrors.password }}
          </p>
        </div>

        <p
          v-if="submitError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ submitError }}
        </p>

        <Button type="submit" class="w-full" :disabled="isSubmitting">
          {{ isSubmitting ? "正在登录…" : "登录" }}
        </Button>

        <p class="text-center text-xs text-muted-foreground">
          管理员账号由后端启动时的 <code class="font-mono">BOOTSTRAP_ADMIN_*</code> 环境变量初始化
        </p>
      </form>
    </CardContent>
  </Card>
</template>
