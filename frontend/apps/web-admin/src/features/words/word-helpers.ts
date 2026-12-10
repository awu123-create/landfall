import {
  AUTH_ERROR_CODES,
  isApiError,
  type ListSensitiveWordsParams,
  type SensitiveWordRespLevel,
} from "@landfall/shared";
import type { LocationQuery, LocationQueryRaw } from "vue-router";

export const MODERATION_ERROR_CODES = {
  SENSITIVE_WORD_DETECTED: 30004,
  SENSITIVE_WORD_ALREADY_EXISTS: 70101,
  SENSITIVE_WORD_NOT_FOUND: 70102,
} as const;

export const DEFAULT_WORD_PAGE_SIZE = 20;

export interface SensitiveWordFilters {
  keyword: string;
  level: SensitiveWordRespLevel | "";
  enabled: "all" | "true" | "false";
  page: number;
  pageSize: number;
}

export interface WordDraftInput {
  word: string;
  level: SensitiveWordRespLevel;
  category: string;
  enabled: boolean;
}

export interface WordDraftValidation {
  valid: boolean;
  wordError: string | null;
  categoryError: string | null;
}

export interface ModerationErrorState {
  kind: "unauthenticated" | "forbidden" | "failed";
  title: string;
  detail: string;
  traceId?: string;
}

export const LEVEL_LABELS: Record<SensitiveWordRespLevel, string> = {
  HIGH: "高危拦截 (HIGH)",
  NORMAL: "一般敏感 (NORMAL)",
};

function readSingleQuery(value: LocationQuery[string]): string {
  if (Array.isArray(value)) {
    return value[0] ?? "";
  }
  return value ?? "";
}

export function parseWordFiltersFromQuery(query: LocationQuery): SensitiveWordFilters {
  const keyword = readSingleQuery(query.keyword).trim();
  const rawLevel = readSingleQuery(query.level).trim().toUpperCase();
  const level: SensitiveWordRespLevel | "" =
    rawLevel === "HIGH" || rawLevel === "NORMAL" ? rawLevel : "";
  const rawEnabled = readSingleQuery(query.enabled).trim().toLowerCase();
  const enabled: "all" | "true" | "false" =
    rawEnabled === "true" || rawEnabled === "false" ? rawEnabled : "all";
  const parsedPage = Number.parseInt(readSingleQuery(query.page), 10);
  const page = Number.isFinite(parsedPage) && parsedPage >= 1 ? parsedPage : 1;

  return {
    keyword,
    level,
    enabled,
    page,
    pageSize: DEFAULT_WORD_PAGE_SIZE,
  };
}

export function buildWordQueryFromFilters(filters: SensitiveWordFilters): LocationQueryRaw {
  const next: LocationQueryRaw = {};
  const trimmedKeyword = filters.keyword.trim();
  if (trimmedKeyword) {
    next.keyword = trimmedKeyword;
  }
  if (filters.level) {
    next.level = filters.level;
  }
  if (filters.enabled !== "all") {
    next.enabled = filters.enabled;
  }
  if (filters.page > 1) {
    next.page = String(filters.page);
  }
  return next;
}

export function toListSensitiveWordsParams(
  filters: SensitiveWordFilters,
): ListSensitiveWordsParams {
  const params: ListSensitiveWordsParams = {
    page: filters.page,
    pageSize: filters.pageSize,
  };
  const trimmedKeyword = filters.keyword.trim();
  if (trimmedKeyword) {
    params.keyword = trimmedKeyword;
  }
  if (filters.level) {
    params.level = filters.level;
  }
  if (filters.enabled === "true") {
    params.enabled = true;
  } else if (filters.enabled === "false") {
    params.enabled = false;
  }
  return params;
}

export function validateWordDraft(draft: WordDraftInput): WordDraftValidation {
  const trimmedWord = draft.word.trim();
  let wordError: string | null = null;
  if (!trimmedWord) {
    wordError = "请输入敏感词文本";
  } else if (trimmedWord.length > 64) {
    wordError = "敏感词长度不能超过 64 个字符";
  }

  const trimmedCategory = draft.category.trim();
  let categoryError: string | null = null;
  if (trimmedCategory.length > 32) {
    categoryError = "分类名称不能超过 32 个字符";
  }

  return {
    valid: wordError === null && categoryError === null,
    wordError,
    categoryError,
  };
}

export function describeModerationError(error: unknown): ModerationErrorState {
  if (isApiError(error)) {
    if (
      error.httpStatus === 401 ||
      error.code === AUTH_ERROR_CODES.UNAUTHORIZED ||
      error.code === AUTH_ERROR_CODES.SESSION_EXPIRED
    ) {
      return {
        kind: "unauthenticated",
        title: "请先登录管理后台",
        detail: "当前会话缺失或已失效，请使用具备敏感词管理权限的管理员账号登录。",
        traceId: error.traceId,
      };
    }
    if (
      error.httpStatus === 403 ||
      error.code === AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED ||
      error.code === AUTH_ERROR_CODES.FORBIDDEN ||
      error.code === AUTH_ERROR_CODES.ACCOUNT_BANNED
    ) {
      return {
        kind: "forbidden",
        title: "无权管理敏感词库",
        detail: "当前账号缺少后台准入（admin:access）或词库管理（admin:word:manage）权限。",
        traceId: error.traceId,
      };
    }
    if (error.code === MODERATION_ERROR_CODES.SENSITIVE_WORD_ALREADY_EXISTS) {
      return {
        kind: "failed",
        title: "敏感词已存在",
        detail: "词库中已存在相同词条（不区分英文大小写），请直接编辑既有词条。",
        traceId: error.traceId,
      };
    }
    if (error.code === MODERATION_ERROR_CODES.SENSITIVE_WORD_NOT_FOUND) {
      return {
        kind: "failed",
        title: "敏感词不存在",
        detail: "该词条可能已被其他管理员删除，请刷新列表后重试。",
        traceId: error.traceId,
      };
    }
    return {
      kind: "failed",
      title: "操作失败",
      detail: error.message,
      traceId: error.traceId,
    };
  }
  return {
    kind: "failed",
    title: "无法连接后端服务",
    detail: "请检查后端服务是否已启动，或稍后点击重试。",
  };
}

export function formatWordTimestamp(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return iso;
  }
  return date.toLocaleString("zh-CN", {
    hour12: false,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}
