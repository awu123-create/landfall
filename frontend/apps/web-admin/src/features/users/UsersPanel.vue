<script setup lang="ts">
import type { AdminUserResp, ListUsersParams, ResetPasswordResp } from "@landfall/shared";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  Label,
  Skeleton,
} from "@landfall/ui";
import { KeyRound, RefreshCw, Search, ShieldBan, ShieldCheck, Trash2, Users } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter, type LocationQuery, type LocationQueryRaw } from "vue-router";
import { ADMIN_PERMISSIONS } from "@/auth/permissions";
import { describeAdminApiError } from "@/lib/admin-api-error";
import { useAdminSessionStore } from "@/stores/admin-session";
import {
  useAdminRolesQuery,
  useAdminUsersQuery,
  useDeleteUserMutation,
  useReplaceUserRolesMutation,
  useResetUserPasswordMutation,
  useUpdateUserStatusMutation,
} from "./queries";

const PAGE_SIZE = 10;

type UserStatusFilter = "" | "NORMAL" | "BANNED";

const route = useRoute();
const router = useRouter();
const session = useAdminSessionStore();

function readQuery(value: LocationQuery[string]): string {
  return Array.isArray(value) ? (value[0] ?? "") : (value ?? "");
}

const filters = computed(() => {
  const rawStatus = readQuery(route.query.status);
  const status: UserStatusFilter =
    rawStatus === "NORMAL" || rawStatus === "BANNED" ? rawStatus : "";
  const parsedPage = Number(readQuery(route.query.page));
  return {
    keyword: readQuery(route.query.keyword).trim(),
    status,
    page: Number.isInteger(parsedPage) && parsedPage >= 1 ? parsedPage : 1,
  };
});
const keywordDraft = ref(filters.value.keyword);
watch(
  () => filters.value.keyword,
  (keyword) => {
    keywordDraft.value = keyword;
  },
);

function applyFilters(patch: Partial<typeof filters.value>): void {
  const next = { ...filters.value, ...patch };
  const query: LocationQueryRaw = {};
  if (next.keyword) {
    query.keyword = next.keyword;
  }
  if (next.status) {
    query.status = next.status;
  }
  if (next.page > 1) {
    query.page = String(next.page);
  }
  void router.replace({ query });
}

const params = computed<ListUsersParams>(() => ({
  keyword: filters.value.keyword || undefined,
  status: filters.value.status || undefined,
  page: filters.value.page,
  pageSize: PAGE_SIZE,
}));

const usersQuery = useAdminUsersQuery(params);
const statusMutation = useUpdateUserStatusMutation();
const resetMutation = useResetUserPasswordMutation();
const deleteMutation = useDeleteUserMutation();
const rolesMutation = useReplaceUserRolesMutation();

const pageData = computed(() => usersQuery.data.value ?? null);
const totalPages = computed(() => {
  if (!pageData.value || pageData.value.total === 0) {
    return 1;
  }
  return Math.max(1, Math.ceil(pageData.value.total / (pageData.value.pageSize || PAGE_SIZE)));
});
const listError = computed(() =>
  usersQuery.isError.value ? describeAdminApiError(usersQuery.error.value) : null,
);
const actionError = ref<string | null>(null);
const modalError = ref<string | null>(null);

const resetResult = ref<ResetPasswordResp | null>(null);
const rolesEditor = ref<{ open: boolean; user: AdminUserResp | null; selected: string[] }>({
  open: false,
  user: null,
  selected: [],
});
const pendingConfirmation = ref<{
  open: boolean;
  title: string;
  description: string;
  confirmLabel: string;
  run: (() => Promise<void>) | null;
}>({ open: false, title: "", description: "", confirmLabel: "确认", run: null });

const rolesQueryEnabled = computed(
  () => session.has(ADMIN_PERMISSIONS.role) && rolesEditor.value.open,
);
const rolesQuery = useAdminRolesQuery(rolesQueryEnabled);
const canManageRoles = computed(() => session.has(ADMIN_PERMISSIONS.role));

function reload(): void {
  void usersQuery.refetch();
}

function applyKeyword(): void {
  applyFilters({ keyword: keywordDraft.value.trim(), page: 1 });
}

function resetFilters(): void {
  keywordDraft.value = "";
  applyFilters({ keyword: "", status: "", page: 1 });
}

/** 即时筛选入口：丢弃未提交的关键词草稿，避免输入框与已生效条件不一致。 */
function discardKeywordDraft(): void {
  keywordDraft.value = filters.value.keyword;
}

function changeStatus(event: Event): void {
  const status = (event.target as HTMLSelectElement).value as UserStatusFilter;
  discardKeywordDraft();
  applyFilters({ status, page: 1 });
}

function goToPage(next: number): void {
  applyFilters({ page: Math.min(Math.max(1, next), totalPages.value) });
}

watch(
  () =>
    [
      pageData.value,
      usersQuery.isFetching.value,
      usersQuery.isPlaceholderData.value,
      filters.value.page,
    ] as const,
  ([data, isFetching, isPlaceholderData, page]) => {
    if (data && !isFetching && !isPlaceholderData && page > totalPages.value) {
      applyFilters({ page: totalPages.value });
    }
  },
  { immediate: true },
);

async function handleToggleStatus(user: AdminUserResp): Promise<void> {
  actionError.value = null;
  try {
    await statusMutation.mutateAsync({
      userId: user.userId,
      status: user.status === "BANNED" ? "NORMAL" : "BANNED",
    });
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  }
}

function askResetPassword(user: AdminUserResp): void {
  modalError.value = null;
  pendingConfirmation.value = {
    open: true,
    title: "重置登录密码",
    description: `将为 ${user.nickname}（@${user.username}）生成一次性临时密码，并立即踢下线全部会话。`,
    confirmLabel: "确认重置",
    run: async () => {
      resetResult.value = await resetMutation.mutateAsync(user.userId);
    },
  };
}

function askDeleteUser(user: AdminUserResp): void {
  modalError.value = null;
  pendingConfirmation.value = {
    open: true,
    title: "软删除用户",
    description: `删除后 ${user.nickname} 将无法登录，其作品在公开页不再可见；该操作不可在页面内撤销。`,
    confirmLabel: "确认删除",
    run: async () => {
      await deleteMutation.mutateAsync(user.userId);
    },
  };
}

function openRolesEditor(user: AdminUserResp): void {
  if (!canManageRoles.value) {
    return;
  }
  modalError.value = null;
  rolesEditor.value = {
    open: true,
    user,
    selected: user.roles.map((role) => role.roleId),
  };
}

function toggleRole(roleId: string): void {
  const selected = new Set(rolesEditor.value.selected);
  if (selected.has(roleId)) {
    selected.delete(roleId);
  } else {
    selected.add(roleId);
  }
  rolesEditor.value = { ...rolesEditor.value, selected: [...selected] };
}

async function saveRoles(): Promise<void> {
  const user = rolesEditor.value.user;
  if (!user) {
    return;
  }
  modalError.value = null;
  try {
    await rolesMutation.mutateAsync({ userId: user.userId, roleIds: rolesEditor.value.selected });
    rolesEditor.value = { ...rolesEditor.value, open: false };
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function setRolesEditorOpen(open: boolean): void {
  rolesEditor.value = { ...rolesEditor.value, open };
  if (!open) {
    modalError.value = null;
  }
}

async function runConfirmation(): Promise<void> {
  const run = pendingConfirmation.value.run;
  if (!run) {
    return;
  }
  modalError.value = null;
  try {
    await run();
    pendingConfirmation.value = { ...pendingConfirmation.value, open: false };
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function setConfirmationOpen(open: boolean): void {
  pendingConfirmation.value = { ...pendingConfirmation.value, open };
  if (!open) {
    modalError.value = null;
  }
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("zh-CN", { hour12: false });
}
</script>

<template>
  <section class="space-y-6" aria-label="后台用户管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">用户管理</h1>
          <Badge variant="outline">封禁即全端踢下线</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          查询社区账号、封禁/解封、重置临时密码、分配角色与软删；所有动作只经包 1
          提供的后台用户接口。
        </p>
      </div>
      <Button
        type="button"
        variant="outline"
        aria-label="刷新用户列表"
        :disabled="usersQuery.isFetching.value"
        @click="reload"
      >
        <RefreshCw
          class="size-4"
          :class="{ 'animate-spin': usersQuery.isFetching.value }"
          aria-hidden="true"
        />
        刷新
      </Button>
    </header>

    <Card>
      <CardHeader class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">账号列表</CardTitle>
            <CardDescription>支持用户名 / 邮箱 / 昵称关键词与账号状态组合筛选</CardDescription>
          </div>
          <Badge v-if="pageData" variant="secondary">共 {{ pageData.total }} 个账号</Badge>
        </div>

        <form class="flex flex-wrap items-end gap-3" @submit.prevent="applyKeyword">
          <div class="min-w-56 flex-1 space-y-1">
            <Label for="users-filter-keyword">关键词</Label>
            <Input
              id="users-filter-keyword"
              v-model="keywordDraft"
              placeholder="用户名、邮箱或昵称"
              autocomplete="off"
            />
          </div>
          <div class="w-40 space-y-1">
            <Label for="users-filter-status">账号状态</Label>
            <select
              id="users-filter-status"
              :value="filters.status"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="changeStatus"
            >
              <option value="">全部状态</option>
              <option value="NORMAL">正常</option>
              <option value="BANNED">已封禁</option>
            </select>
          </div>
          <div class="flex items-center gap-2">
            <Button type="submit" variant="secondary">
              <Search class="size-4" aria-hidden="true" />
              搜索
            </Button>
            <Button type="button" variant="ghost" @click="resetFilters">重置</Button>
          </div>
        </form>
      </CardHeader>

      <CardContent class="space-y-4">
        <div
          v-if="actionError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive"
        >
          {{ actionError }}
        </div>

        <div v-if="usersQuery.isPending.value" class="space-y-2" aria-label="用户列表加载中">
          <Skeleton v-for="index in 5" :key="index" class="h-10 w-full" />
        </div>

        <div
          v-else-if="listError"
          role="alert"
          class="space-y-2 rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm"
        >
          <p class="font-medium text-destructive">{{ listError.title }}</p>
          <p class="text-muted-foreground">{{ listError.detail }}</p>
          <Button type="button" variant="outline" size="sm" @click="reload">重新加载</Button>
        </div>

        <div
          v-else-if="pageData && pageData.items.length === 0"
          class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
        >
          当前条件下没有账号。
        </div>

        <template v-else-if="pageData">
          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="后台用户列表">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">用户</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">邮箱</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">状态</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">角色</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">注册时间</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border">
                <tr v-for="user in pageData.items" :key="user.userId">
                  <td class="px-4 py-2.5">
                    <p class="font-medium text-foreground">{{ user.nickname }}</p>
                    <p class="font-mono text-xs text-muted-foreground">@{{ user.username }}</p>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground">{{ user.email }}</td>
                  <td class="px-4 py-2.5">
                    <Badge :variant="user.status === 'BANNED' ? 'destructive' : 'secondary'">
                      {{ user.status === "BANNED" ? "已封禁" : "正常" }}
                    </Badge>
                  </td>
                  <td class="px-4 py-2.5">
                    <div class="flex flex-wrap gap-1">
                      <Badge
                        v-for="role in user.roles"
                        :key="role.roleId"
                        variant="outline"
                        class="font-mono text-[10px]"
                      >
                        {{ role.code }}
                      </Badge>
                      <span v-if="user.roles.length === 0" class="text-xs text-muted-foreground"
                        >无角色</span
                      >
                    </div>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                    {{ formatTime(user.createdAt) }}
                  </td>
                  <td class="px-4 py-2.5 text-right">
                    <div class="inline-flex flex-wrap items-center justify-end gap-1.5">
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        :aria-label="`${user.status === 'BANNED' ? '解封' : '封禁'}用户 ${user.username}`"
                        :disabled="statusMutation.isPending.value"
                        @click="handleToggleStatus(user)"
                      >
                        <ShieldBan
                          v-if="user.status !== 'BANNED'"
                          class="size-3.5"
                          aria-hidden="true"
                        />
                        <ShieldCheck v-else class="size-3.5" aria-hidden="true" />
                        {{ user.status === "BANNED" ? "解封" : "封禁" }}
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        :aria-label="`重置用户 ${user.username} 的密码`"
                        @click="askResetPassword(user)"
                      >
                        <KeyRound class="size-3.5" aria-hidden="true" />
                        重置密码
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        :aria-label="`分配用户 ${user.username} 的角色`"
                        :disabled="!canManageRoles"
                        :title="canManageRoles ? '分配角色' : '需要角色管理权限'"
                        @click="openRolesEditor(user)"
                      >
                        <Users class="size-3.5" aria-hidden="true" />
                        角色
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        class="text-destructive hover:text-destructive"
                        :aria-label="`删除用户 ${user.username}`"
                        @click="askDeleteUser(user)"
                      >
                        <Trash2 class="size-3.5" aria-hidden="true" />
                        删除
                      </Button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground"
          >
            <span
              >第 {{ pageData.page }} / {{ totalPages }} 页，共 {{ pageData.total }} 个账号</span
            >
            <div class="flex items-center gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="pageData.page <= 1"
                @click="goToPage(pageData.page - 1)"
              >
                上一页
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="!pageData.hasMore"
                @click="goToPage(pageData.page + 1)"
              >
                下一页
              </Button>
            </div>
          </div>
        </template>
      </CardContent>
    </Card>

    <Dialog :open="pendingConfirmation.open" @update:open="setConfirmationOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>{{ pendingConfirmation.title }}</DialogTitle>
          <DialogDescription>{{ pendingConfirmation.description }}</DialogDescription>
        </DialogHeader>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="setConfirmationOpen(false)">
            取消
          </Button>
          <Button
            type="button"
            variant="destructive"
            :disabled="resetMutation.isPending.value || deleteMutation.isPending.value"
            @click="runConfirmation"
          >
            {{ pendingConfirmation.confirmLabel }}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog
      :open="resetResult !== null"
      @update:open="(open: boolean) => (resetResult = open ? resetResult : null)"
    >
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>临时密码已生成</DialogTitle>
          <DialogDescription>
            该密码仅显示一次，请立即转交用户；用户下次登录后建议自行修改。
          </DialogDescription>
        </DialogHeader>
        <p
          class="rounded-lg border border-border bg-muted/40 px-3 py-3 text-center font-mono text-lg"
        >
          {{ resetResult?.temporaryPassword }}
        </p>
        <DialogFooter>
          <Button type="button" @click="resetResult = null">我已记下</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog :open="rolesEditor.open" @update:open="setRolesEditorOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>分配角色</DialogTitle>
          <DialogDescription>
            全量覆盖 {{ rolesEditor.user?.nickname }} 的角色集合，保存后立即刷新其权限缓存。
          </DialogDescription>
        </DialogHeader>
        <div v-if="rolesQuery.isPending.value" class="space-y-2" aria-label="角色列表加载中">
          <Skeleton v-for="index in 3" :key="index" class="h-9 w-full" />
          <p class="text-xs text-muted-foreground">正在加载可分配角色…</p>
        </div>
        <div
          v-else-if="rolesQuery.isError.value"
          role="alert"
          class="space-y-2 rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm"
        >
          <p class="text-destructive">
            {{ describeAdminApiError(rolesQuery.error.value).detail }}
          </p>
          <Button type="button" variant="outline" size="sm" @click="rolesQuery.refetch()">
            重试加载角色
          </Button>
        </div>
        <div v-else class="space-y-2">
          <label
            v-for="role in rolesQuery.data.value ?? []"
            :key="role.roleId"
            class="flex items-center gap-2 rounded-md border border-border px-3 py-2 text-sm"
          >
            <input
              type="checkbox"
              :checked="rolesEditor.selected.includes(role.roleId)"
              :aria-label="`授予角色 ${role.name}`"
              @change="toggleRole(role.roleId)"
            />
            <span class="font-medium">{{ role.name }}</span>
            <span class="font-mono text-xs text-muted-foreground">{{ role.code }}</span>
          </label>
        </div>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="setRolesEditorOpen(false)"> 取消 </Button>
          <Button
            type="button"
            :disabled="
              rolesMutation.isPending.value ||
              rolesQuery.isPending.value ||
              rolesQuery.isError.value
            "
            @click="saveRoles"
          >
            保存角色
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
