import {
  createRole,
  deleteRole,
  listRoles,
  permissionTree,
  replaceRolePermissions,
  updateRole,
  type CreateRoleReq,
  type UpdateRoleReq,
} from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";

export const rbacKeys = {
  all: ["admin", "rbac"] as const,
  tree: () => [...rbacKeys.all, "permissions"] as const,
  roles: () => [...rbacKeys.all, "roles"] as const,
};

function invalidateRoles(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: rbacKeys.roles() });
}

export function usePermissionTreeQuery() {
  return useQuery({ queryKey: rbacKeys.tree(), queryFn: () => permissionTree() });
}

export function useAdminRolesListQuery() {
  return useQuery({ queryKey: rbacKeys.roles(), queryFn: () => listRoles() });
}

export function useCreateRoleMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (req: CreateRoleReq) => createRole(req),
    onSuccess: () => invalidateRoles(queryClient),
  });
}

export function useUpdateRoleMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { roleId: string; payload: UpdateRoleReq }) =>
      updateRole(input.roleId, input.payload),
    onSuccess: () => invalidateRoles(queryClient),
  });
}

export function useDeleteRoleMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (roleId: string) => deleteRole(roleId),
    onSuccess: () => invalidateRoles(queryClient),
  });
}

export function useReplaceRolePermissionsMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { roleId: string; permissionIds: string[] }) =>
      replaceRolePermissions(input.roleId, { permissionIds: input.permissionIds }),
    onSuccess: () => invalidateRoles(queryClient),
  });
}
