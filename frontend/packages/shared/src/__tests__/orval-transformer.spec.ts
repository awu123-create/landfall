import type { OpenApiDocument } from "orval";
import { describe, expect, it } from "vitest";
import { transformLandfallOpenApi } from "../../orval-transformer";

describe("transformLandfallOpenApi", () => {
  it("unwraps 2xx ApiResponse envelopes and prunes unreferenced wrapper schemas without breaking remaining $refs", () => {
    const spec = {
      openapi: "3.1.0",
      info: { title: "Landfall API", version: "v1" },
      paths: {
        "/api/v1/media/uploads": {
          post: {
            operationId: "createMediaUpload",
            requestBody: {
              content: {
                "application/json": { schema: { type: "object" } },
              },
            },
            responses: {
              "200": {
                description: "OK",
                content: {
                  "application/json": {
                    schema: { $ref: "#/components/schemas/ApiResponseMediaUploadResp" },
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
          ApiResponseMediaUploadResp: {
            type: "object",
            properties: {
              code: { type: "integer" },
              message: { type: "string" },
              traceId: { type: "string" },
              data: { $ref: "#/components/schemas/MediaUploadResp", description: "载荷" },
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
          MediaUploadResp: {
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

    expect(
      (
        paths["/api/v1/media/uploads"]?.post?.responses as Record<string, Record<string, unknown>>
      )?.["200"]?.content,
    ).toEqual({
      "application/json": {
        schema: { $ref: "#/components/schemas/MediaUploadResp" },
      },
    });
    expect(
      (paths["/api/v1/auth/logout"]?.post?.responses as Record<string, unknown>)?.["200"],
    ).toEqual({
      description: "OK",
    });
    expect(schemas).not.toHaveProperty("ApiResponseMediaUploadResp");
    // 400 仍引用 ApiResponseVoid，不得删除以避免悬空 $ref
    expect(schemas).toHaveProperty("ApiResponseVoid");
    expect(schemas).toHaveProperty("MediaUploadResp");
  });
});
