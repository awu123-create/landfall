import { isApiError } from "@landfall/shared";

export interface AdminApiErrorDescription {
  title: string;
  detail: string;
  traceId?: string;
}

/** 把后台接口异常翻译成页面可直接展示的标题 + 说明 + traceId。 */
export function describeAdminApiError(error: unknown): AdminApiErrorDescription {
  if (!isApiError(error)) {
    return { title: "请求失败", detail: "请稍后重试，或检查后端服务是否可用。" };
  }
  if (error.httpStatus === 403) {
    return {
      title: "没有该操作的后台权限",
      detail: `${error.message}。请让超级管理员在「角色权限」页授予对应权限点。`,
      traceId: error.traceId,
    };
  }
  if (error.httpStatus === 401) {
    return {
      title: "登录状态已失效",
      detail: "请退出后重新登录后台。",
      traceId: error.traceId,
    };
  }
  if (error.httpStatus === 404) {
    return { title: "目标不存在", detail: error.message, traceId: error.traceId };
  }
  return {
    title: error.message,
    detail: error.traceId ? `服务端 traceId：${error.traceId}` : "请稍后重试。",
    traceId: error.traceId,
  };
}
