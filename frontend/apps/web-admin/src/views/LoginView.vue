<script setup lang="ts">
import { LoginForm } from "@/features/admin-auth";
import { resolveSafeAdminRedirect } from "@/router/guard";
import { useRoute, useRouter } from "vue-router";

const route = useRoute();
const router = useRouter();

async function handleAuthenticated(): Promise<void> {
  await router.replace(resolveSafeAdminRedirect(route.query.redirect));
}
</script>

<template>
  <main class="flex min-h-screen items-center justify-center bg-background p-6">
    <LoginForm @authenticated="handleAuthenticated" />
  </main>
</template>
