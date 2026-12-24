import type { LocationQuery } from "vue-router";
import type { PostContentType } from "./models";

/** 检索条件。字段对应契约里 `GET /api/v1/public/posts/search` 的查询参数。 */
export interface PostSearchCriteria {
  keyword?: string;
  tagIds?: string[];
  /** `YYYY-MM-DD`，含当日 */
  from?: string;
  /** `YYYY-MM-DD`，含当日 */
  to?: string;
  contentType?: PostContentType;
  sort?: "LATEST" | "HOT" | "TOP_RATED";
}

export interface ParsedSearchCriteria {
  criteria: PostSearchCriteria;
  /** 与 criteria.tagIds 一一对应的标签名；缺失或长度不匹配时为空数组，由视图回退显示短 ID。 */
  tagNames: string[];
  hasDateRangeError: boolean;
}

function queryValue(value: LocationQuery[keyof LocationQuery]): string {
  const first = Array.isArray(value) ? value[0] : value;
  return typeof first === "string" ? first : "";
}

function isValidDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(`${value}T00:00:00Z`);
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value;
}

function parseContentType(raw: string): PostContentType | undefined {
  return raw === "TEXT" || raw === "IMAGE" || raw === "VIDEO" ? raw : undefined;
}

function parseSort(raw: string): PostSearchCriteria["sort"] {
  return raw === "HOT" || raw === "TOP_RATED" ? raw : "LATEST";
}

/** UUID 形如 8-4-4-4-12 的十六进制串；URL 里出现的非法值直接丢弃，不进入请求。 */
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * 解析 URL 中的 `tagIds`：既支持重复参数（`?tagIds=a&tagIds=b`），也支持逗号分隔
 * （`?tagIds=a,b`）。去重、小写归一后只保留合法 UUID。
 */
function parseTagIds(value: LocationQuery[keyof LocationQuery]): string[] | undefined {
  const rawValues = Array.isArray(value) ? value : typeof value === "string" ? [value] : [];
  const ids = rawValues
    .flatMap((item) => String(item).split(","))
    .map((item) => item.trim().toLowerCase())
    .filter((item) => UUID_PATTERN.test(item));
  const unique = [...new Set(ids)];
  return unique.length > 0 ? unique : undefined;
}

/** 解析与 tagIds 对齐的标签名映射：仅支持重复参数（`?tagNames=a&tagNames=b`）。 */
function parseTagNames(
  value: LocationQuery[keyof LocationQuery],
  tagIds: string[] | undefined,
): string[] {
  if (!tagIds || tagIds.length === 0) return [];
  const rawValues = Array.isArray(value) ? value : typeof value === "string" ? [value] : [];
  const names = rawValues.map((item) => String(item).trim());
  if (names.length !== tagIds.length) return [];
  return names;
}

/** URL 是外部输入：在这里一次完成裁剪、白名单校验与日期归一化。 */
export function parseSearchCriteria(query: LocationQuery): ParsedSearchCriteria {
  const keyword = queryValue(query.keyword).trim();
  const rawFrom = queryValue(query.from);
  const rawTo = queryValue(query.to);
  const from = isValidDate(rawFrom) ? rawFrom : undefined;
  const to = isValidDate(rawTo) ? rawTo : undefined;
  const tagIds = parseTagIds(query.tagIds);

  return {
    criteria: {
      keyword: keyword || undefined,
      tagIds,
      contentType: parseContentType(queryValue(query.type)),
      from,
      to,
      sort: parseSort(queryValue(query.sort)),
    },
    tagNames: parseTagNames(query.tagNames, tagIds),
    hasDateRangeError: Boolean(from && to && from > to),
  };
}

export function isEmptyCriteria(criteria: PostSearchCriteria): boolean {
  return (
    !criteria.keyword?.trim() &&
    !criteria.tagIds?.length &&
    !criteria.from &&
    !criteria.to &&
    !criteria.contentType
  );
}
