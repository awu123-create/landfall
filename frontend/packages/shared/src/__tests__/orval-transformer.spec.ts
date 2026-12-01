import type { OpenApiDocument } from "orval";
import { describe, expect, it } from "vitest";
import { transformLandfallOpenApi } from "../../orval-transformer";

describe("transformLandfallOpenApi", () => {
  it("strips 200 and 206 binary media streams while unwrapping 200/201 JSON envelopes safely", () => {
    const spec = {
      openapi: "3.1.0",
      info: { title: "Landfall API", version: "v1" },
      paths: {
        "/api/v1/public/media/{assetId}/raw": {
          get: {
            operationId: "streamMedia",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "image/jpeg": { schema: { type: "string", format: "binary" } },
                  "*/*": { schema: { type: "string", format: "binary" } },
                },
              },
            },
          },
        },
        "/api/v1/public/media/{assetId}/video": {
          get: {
            operationId: "streamVideoRange",
            responses: {
              "206": {
                description: "Partial Content",
                content: {
                  "video/mp4": { schema: { type: "string", format: "binary" } },
                },
              },
            },
          },
        },
        "/api/v1/media/upload": {
          post: {
            operationId: "uploadMedia",
            requestBody: {
              content: {
                "multipart/form-data": { schema: { type: "object" } },
              },
            },
            responses: {
              "201": {
                description: "Created",
                content: {
                  "*/*": {
                    schema: { $ref: "#/components/schemas/ApiResponseMediaAssetResp" },
                  },
                },
              },
            },
          },
        },
        "/api/v1/auth/logout": {
          post: {
            operationId: "logout",
            responses: {
              "200": {
                description: "OK",
                content: {
                  "*/*": {
                    schema: { $ref: "#/components/schemas/ApiResponseVoid" },
                  },
                },
              },
              "400": {
                description: "Bad Request",
                content: {
                  "application/json": {
                    schema: { $ref: "#/components/schemas/ApiResponseVoid" },
                  },
                },
              },
            },
          },
        },
      },
      components: {
        schemas: {
          ApiResponseMediaAssetResp: {
            type: "object",
            properties: {
              code: { type: "integer" },
              message: { type: "string" },
              traceId: { type: "string" },
              data: { $ref: "#/components/schemas/MediaAssetResp", description: "载荷" },
            },
          },
          ApiResponseVoid: {
            type: "object",
            properties: {
              code: { type: "integer" },
              message: { type: "string" },
              traceId: { type: "string" },
              data: { type: "object" },
            },
          },
          MediaAssetResp: {
            type: "object",
            properties: { assetId: { type: "string" } },
            required: ["assetId"],
          },
        },
      },
    } as unknown as OpenApiDocument;

    const transformed = transformLandfallOpenApi(spec);
    const paths = transformed.paths as Record<string, Record<string, Record<string, unknown>>>;
    const schemas = transformed.components?.schemas as Record<string, unknown>;

    expect(paths).not.toHaveProperty("/api/v1/public/media/{assetId}/raw");
    expect(paths).not.toHaveProperty("/api/v1/public/media/{assetId}/video");
    expect(paths).toHaveProperty("/api/v1/media/upload");
    expect(
      (paths["/api/v1/media/upload"]?.post?.responses as Record<string, Record<string, unknown>>)?.[
        "201"
      ]?.content,
    ).toEqual({
      "application/json": {
        schema: { $ref: "#/components/schemas/MediaAssetResp" },
      },
    });
    expect(
      (paths["/api/v1/auth/logout"]?.post?.responses as Record<string, unknown>)?.["200"],
    ).toEqual({
      description: "OK",
    });
    expect(schemas).not.toHaveProperty("ApiResponseMediaAssetResp");
    // 400 仍引用 ApiResponseVoid，不得删除以避免悬空 $ref
    expect(schemas).toHaveProperty("ApiResponseVoid");
    expect(schemas).toHaveProperty("MediaAssetResp");
  });
});
