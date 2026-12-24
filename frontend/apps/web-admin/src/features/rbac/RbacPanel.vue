<script setup lang="ts">
import type { AdminRoleResp, PermissionTreeNodeResp } from "@landfall/shared";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Checkbox,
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
import { KeyRound, Pencil, Plus, RefreshCw, Save, ShieldCheck, Trash2 } from "@lucide/vue";
import { computed, reactive, ref, watch } from "vue";
import { describeAdminApiError } from "@/lib/admin-api-error";
import {
  flattenPermissionTree,
  isPermissionChecked,
  isPermissionIndeterminate,
  serializePermissionIds,
  setPermissionChecked,
} from "./permission-tree";
import {
  useAdminRolesListQuery,
  useCreateRoleMutation,
  useDeleteRoleMutation,
  usePermissionTreeQuery,
  useReplaceRolePermissionsMutation,
  useUpdateRoleMutation,
} from "./queries";

const rolesQuery = useAdminRolesListQuery();
const treeQuery = usePermissionTreeQuery();
const createMutation = useCreateRoleMutation();
const updateMutation = useUpdateRoleMutation();
const deleteMutation = useDeleteRoleMutation();
const permissionsMutation = useReplaceRolePermissionsMutation();

const selectedRoleId = ref<string | null>(null);
const selectedPermissions = ref<Set<string>>(new Set());
const actionError = ref<string | null>(null);
const modalError = ref<string | null>(null);

const roles = computed<AdminRoleResp[]>(() => rolesQuery.data.value ?? []);
const treeRows = computed(() => flattenPermissionTree(treeQuery.data.value ?? []));
const selectedRole = computed(
  () => roles.value.find((role) => role.roleId === selectedRoleId.value) ?? null,
);

watch(
  roles,
  (next) => {
    if (next.length === 0) {
      selectedRoleId.value = null;
      return;
    }
    if (!next.some((role) => role.roleId === selectedRoleId.value)) {
      selectedRoleId.value = next[0]?.roleId ?? null;
    }
  },
  { immediate: true },
);

watch(
  selectedRole,
  (role) => {
    selectedPermissions.value = new Set(role?.permissionIds ?? []);
  },
  { immediate: true },
);

const roleForm = reactive<{
  open: boolean;
  mode: "create" | "edit";
  code: string;
  name: string;
  description: string;
}>({ open: false, mode: "create", code: "", name: "", description: "" });

const deleteConfirmation = ref<{ open: boolean; role: AdminRoleResp | null }>({
  open: false,
  role: null,
});

const isRoleFormSubmitting = computed(
  () => createMutation.isPending.value || updateMutation.isPending.value,
);

function selectRole(role: AdminRoleResp): void {
  selectedRoleId.value = role.roleId;
}

function togglePermission(row: (typeof treeRows.value)[number], checked: boolean): void {
  selectedPermissions.value = setPermissionChecked(selectedPermissions.value, row, checked);
}

function openCreateRole(): void {
  modalError.value = null;
  roleForm.open = true;
  roleForm.mode = "create";
  roleForm.code = "";
  roleForm.name = "";
  roleForm.description = "";
}

function openEditRole(role: AdminRoleResp): void {
  modalError.value = null;
  roleForm.open = true;
  roleForm.mode = "edit";
  roleForm.code = role.code;
  roleForm.name = role.name;
  roleForm.description = role.description;
}

async function submitRoleForm(): Promise<void> {
  modalError.value = null;
  try {
    if (roleForm.mode === "create") {
      const created = await createMutation.mutateAsync({
        code: roleForm.code.trim(),
        name: roleForm.name.trim(),
        description: roleForm.description.trim(),
      });
      selectedRoleId.value = created.roleId;
    } else if (selectedRole.value) {
      await updateMutation.mutateAsync({
        roleId: selectedRole.value.roleId,
        payload: { name: roleForm.name.trim(), description: roleForm.description.trim() },
      });
    }
    roleForm.open = false;
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function setRoleFormOpen(open: boolean): void {
  roleForm.open = open;
  if (!open) {
    modalError.value = null;
  }
}

function askDeleteRole(role: AdminRoleResp): void {
  modalError.value = null;
  deleteConfirmation.value = { open: true, role };
}

async function confirmDeleteRole(): Promise<void> {
  const role = deleteConfirmation.value.role;
  if (!role) {
    return;
  }
  modalError.value = null;
  try {
    await deleteMutation.mutateAsync(role.roleId);
    deleteConfirmation.value = { open: false, role: null };
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function setDeleteDialogOpen(open: boolean): void {
  deleteConfirmation.value = { ...deleteConfirmation.value, open };
  if (!open) {
    modalError.value = null;
  }
}

async function savePermissions(): Promise<void> {
  if (!selectedRole.value) {
    return;
  }
  actionError.value = null;
  try {
    await permissionsMutation.mutateAsync({
      roleId: selectedRole.value.roleId,
      permissionIds: serializePermissionIds(selectedPermissions.value),
    });
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  }
}

function nodeLabel(node: PermissionTreeNodeResp): string {
  return node.name;
}
</script>

<template>
  <section class="space-y-6" aria-label="后台角色与权限管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <h1 class="text-xl font-semibold tracking-tight text-foreground">角色权限</h1>
        <p class="text-sm text-muted-foreground">
          修改角色权限后立即清除关联用户的 Redis 权限缓存，前台下一次请求即按新权限生效。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          aria-label="刷新角色与权限树"
          :disabled="rolesQuery.isFetching.value || treeQuery.isFetching.value"
          @click="
            () => {
              void rolesQuery.refetch();
              void treeQuery.refetch();
            }
          "
        >
          <RefreshCw
            class="size-4"
            :class="{ 'animate-spin': rolesQuery.isFetching.value }"
            aria-hidden="true"
          />
          刷新
        </Button>
        <Button type="button" size="sm" @click="openCreateRole">
          <Plus class="size-4" aria-hidden="true" />
          新建角色
        </Button>
      </div>
    </header>

    <div
      v-if="actionError"
      role="alert"
      class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive"
    >
      {{ actionError }}
    </div>

    <div class="grid gap-4 lg:grid-cols-[minmax(0,20rem)_minmax(0,1fr)]">
      <Card>
        <CardHeader>
          <CardTitle class="text-base">角色列表</CardTitle>
          <CardDescription>内置角色不可删除，权限可调整</CardDescription>
        </CardHeader>
        <CardContent class="space-y-2">
          <Skeleton v-if="rolesQuery.isPending.value" class="h-12 w-full" />
          <div
            v-else-if="roles.length === 0"
            class="rounded-lg border border-dashed border-border py-8 text-center text-sm text-muted-foreground"
          >
            还没有任何角色。
          </div>
          <template v-else>
            <button
              v-for="role in roles"
              :key="role.roleId"
              type="button"
              class="flex w-full flex-col items-start gap-1 rounded-lg border px-3 py-2 text-left text-sm transition-colors"
              :class="
                role.roleId === selectedRoleId
                  ? 'border-primary/40 bg-muted font-medium'
                  : 'border-border hover:border-muted-foreground/30 hover:bg-muted/60'
              "
              :aria-pressed="role.roleId === selectedRoleId"
              @click="selectRole(role)"
            >
              <span class="flex w-full items-center justify-between gap-2">
                <span class="font-medium text-foreground">{{ role.name }}</span>
                <Badge v-if="role.builtin" variant="secondary">内置</Badge>
              </span>
              <span class="font-mono text-xs text-muted-foreground">{{ role.code }}</span>
              <span class="text-xs text-muted-foreground">
                {{ role.description || "无描述" }} · {{ role.permissionCodes.length }} 个权限点
              </span>
            </button>
          </template>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <CardTitle class="text-base">
                {{ selectedRole ? `${selectedRole.name} · 权限树` : "权限树" }}
              </CardTitle>
              <CardDescription>
                勾选父节点会级联选中整棵子树；保存时全量覆盖该角色绑定的权限集合
              </CardDescription>
            </div>
            <div v-if="selectedRole" class="flex items-center gap-1.5">
              <Button
                type="button"
                variant="ghost"
                size="sm"
                :aria-label="`重命名角色 ${selectedRole.name}`"
                @click="openEditRole(selectedRole)"
              >
                <Pencil class="size-3.5" aria-hidden="true" />
                重命名
              </Button>
              <Button
                type="button"
                variant="ghost"
                size="sm"
                class="text-destructive hover:text-destructive"
                :disabled="selectedRole.builtin || deleteMutation.isPending.value"
                :aria-label="`删除角色 ${selectedRole.name}`"
                @click="askDeleteRole(selectedRole)"
              >
                <Trash2 class="size-3.5" aria-hidden="true" />
                删除
              </Button>
            </div>
          </div>
        </CardHeader>
        <CardContent class="space-y-4">
          <Skeleton v-if="treeQuery.isPending.value" class="h-40 w-full" />
          <div
            v-else-if="!selectedRole"
            class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
          >
            先选择一个角色再配置权限。
          </div>
          <template v-else>
            <ul class="space-y-1" aria-label="权限树">
              <li
                v-for="row in treeRows"
                :key="row.node.permissionId"
                class="flex items-center gap-2 rounded-md px-2 py-1.5 text-sm hover:bg-muted/40"
                :style="{ paddingLeft: `${row.depth * 1.25 + 0.5}rem` }"
              >
                <Checkbox
                  :checked="isPermissionChecked(selectedPermissions, row.node)"
                  :indeterminate="isPermissionIndeterminate(selectedPermissions, row.node)"
                  :aria-label="`权限 ${nodeLabel(row.node)}（${row.node.code}）`"
                  @change="togglePermission(row, ($event.target as HTMLInputElement).checked)"
                />
                <span class="font-medium text-foreground">{{ nodeLabel(row.node) }}</span>
                <span class="font-mono text-xs text-muted-foreground">{{ row.node.code }}</span>
                <Badge
                  v-if="row.node.children.length > 0"
                  variant="outline"
                  class="ml-auto text-[10px]"
                >
                  {{ row.node.children.length }} 个子项
                </Badge>
              </li>
            </ul>

            <div class="flex items-center justify-between gap-2 border-t border-border pt-3">
              <p class="text-xs text-muted-foreground">
                已选 {{ selectedPermissions.size }} 个权限点
              </p>
              <Button
                type="button"
                size="sm"
                :disabled="permissionsMutation.isPending.value"
                aria-label="保存角色权限"
                @click="savePermissions"
              >
                <Save class="size-4" aria-hidden="true" />
                保存权限
              </Button>
            </div>
          </template>
        </CardContent>
      </Card>
    </div>

    <Dialog :open="roleForm.open" @update:open="setRoleFormOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>{{ roleForm.mode === "create" ? "新建角色" : "重命名角色" }}</DialogTitle>
          <DialogDescription>
            {{
              roleForm.mode === "create"
                ? "角色编码创建后不可修改，权限可在保存后于右侧权限树配置。"
                : "仅修改角色名称与描述，角色编码保持不变。"
            }}
          </DialogDescription>
        </DialogHeader>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <form class="space-y-3" @submit.prevent="submitRoleForm">
          <div v-if="roleForm.mode === 'create'" class="space-y-1.5">
            <Label for="role-form-code">角色编码</Label>
            <Input
              id="role-form-code"
              v-model="roleForm.code"
              placeholder="例如 ROLE_AUDITOR"
              autocomplete="off"
            />
          </div>
          <div class="space-y-1.5">
            <Label for="role-form-name">角色名称</Label>
            <Input id="role-form-name" v-model="roleForm.name" placeholder="例如 内容审核员" />
          </div>
          <div class="space-y-1.5">
            <Label for="role-form-description">角色描述</Label>
            <Input
              id="role-form-description"
              v-model="roleForm.description"
              placeholder="可选，简述该角色的职责"
            />
          </div>
          <DialogFooter>
            <Button type="button" variant="outline" size="sm" @click="setRoleFormOpen(false)">
              取消
            </Button>
            <Button type="submit" size="sm" :disabled="isRoleFormSubmitting">
              {{ isRoleFormSubmitting ? "保存中…" : "保存" }}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>

    <Dialog :open="deleteConfirmation.open" @update:open="setDeleteDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>删除角色</DialogTitle>
          <DialogDescription>
            删除「{{ deleteConfirmation.role?.name }}」后，绑定该角色的用户将失去对应权限。
          </DialogDescription>
        </DialogHeader>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" size="sm" @click="setDeleteDialogOpen(false)">
            取消
          </Button>
          <Button type="button" variant="destructive" size="sm" @click="confirmDeleteRole">
            确认删除
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <p class="flex items-center gap-1.5 text-xs text-muted-foreground">
      <ShieldCheck class="size-3.5" aria-hidden="true" />
      权限点由后端 <code class="font-mono">/api/v1/admin/permissions/tree</code> 下发，
      <KeyRound class="size-3.5" aria-hidden="true" />
      保存后立即清空关联用户的权限缓存。
    </p>
  </section>
</template>
