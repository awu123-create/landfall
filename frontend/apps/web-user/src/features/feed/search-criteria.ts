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
  sort?: "LATEST" | "HOT" | "TOP_RATED" | "RECOMMEND";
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
