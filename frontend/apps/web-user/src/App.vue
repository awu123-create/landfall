<script setup lang="ts">
import { RouterView } from "vue-router";
import { AuthDialog } from "@/features/auth";
</script>

<template>
  <RouterView />
  <AuthDialog />
</template>
