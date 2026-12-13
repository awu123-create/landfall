<script setup lang="ts">
import { LoginForm } from "@/features/admin-auth";
import { resolvePostLoginRedirect } from "@/router/guard";
import { useAdminSessionStore } from "@/stores/admin-session";
import { useRoute, useRouter } from "vue-router";

const route = useRoute();
const router = useRouter();
const session = useAdminSessionStore();

async function handleAuthenticated(): Promise<void> {
  await router.replace(resolvePostLoginRedirect(route.query.redirect, session.permissions));
}
</script>

<template>
  <main class="flex min-h-screen items-center justify-center bg-background p-6">
    <LoginForm @authenticated="handleAuthenticated" />
  </main>
</template>
