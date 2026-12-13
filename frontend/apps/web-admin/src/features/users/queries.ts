import {
  deleteUser,
  listRoles,
  listUsers,
  replaceUserRoles,
  resetUserPassword,
  updateUserStatus,
  type ListUsersParams,
} from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";

export const adminUserKeys = {
  all: ["admin", "users"] as const,
  list: (params: ListUsersParams) => [...adminUserKeys.all, "list", params] as const,
  roles: () => [...adminUserKeys.all, "roles"] as const,
};

function invalidateUsers(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: adminUserKeys.all });
}

export function useAdminUsersQuery(params: MaybeRefOrGetter<ListUsersParams>) {
  return useQuery({
    queryKey: computed(() => adminUserKeys.list(toValue(params))),
    queryFn: () => listUsers(toValue(params)),
    placeholderData: (previous) => previous,
  });
}

export function useAdminRolesQuery(enabled: MaybeRefOrGetter<boolean>) {
  return useQuery({
    queryKey: adminUserKeys.roles(),
    queryFn: () => listRoles(),
    enabled: computed(() => toValue(enabled)),
  });
}

export function useUpdateUserStatusMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { userId: string; status: "NORMAL" | "BANNED" }) =>
      updateUserStatus(input.userId, { status: input.status }),
    onSuccess: () => invalidateUsers(queryClient),
  });
}

export function useResetUserPasswordMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (userId: string) => resetUserPassword(userId),
    onSuccess: () => invalidateUsers(queryClient),
  });
}

export function useDeleteUserMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (userId: string) => deleteUser(userId),
    onSuccess: () => invalidateUsers(queryClient),
  });
}

export function useReplaceUserRolesMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { userId: string; roleIds: string[] }) =>
      replaceUserRoles(input.userId, { roleIds: input.roleIds }),
    onSuccess: () => invalidateUsers(queryClient),
  });
}
