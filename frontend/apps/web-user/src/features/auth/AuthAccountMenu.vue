<script setup lang="ts">
import { KeyRound, LogOut, RefreshCw } from "@lucide/vue";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed, inject, ref, watch } from "vue";
import { routeLocationKey, routerKey } from "vue-router";
import { useAuthSessionStore } from "@/stores/auth-session";
import ChangePasswordDialog from "./ChangePasswordDialog.vue";
import { useCurrentUserQuery, useIsChangingPassword, useLogoutMutation } from "./queries";
import { formatAuthError } from "./validation";

withDefaults(defineProps<{ compact?: boolean }>(), { compact: false });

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
  <div :class="compact ? 'relative flex items-center' : 'flex flex-col gap-2'">
    <Skeleton
      v-if="isRestoringSession"
      :class="compact ? 'h-8 w-24 rounded-full' : 'h-9 w-40'"
      aria-label="正在恢复登录状态"
    />

    <div v-else-if="currentUser">
      <div v-if="compact" class="flex items-center gap-1">
        <div class="flex items-center gap-2 pr-1">
          <Avatar class="size-8 shrink-0">
            <AvatarImage
              v-if="currentUser.avatarUrl"
              :src="currentUser.avatarUrl"
              :alt="`${currentUser.nickname}的头像`"
            />
            <AvatarFallback>{{ currentUser.nickname.slice(0, 1).toUpperCase() }}</AvatarFallback>
          </Avatar>
          <span class="hidden max-w-28 truncate text-sm font-medium text-foreground xl:inline">
            {{ currentUser.nickname }}
          </span>
        </div>
        <Button
          type="button"
          variant="ghost"
          size="icon-sm"
          class="rounded-full"
          aria-label="修改密码"
          title="修改密码"
          aria-haspopup="dialog"
          :disabled="isAccountActionPending"
          @click="isChangePasswordDialogOpen = true"
        >
          <KeyRound class="size-4" aria-hidden="true" />
        </Button>
        <Button
          type="button"
          variant="ghost"
          size="icon-sm"
          class="rounded-full"
          aria-label="退出登录"
          title="退出登录"
          :disabled="isAccountActionPending"
          @click="handleLogout"
        >
          <LogOut class="size-4" aria-hidden="true" />
        </Button>
      </div>

      <div v-else class="flex flex-col gap-2">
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
      </div>

      <p
        v-if="logoutError"
        role="alert"
        :class="
          compact
            ? 'absolute right-0 top-full z-30 mt-2 w-max rounded-md border border-border bg-background px-2.5 py-1 text-xs text-destructive shadow-sm'
            : 'text-xs text-destructive'
        "
      >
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
      <Button
        type="button"
        size="sm"
        :class="compact ? 'rounded-full px-4' : ''"
        @click="authSession.openAuthDialog('login')"
      >
        登录
      </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :class="compact ? 'rounded-full px-4' : ''"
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
