<script setup lang="ts">
import { useAdminLogoutMutation } from "@/features/admin-auth";
import { resolveFirstPermittedAdminRoute } from "@/router/guard";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@landfall/ui";
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";

const route = useRoute();
const router = useRouter();
const session = useAdminSessionStore();
const logoutMutation = useAdminLogoutMutation();

const accountLabel = computed(() =>
  session.currentUser
    ? `${session.currentUser.nickname}（@${session.currentUser.username}）`
    : "当前账号",
);

const roleLabel = computed(() => session.currentUser?.roles.join("、") || "无角色");
const permittedRoute = computed(() => resolveFirstPermittedAdminRoute(session.permissions));

const missingPermission = computed(() =>
  typeof route.query.perm === "string" && route.query.perm.length > 0
    ? route.query.perm
    : "admin:access",
);

function handleRelogin(): void {
  logoutMutation.mutate(undefined, {
    onSettled: () => {
      void router.replace({ name: "admin-login" });
    },
  });
}

function handleOpenPermittedRoute(): void {
  if (permittedRoute.value) {
    void router.replace(permittedRoute.value.path);
  }
}
</script>

<template>
  <main class="flex min-h-screen items-center justify-center bg-background p-6">
    <Card class="w-full max-w-lg">
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <CardTitle>没有访问该页面的权限</CardTitle>
          <Badge variant="destructive">403</Badge>
        </div>
        <CardDescription>
          当前登录账号 {{ accountLabel }} 的角色为
          <span class="font-medium text-foreground">{{ roleLabel }}</span>
          ，不具备 <code class="font-mono">{{ missingPermission }}</code>
          权限点。如需访问，请联系超级管理员在「角色权限」页为该角色勾选对应权限。
        </CardDescription>
      </CardHeader>

      <CardContent class="space-y-4">
        <p
          class="rounded-lg border border-border bg-muted/30 px-3 py-2 text-xs text-muted-foreground"
        >
          如果你刚刚被授予管理员角色，请退出后重新登录以刷新权限集合。
        </p>

        <div class="flex flex-col gap-2 sm:flex-row">
          <Button
            v-if="permittedRoute"
            type="button"
            class="w-full sm:w-auto"
            @click="handleOpenPermittedRoute"
          >
            前往可访问页面
          </Button>
          <Button
            type="button"
            :variant="permittedRoute ? 'outline' : 'default'"
            class="w-full sm:w-auto"
            :disabled="logoutMutation.isPending.value"
            @click="handleRelogin"
          >
            {{ logoutMutation.isPending.value ? "正在退出…" : "退出并重新登录" }}
          </Button>
        </div>
      </CardContent>
    </Card>
  </main>
</template>
