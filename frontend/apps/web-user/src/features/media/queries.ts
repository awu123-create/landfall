import { isApiError, upload, uploadConfig, type MediaUploadResp } from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { handleUnauthorizedAuthError } from "@/features/auth";
import { useAuthSessionStore } from "@/stores/auth-session";
import type { MediaAssetKind, MediaPlayMode, UploadedMedia, UploadLimits } from "./models";
import { FALLBACK_LIMITS } from "./validation";

/** 上传超时单独放宽：默认 15s 对 50MB 视频不够。 */
const UPLOAD_TIMEOUT_MS = 120_000;

export const mediaKeys = {
  all: ["media"] as const,
  limits: () => [...mediaKeys.all, "limits"] as const,
};

/** 上传阈值；失败时回退到与后端一致的默认值，不阻断发布。 */
export function useUploadLimitsQuery() {
  return useQuery<UploadLimits>({
    queryKey: mediaKeys.limits(),
    queryFn: async () => {
      const resp = await uploadConfig();
      return {
        maxImageBytes: resp.maxImageBytes,
        maxVideoBytes: resp.maxVideoBytes,
        maxImagesPerPost: resp.maxImagesPerPost,
        allowedImageTypes: resp.allowedImageTypes,
        allowedVideoTypes: resp.allowedVideoTypes,
        maxVideoDurationSeconds: resp.maxVideoDurationSeconds,
      };
    },
    staleTime: 5 * 60 * 1000,
    retry: 1,
    placeholderData: FALLBACK_LIMITS,
  });
}

function toKind(raw: string): MediaAssetKind {
  return raw === "VIDEO" ? "VIDEO" : "IMAGE";
}

function toPlayMode(raw: string): MediaPlayMode {
  return raw === "HLS" || raw === "RANGE" ? raw : "IMAGE";
}

export function toUploadedMedia(resp: MediaUploadResp): UploadedMedia {
  return {
    assetId: resp.assetId,
    mediaType: toKind(resp.mediaType),
    rawUrl: resp.rawUrl,
    coverUrl: resp.coverUrl ?? null,
    playMode: toPlayMode(resp.playMode),
    width: resp.width ?? null,
    height: resp.height ?? null,
  };
}

export interface UploadMediaVariables {
  file: File;
  onProgress?: (percent: number) => void;
}

/** 单文件上传；进度回调来自 Axios 的 `onUploadProgress`。 */
export function useUploadMediaMutation() {
  const queryClient = useQueryClient();
  const authSession = useAuthSessionStore();

  return useMutation({
    mutationFn: ({ file, onProgress }: UploadMediaVariables) =>
      upload(
        { file },
        {
          timeout: UPLOAD_TIMEOUT_MS,
          onUploadProgress: (event) => {
            if (!event.total) return;
            // 留 1% 给服务端落库与缩略图，避免进度条先到 100 再等接口
            onProgress?.(Math.min(99, Math.round((event.loaded / event.total) * 100)));
          },
        },
      ),
    onError: (error) => {
      if (
        isApiError(error) &&
        (error.httpStatus === 401 || error.code === 20001 || error.code === 20006)
      ) {
        handleUnauthorizedAuthError(error, authSession, queryClient);
      }
    },
  });
}
