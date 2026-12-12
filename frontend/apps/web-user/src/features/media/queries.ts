import {
  completeMediaUpload,
  createMediaUpload,
  isApiError,
  uploadConfig,
  type CreateMediaUploadReq,
  type MediaUploadResp,
} from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { handleUnauthorizedAuthError } from "@/features/auth";
import { useAuthSessionStore } from "@/stores/auth-session";
import { deriveMedia } from "./derived-media";
import { computeSha256Hex, putPresignedObject } from "./direct-upload";
import type { MediaAssetKind, MediaPlayMode, UploadedMedia, UploadLimits } from "./models";
import { FALLBACK_LIMITS } from "./validation";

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
    thumbUrl: resp.thumbUrl ?? null,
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

/** 申请授权、直传原文件与可选派生文件、确认完成，在同一个 mutation 内连续串联。 */
export function useUploadMediaMutation() {
  const queryClient = useQueryClient();
  const authSession = useAuthSessionStore();

  return useMutation({
    mutationFn: async ({ file, onProgress }: UploadMediaVariables) => {
      const [metadata, sha256] = await Promise.all([deriveMedia(file), computeSha256Hex(file)]);
      const derivedBlob = metadata.derivedBlob?.size ? metadata.derivedBlob : null;
      let derived: CreateMediaUploadReq["derived"];
      if (derivedBlob) {
        derived = {
          contentType: "image/jpeg",
          sizeBytes: derivedBlob.size,
          sha256: await computeSha256Hex(derivedBlob),
        };
      }

      const auth = await createMediaUpload({
        fileName: file.name,
        contentType: file.type,
        sizeBytes: file.size,
        sha256,
        derived,
      });

      await putPresignedObject(auth.originalUpload, file, {
        onProgress: (loaded, total) => {
          if (total <= 0) return;
          onProgress?.(Math.min(95, Math.round((loaded / total) * 95)));
        },
      });

      let derivedUploaded = false;
      if (auth.derivedUpload && derivedBlob) {
        try {
          await putPresignedObject(auth.derivedUpload, derivedBlob);
          derivedUploaded = true;
        } catch {
          // 派生文件失败按契约降级，由读方回退原图或无封面播放。
          derivedUploaded = false;
        }
      }

      const resp = await completeMediaUpload(auth.assetId, {
        width: metadata.width ?? undefined,
        height: metadata.height ?? undefined,
        durationSeconds: metadata.durationSeconds ?? undefined,
        derivedUploaded,
      });
      onProgress?.(100);
      return resp;
    },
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
