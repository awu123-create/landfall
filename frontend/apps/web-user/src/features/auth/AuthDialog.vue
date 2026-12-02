<script setup lang="ts">
import { Dialog, DialogContent } from "@landfall/ui";
import { useAuthSessionStore } from "@/stores/auth-session";
import AuthDialogForm from "./AuthDialogForm.vue";

const authSession = useAuthSessionStore();

function handleOpenChange(open: boolean): void {
  if (!open) {
    authSession.closeAuthDialog();
  }
}
</script>

<template>
  <Dialog :open="authSession.isAuthDialogOpen" @update:open="handleOpenChange">
    <DialogContent class="max-w-md">
      <AuthDialogForm
        :mode="authSession.authDialogMode"
        :notice="authSession.authNotice"
        @update:mode="authSession.setAuthDialogMode"
      />
    </DialogContent>
  </Dialog>
</template>
