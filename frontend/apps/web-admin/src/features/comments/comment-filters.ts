import type { ListComments1Params } from "@landfall/shared";
import type { LocationQuery, LocationQueryRaw } from "vue-router";

export const COMMENT_PAGE_SIZE = 10;

export type CommentStatusFilter = "" | "NORMAL" | "SHADOW_HIDDEN" | "TAKEDOWN" | "DELETED";

export interface CommentFilters {
  keyword: string;
  status: CommentStatusFilter;
  postId: string;
  reportedOnly: boolean;
  page: number;
  pageSize: number;
}

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function readSingleQuery(value: LocationQuery[string]): string {
  if (Array.isArray(value)) {
    return value[0] ?? "";
  }
  return value ?? "";
}

export function isValidCommentPostId(postId: string): boolean {
  return postId === "" || UUID_PATTERN.test(postId);
}

export function parseCommentFiltersFromQuery(query: LocationQuery): CommentFilters {
  const rawStatus = readSingleQuery(query.status).trim().toUpperCase();
  const status: CommentStatusFilter =
    rawStatus === "NORMAL" ||
    rawStatus === "SHADOW_HIDDEN" ||
    rawStatus === "TAKEDOWN" ||
    rawStatus === "DELETED"
      ? rawStatus
      : "";
  const parsedPage = Number(readSingleQuery(query.page));
  const page = Number.isInteger(parsedPage) && parsedPage >= 1 ? parsedPage : 1;

  return {
    keyword: readSingleQuery(query.keyword).trim(),
    status,
    postId: readSingleQuery(query.postId).trim(),
    reportedOnly: readSingleQuery(query.reportedOnly).trim().toLowerCase() === "true",
    page,
    pageSize: COMMENT_PAGE_SIZE,
  };
}

export function buildCommentQueryFromFilters(filters: CommentFilters): LocationQueryRaw {
  const query: LocationQueryRaw = {};
  if (filters.keyword) {
    query.keyword = filters.keyword;
  }
  if (filters.status) {
    query.status = filters.status;
  }
  if (filters.postId) {
    query.postId = filters.postId;
  }
  if (filters.reportedOnly) {
    query.reportedOnly = "true";
  }
  if (filters.page > 1) {
    query.page = String(filters.page);
  }
  return query;
}

export function toListComments1Params(filters: CommentFilters): ListComments1Params {
  return {
    keyword: filters.keyword || undefined,
    status: filters.status || undefined,
    postId: filters.postId || undefined,
    reportedOnly: filters.reportedOnly || undefined,
    page: filters.page,
    pageSize: filters.pageSize,
  };
}
