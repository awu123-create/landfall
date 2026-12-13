<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Button, Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { PostEditorForm, useEditDraftQuery } from "@/features/post-editor";
import { AppShell } from "@/layouts";
import { useAuthSessionStore } from "@/stores/auth-session";

const route = useRoute();
const authSession = useAuthSessionStore();
const isLoggedIn = computed(() => Boolean(authSession.token));
const router = useRouter();
const postId = computed(() => String(route.params.postId ?? ""));
const draftQuery = useEditDraftQuery(postId);

const isForbidden = computed(() => {
  const error = draftQuery.error.value;
  return Boolean(error && isApiError(error) && error.code === 30001);
});
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-2xl px-3 py-4 lg:px-6 lg:py-6">
      <h1 class="mb-4 text-base font-semibold text-foreground">编辑作品</h1>

      <div
        v-if="!isLoggedIn"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 text-center shadow-card"
      >
        <p class="text-sm text-muted-foreground">登录后才能编辑作品</p>
        <Button type="button" @click="authSession.openAuthDialog('login', '登录后即可编辑作品')">
          登录 / 注册
        </Button>
      </div>

      <div
        v-else-if="draftQuery.isPending.value"
        class="space-y-3 rounded-card bg-card p-5 shadow-card"
      >
        <Skeleton class="h-24 w-full" />
        <Skeleton class="h-10 w-full" />
        <Skeleton class="h-32 w-full" />
      </div>

      <div
        v-else-if="isForbidden"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 shadow-card"
        data-testid="edit-forbidden"
        role="status"
      >
        <p class="text-sm font-medium text-foreground">无权编辑该作品</p>
        <p class="text-xs text-muted-foreground">它可能已被删除，或不属于当前登录账号</p>
        <Button type="button" variant="outline" @click="router.push({ name: 'my-posts' })">
          返回我的作品
        </Button>
      </div>

      <div
        v-else-if="draftQuery.isError.value"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 shadow-card"
        role="alert"
      >
        <p class="text-sm text-muted-foreground">作品加载失败，请检查网络后重试</p>
        <Button type="button" variant="outline" @click="draftQuery.refetch()">重新加载</Button>
      </div>

      <PostEditorForm
        v-else-if="draftQuery.data.value"
        mode="edit"
        :initial="draftQuery.data.value"
      />
    </div>
  </AppShell>
</template>
