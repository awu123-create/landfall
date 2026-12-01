import type { OpenApiDocument } from "orval";

type JsonRecord = Record<string, unknown>;

interface EnvelopeSchema extends JsonRecord {
  properties: JsonRecord;
}

const HTTP_METHODS = new Set(["get", "put", "post", "delete", "options", "head", "patch", "trace"]);

const SUCCESS_STATUS_RE = /^2\d\d$/;
const SCHEMA_REF_PREFIX = "#/components/schemas/";

const BINARY_MEDIA_PREFIXES = ["image/", "video/", "audio/"];
const BINARY_MEDIA_TYPES = new Set([
  "application/octet-stream",
  "application/vnd.apple.mpegurl",
  "application/x-mpegurl",
]);

function isRecord(value: unknown): value is JsonRecord {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isBinaryMediaType(mediaType: string): boolean {
  const normalized = mediaType.split(";")[0]?.trim().toLowerCase() ?? "";
  return (
    BINARY_MEDIA_TYPES.has(normalized) ||
    BINARY_MEDIA_PREFIXES.some((prefix) => normalized.startsWith(prefix))
  );
}

function extractSchemaName(schema: unknown): string | null {
  if (!isRecord(schema) || typeof schema.$ref !== "string") {
    return null;
  }
  return schema.$ref.startsWith(SCHEMA_REF_PREFIX)
    ? schema.$ref.slice(SCHEMA_REF_PREFIX.length)
    : null;
}

function isApiResponseEnvelope(schemaName: string, schema: unknown): schema is EnvelopeSchema {
  if (!schemaName.startsWith("ApiResponse") || !isRecord(schema) || !isRecord(schema.properties)) {
    return false;
  }
  const props = schema.properties;
  return "code" in props && "message" in props && "traceId" in props;
}

function hasBinaryMediaContent(response: JsonRecord): boolean {
  if (!isRecord(response.content)) {
    return false;
  }
  return Object.keys(response.content).some(isBinaryMediaType);
}

function unwrapEnvelopeResponse(
  response: JsonRecord,
  schemas: JsonRecord,
  candidateSchemaNames: Set<string>,
): void {
  if (!isRecord(response.content)) {
    return;
  }
  const firstEntry = Object.entries(response.content)[0];
  if (!firstEntry) {
    return;
  }
  const [, mediaObject] = firstEntry;
  if (!isRecord(mediaObject)) {
    return;
  }
  const schemaName = extractSchemaName(mediaObject.schema);
  if (!schemaName) {
    return;
  }
  const envelopeSchema = schemas[schemaName];
  if (!isApiResponseEnvelope(schemaName, envelopeSchema)) {
    return;
  }

  candidateSchemaNames.add(schemaName);

  if (schemaName === "ApiResponseVoid") {
    delete response.content;
    return;
  }

  const dataSchema = envelopeSchema.properties.data;
  if (!isRecord(dataSchema)) {
    delete response.content;
    return;
  }

  const { description: _ignoredDescription, ...innerDataSchema } = dataSchema;
  response.content = {
    "application/json": {
      schema: innerDataSchema,
    },
  };
}

function collectReferencedSchemas(node: unknown, refs: Set<string>): void {
  if (Array.isArray(node)) {
    for (const item of node) {
      collectReferencedSchemas(item, refs);
    }
    return;
  }
  if (!isRecord(node)) {
    return;
  }
  if (typeof node.$ref === "string" && node.$ref.startsWith(SCHEMA_REF_PREFIX)) {
    refs.add(node.$ref.slice(SCHEMA_REF_PREFIX.length));
  }
  for (const value of Object.values(node)) {
    collectReferencedSchemas(value, refs);
  }
}

function transformDocument(input: JsonRecord): JsonRecord {
  const doc = structuredClone(input);
  const components = isRecord(doc.components) ? doc.components : undefined;
  const schemas = components && isRecord(components.schemas) ? components.schemas : {};
  const candidateSchemaNames = new Set<string>();

  if (isRecord(doc.paths)) {
    for (const [pathKey, pathItem] of Object.entries(doc.paths)) {
      if (!isRecord(pathItem)) {
        continue;
      }
      let remainingMethods = 0;
      for (const [key, operation] of Object.entries(pathItem)) {
        if (!HTTP_METHODS.has(key.toLowerCase()) || !isRecord(operation)) {
          continue;
        }
        const responses = isRecord(operation.responses) ? operation.responses : undefined;
        const successResponses = responses
          ? Object.entries(responses)
              .filter(([statusCode]) => SUCCESS_STATUS_RE.test(statusCode))
              .map(([, resp]) => resp)
              .filter(isRecord)
          : [];

        if (successResponses.some(hasBinaryMediaContent)) {
          delete pathItem[key];
          continue;
        }
        for (const successResponse of successResponses) {
          unwrapEnvelopeResponse(successResponse, schemas, candidateSchemaNames);
        }
        remainingMethods += 1;
      }
      if (remainingMethods === 0) {
        delete doc.paths[pathKey];
      }
    }
  }

  const stillReferenced = new Set<string>();
  collectReferencedSchemas(doc.paths, stillReferenced);
  for (const [name, schema] of Object.entries(schemas)) {
    if (!candidateSchemaNames.has(name)) {
      collectReferencedSchemas(schema, stillReferenced);
    }
  }
  for (const schemaName of candidateSchemaNames) {
    if (!stillReferenced.has(schemaName)) {
      delete schemas[schemaName];
    }
  }

  return doc;
}

/**
 * 预处理后端导出的 OpenAPI 文档：
 * 1. 过滤 2xx（含 200/206 Range）响应为裸二进制媒体流的端点，交由 <img>/<video>/hls.js 直接消费；
 * 2. 将 2xx 成功响应上的 ApiResponse<T> 外壳解包为内层 T（ApiResponseVoid 转为无响应体 void），
 *    且仅清理不再被任何剩余响应引用的外壳 Schema，避免产生悬空 $ref。
 */
export function transformLandfallOpenApi(input: OpenApiDocument): OpenApiDocument {
  return transformDocument(input) as OpenApiDocument;
}
