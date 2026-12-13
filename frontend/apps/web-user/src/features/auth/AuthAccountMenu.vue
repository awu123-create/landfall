<script setup lang="ts">
import { KeyRound, LogOut, RefreshCw } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed, inject, ref, watch } from "vue";
import { routeLocationKey, routerKey } from "vue-router";
import { useAuthSessionStore } from "@/stores/auth-session";
import ChangePasswordDialog from "./ChangePasswordDialog.vue";
import { useCurrentUserQuery, useIsChangingPassword, useLogoutMutation } from "./queries";
import { formatAuthError } from "./validation";

const authSession = useAuthSessionStore();
const currentUserQuery = useCurrentUserQuery();
const logoutMutation = useLogoutMutation();
const isChangingPassword = useIsChangingPassword();
const logoutError = ref<string | null>(null);
const isChangePasswordDialogOpen = ref(false);
const router = inject(routerKey, null);
const route = inject(routeLocationKey, null);
const PROTECTED_ROUTE_NAMES = new Set(["following", "collections", "my-posts", "post-edit"]);

const currentUser = computed(() => currentUserQuery.data.value ?? null);
const isRestoringSession = computed(
  () => Boolean(authSession.token) && currentUserQuery.isPending.value,
);
const isAccountActionPending = computed(
  () => logoutMutation.isPending.value || isChangingPassword.value,
);

watch(currentUser, (nextUser) => {
  logoutError.value = null;
  if (!nextUser) {
    isChangePasswordDialogOpen.value = false;
  }
});

async function handleLogout(): Promise<void> {
  logoutError.value = null;
  try {
    await logoutMutation.mutateAsync();
  } catch (error) {
    logoutError.value = formatAuthError(error);
  } finally {
    if (router && route && PROTECTED_ROUTE_NAMES.has(String(route.name))) {
      void router.replace({ name: "discover" });
    }
  }
}
</script>

<template>
  <div class="flex flex-col gap-2">
    <Skeleton v-if="isRestoringSession" class="h-9 w-40" aria-label="正在恢复登录状态" />

    <div v-else-if="currentUser" class="flex flex-col gap-2">
      <div class="flex flex-wrap items-center justify-between gap-2.5">
        <div class="flex min-w-0 items-center gap-2.5">
          <Avatar class="size-8 shrink-0">
            <AvatarImage
              v-if="currentUser.avatarUrl"
              :src="currentUser.avatarUrl"
              :alt="`${currentUser.nickname}的头像`"
            />
            <AvatarFallback>{{ currentUser.nickname.slice(0, 1).toUpperCase() }}</AvatarFallback>
          </Avatar>
          <div class="min-w-0 leading-tight">
            <p class="truncate text-sm font-medium text-foreground">{{ currentUser.nickname }}</p>
            <p class="truncate text-xs text-muted-foreground">@{{ currentUser.username }}</p>
          </div>
        </div>

        <div class="flex shrink-0 flex-wrap items-center gap-1.5">
          <Button
            type="button"
            variant="outline"
            size="sm"
            class="gap-1.5 px-2.5"
            aria-label="修改密码"
            aria-haspopup="dialog"
            :disabled="isAccountActionPending"
            @click="isChangePasswordDialogOpen = true"
          >
            <KeyRound class="size-4" aria-hidden="true" />
            <span class="hidden sm:inline">修改密码</span>
          </Button>
          <Button
            type="button"
            variant="outline"
            size="sm"
            class="gap-1.5 px-2.5"
            aria-label="退出登录"
            :disabled="isAccountActionPending"
            @click="handleLogout"
          >
            <LogOut class="size-4" aria-hidden="true" />
            <span class="hidden sm:inline">退出登录</span>
          </Button>
        </div>
      </div>

      <p v-if="logoutError" role="alert" class="text-xs text-destructive">
        {{ logoutError }}
      </p>
    </div>

    <div
      v-else-if="authSession.token && currentUserQuery.isError.value"
      class="flex flex-wrap items-center justify-between gap-2 text-xs text-destructive"
    >
      <span role="alert">{{ formatAuthError(currentUserQuery.error.value) }}</span>
      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="currentUserQuery.isFetching.value"
          @click="currentUserQuery.refetch()"
        >
          <RefreshCw class="size-3.5" aria-hidden="true" />
          重试
        </Button>
        <Button type="button" size="sm" @click="authSession.openAuthDialog('login')">
          重新登录
        </Button>
      </div>
    </div>

    <div v-else class="flex items-center gap-2">
      <Button type="button" size="sm" @click="authSession.openAuthDialog('login')"> 登录 </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        @click="authSession.openAuthDialog('register')"
      >
        注册
      </Button>
    </div>

    <ChangePasswordDialog
      :open="isChangePasswordDialogOpen"
      @update:open="isChangePasswordDialogOpen = $event"
    />
  </div>
</template>
