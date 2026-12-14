import type {
  AuditQueueItemResp,
  ListAuditQueueParams,
  ListAuditRecordsParams,
} from "@landfall/shared";
import type { LocationQuery, LocationQueryRaw } from "vue-router";

export const AUDIT_PAGE_SIZE = 10;

export type AuditTab = "queue" | "records";
export type AuditTargetTypeFilter = "" | "POST" | "COMMENT";
export type AuditStatusFilter =
  | "MANUAL_REVIEW"
  | "ALL"
  | "PENDING_AI"
  | "AI_PASSED"
  | "AI_REJECTED"
  | "MANUAL_PASSED"
  | "MANUAL_REJECTED";
export type DecisionSourceFilter = "" | "DFA" | "AI" | "MANUAL" | "SYSTEM";

export interface AuditFilters {
  tab: AuditTab;
  targetType: AuditTargetTypeFilter;
  auditStatus: AuditStatusFilter;
  keyword: string;
  targetId: string;
  decisionSource: DecisionSourceFilter;
  page: number;
  pageSize: number;
}

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const VALID_AUDIT_STATUSES: ReadonlySet<string> = new Set([
  "MANUAL_REVIEW",
  "ALL",
  "PENDING_AI",
  "AI_PASSED",
  "AI_REJECTED",
  "MANUAL_PASSED",
  "MANUAL_REJECTED",
]);

const VALID_SOURCES: ReadonlySet<string> = new Set(["DFA", "AI", "MANUAL", "SYSTEM"]);

function readSingleQuery(value: LocationQuery[string]): string {
  if (Array.isArray(value)) {
    return value[0] ?? "";
  }
  return value ?? "";
}

export function isValidAuditTargetId(targetId: string): boolean {
  return targetId === "" || UUID_PATTERN.test(targetId);
}

export function parseAuditFiltersFromQuery(query: LocationQuery): AuditFilters {
  const rawTab = readSingleQuery(query.tab).trim().toLowerCase();
  const tab: AuditTab = rawTab === "records" ? "records" : "queue";

  const rawTargetType = readSingleQuery(query.targetType).trim().toUpperCase();
  const targetType: AuditTargetTypeFilter =
    rawTargetType === "POST" || rawTargetType === "COMMENT" ? rawTargetType : "";

  const rawAuditStatus = readSingleQuery(query.auditStatus).trim().toUpperCase();
  const auditStatus: AuditStatusFilter = VALID_AUDIT_STATUSES.has(rawAuditStatus)
    ? (rawAuditStatus as AuditStatusFilter)
    : "MANUAL_REVIEW";

  const rawSource = readSingleQuery(query.decisionSource).trim().toUpperCase();
  const decisionSource: DecisionSourceFilter = VALID_SOURCES.has(rawSource)
    ? (rawSource as DecisionSourceFilter)
    : "";

  const parsedPage = Number(readSingleQuery(query.page));
  const page = Number.isInteger(parsedPage) && parsedPage >= 1 ? parsedPage : 1;

  return {
    tab,
    targetType,
    auditStatus,
    keyword: readSingleQuery(query.keyword).trim(),
    targetId: readSingleQuery(query.targetId).trim(),
    decisionSource,
    page,
    pageSize: AUDIT_PAGE_SIZE,
  };
}

export function buildAuditQueryFromFilters(filters: AuditFilters): LocationQueryRaw {
  const query: LocationQueryRaw = {};
  if (filters.tab === "records") {
    query.tab = "records";
  }
  if (filters.targetType) {
    query.targetType = filters.targetType;
  }
  if (filters.tab === "queue" && filters.auditStatus !== "MANUAL_REVIEW") {
    query.auditStatus = filters.auditStatus;
  }
  if (filters.tab === "queue" && filters.keyword) {
    query.keyword = filters.keyword;
  }
  if (filters.tab === "records" && filters.targetId) {
    query.targetId = filters.targetId;
  }
  if (filters.tab === "records" && filters.decisionSource) {
    query.decisionSource = filters.decisionSource;
  }
  if (filters.page > 1) {
    query.page = String(filters.page);
  }
  return query;
}

export function toListAuditQueueParams(filters: AuditFilters): ListAuditQueueParams {
  return {
    targetType: filters.targetType || undefined,
    auditStatus: filters.auditStatus,
    keyword: filters.keyword || undefined,
    page: filters.page,
    pageSize: filters.pageSize,
  };
}

export function toListAuditRecordsParams(filters: AuditFilters): ListAuditRecordsParams {
  return {
    targetType: filters.targetType || undefined,
    targetId: filters.targetId || undefined,
    decisionSource: filters.decisionSource || undefined,
    page: filters.page,
    pageSize: filters.pageSize,
  };
}

export const AUDIT_STATUS_LABELS: Record<string, string> = {
  PENDING_AI: "AI 审核中",
  AI_PASSED: "AI 通过",
  MANUAL_REVIEW: "待人工复审",
  AI_REJECTED: "AI 拦截",
  MANUAL_PASSED: "人工通过",
  MANUAL_REJECTED: "人工驳回",
};

export const CONTENT_STATUS_LABELS: Record<string, string> = {
  PUBLISHED: "已发布",
  NORMAL: "正常",
  SHADOW_HIDDEN: "影子隐藏",
  TAKEDOWN: "已下架",
  DELETED: "已删除",
  DRAFT: "草稿",
};

export const VISIBILITY_LABELS: Record<string, string> = {
  PUBLIC: "公开",
  FRIENDS: "仅互关",
  PRIVATE: "仅自己",
};

export const DECISION_SOURCE_LABELS: Record<string, string> = {
  DFA: "敏感词 DFA",
  AI: "AI 合规",
  MANUAL: "人工复审",
  SYSTEM: "系统风控",
};

export const AUDIT_ACTION_LABELS: Record<string, string> = {
  PASS: "通过",
  REVIEW: "转人工复审",
  DEGRADE: "降级转人工",
  FLAG: "转人工",
  REJECT: "驳回",
  RESTORE: "恢复",
  TAKEDOWN: "下架",
};

export type AuditBadgeVariant = "default" | "secondary" | "destructive" | "outline";

export function auditStatusVariant(auditStatus: string): AuditBadgeVariant {
  if (auditStatus === "AI_PASSED" || auditStatus === "MANUAL_PASSED") {
    return "secondary";
  }
  if (auditStatus === "AI_REJECTED" || auditStatus === "MANUAL_REJECTED") {
    return "destructive";
  }
  if (auditStatus === "MANUAL_REVIEW") {
    return "default";
  }
  return "outline";
}

export function contentStatusVariant(status: string): AuditBadgeVariant {
  if (status === "TAKEDOWN" || status === "SHADOW_HIDDEN") {
    return "destructive";
  }
  if (status === "PUBLISHED" || status === "NORMAL") {
    return "secondary";
  }
  return "outline";
}

export function canApproveAuditItem(item: AuditQueueItemResp): boolean {
  if (item.contentStatus === "DELETED") {
    return false;
  }
  return !(
    item.auditStatus === "MANUAL_PASSED" &&
    (item.contentStatus === "PUBLISHED" || item.contentStatus === "NORMAL")
  );
}

export function canRejectAuditItem(item: AuditQueueItemResp): boolean {
  if (item.contentStatus === "DELETED") {
    return false;
  }
  return !(item.auditStatus === "MANUAL_REJECTED" && item.contentStatus === "TAKEDOWN");
}
