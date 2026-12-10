<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed } from "vue";
import { PostEditorForm } from "@/features/post-editor";
import { AppShell } from "@/layouts";
import { useAuthSessionStore } from "@/stores/auth-session";

const authSession = useAuthSessionStore();
const isLoggedIn = computed(() => Boolean(authSession.token));
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-2xl px-3 py-4 lg:px-6 lg:py-6">
      <h1 class="mb-4 text-base font-semibold text-foreground">发布作品</h1>

      <section v-if="!isLoggedIn" class="rounded-card bg-card p-10 text-center shadow-card">
        <p class="mb-4 text-sm text-muted-foreground">登录后才能发布作品</p>
        <Button type="button" @click="authSession.openAuthDialog('login', '登录后即可发布作品')">
          登录 / 注册
        </Button>
      </section>

      <PostEditorForm v-else mode="create" />
    </div>
  </AppShell>
</template>
