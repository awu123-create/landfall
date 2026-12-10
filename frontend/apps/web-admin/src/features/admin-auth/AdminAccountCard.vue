<script setup lang="ts">
import { Avatar, AvatarFallback, Badge, Button } from "@landfall/ui";
import { LogOut } from "@lucide/vue";
import { computed } from "vue";
import { useAdminSessionStore } from "@/stores/admin-session";
import { useAdminLogoutMutation } from "./queries";

const emit = defineEmits<{
  "signed-out": [];
}>();

const session = useAdminSessionStore();
const logoutMutation = useAdminLogoutMutation();

const nickname = computed(() => session.currentUser?.nickname ?? "未登录");
const username = computed(() => session.currentUser?.username ?? "");
const roles = computed(() => session.currentUser?.roles ?? []);
const initial = computed(() => nickname.value.trim().slice(0, 1).toUpperCase());

function handleLogout(): void {
  logoutMutation.mutate(undefined, {
    onSettled: () => {
      emit("signed-out");
    },
  });
}
</script>

<template>
  <div class="flex flex-col gap-3 rounded-lg border border-border bg-muted/30 p-3">
    <div class="flex items-center gap-2.5">
      <Avatar class="size-8 shrink-0">
        <AvatarFallback class="bg-primary/10 text-xs font-medium text-primary">
          {{ initial }}
        </AvatarFallback>
      </Avatar>
      <div class="min-w-0 leading-tight">
        <p class="truncate text-sm font-medium text-foreground" :title="nickname">{{ nickname }}</p>
        <p v-if="username" class="truncate text-xs text-muted-foreground">@{{ username }}</p>
      </div>
    </div>

    <div v-if="roles.length > 0" class="flex flex-wrap gap-1">
      <Badge v-for="role in roles" :key="role" variant="outline" class="font-mono text-[10px]">
        {{ role }}
      </Badge>
    </div>

    <Button
      type="button"
      variant="outline"
      size="sm"
      class="w-full"
      :disabled="logoutMutation.isPending.value"
      @click="handleLogout"
    >
      <LogOut class="size-4" aria-hidden="true" />
      {{ logoutMutation.isPending.value ? "正在退出…" : "退出登录" }}
    </Button>
  </div>
</template>
