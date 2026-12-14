import {
  approveAuditItem,
  listAuditQueue,
  listAuditRecords,
  rejectAuditItem,
  type AuditDecisionReq,
} from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import {
  isValidAuditTargetId,
  toListAuditQueueParams,
  toListAuditRecordsParams,
  type AuditFilters,
} from "./audit-helpers";

export const auditKeys = {
  all: ["admin", "audit"] as const,
  queue: (filters: AuditFilters) => [...auditKeys.all, "queue", filters] as const,
  records: (filters: AuditFilters) => [...auditKeys.all, "records", filters] as const,
};

export interface AuditDecisionVariables {
  targetType: "POST" | "COMMENT";
  targetId: string;
  req?: AuditDecisionReq;
}

function invalidateAfterDecision(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: auditKeys.all });
  void queryClient.invalidateQueries({ queryKey: ["admin", "posts"] });
  void queryClient.invalidateQueries({ queryKey: ["admin", "comments"] });
  void queryClient.invalidateQueries({ queryKey: ["admin", "stats"] });
}

export function useAuditQueueQuery(filters: MaybeRefOrGetter<AuditFilters>) {
  return useQuery({
    queryKey: computed(() => auditKeys.queue(toValue(filters))),
    queryFn: ({ signal }) => listAuditQueue(toListAuditQueueParams(toValue(filters)), { signal }),
    enabled: computed(() => toValue(filters).tab === "queue"),
    placeholderData: (previous) => previous,
  });
}

export function useAuditRecordsQuery(filters: MaybeRefOrGetter<AuditFilters>) {
  return useQuery({
    queryKey: computed(() => auditKeys.records(toValue(filters))),
    queryFn: ({ signal }) =>
      listAuditRecords(toListAuditRecordsParams(toValue(filters)), { signal }),
    enabled: computed(
      () => toValue(filters).tab === "records" && isValidAuditTargetId(toValue(filters).targetId),
    ),
    placeholderData: (previous) => previous,
  });
}

export function useApproveAuditMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ targetType, targetId, req }: AuditDecisionVariables) =>
      approveAuditItem(targetType, targetId, req),
    onSuccess: () => invalidateAfterDecision(queryClient),
  });
}

export function useRejectAuditMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ targetType, targetId, req }: AuditDecisionVariables) =>
      rejectAuditItem(targetType, targetId, req),
    onSuccess: () => invalidateAfterDecision(queryClient),
  });
}
