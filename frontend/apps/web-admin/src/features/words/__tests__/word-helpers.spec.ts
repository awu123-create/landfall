import { AUTH_ERROR_CODES, ApiError } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import { wordKeys } from "../queries";
import {
  MODERATION_ERROR_CODES,
  buildWordQueryFromFilters,
  describeModerationError,
  parseWordFiltersFromQuery,
  toListSensitiveWordsParams,
  validateWordDraft,
} from "../word-helpers";

describe("moderation word helpers", () => {
  it("keeps wordKeys hierarchical under admin sensitive-words prefix", () => {
    const filters = parseWordFiltersFromQuery({
      keyword: "违规",
      level: "high",
      enabled: "true",
      page: "2",
    });
    expect(wordKeys.all).toEqual(["admin", "sensitive-words"]);
    expect(wordKeys.lists().slice(0, wordKeys.all.length)).toEqual(wordKeys.all);
    expect(wordKeys.list(filters).slice(0, wordKeys.lists().length)).toEqual(wordKeys.lists());
  });

  it("parses and serializes URL filter query cleanly", () => {
    const parsed = parseWordFiltersFromQuery({
      keyword: "  广告  ",
      level: "normal",
      enabled: "false",
      page: "3",
    });
    expect(parsed).toEqual({
      keyword: "广告",
      level: "NORMAL",
      enabled: "false",
      page: 3,
      pageSize: 20,
    });
    expect(buildWordQueryFromFilters(parsed)).toEqual({
      keyword: "广告",
      level: "NORMAL",
      enabled: "false",
      page: "3",
    });
    expect(toListSensitiveWordsParams(parsed)).toEqual({
      keyword: "广告",
      level: "NORMAL",
      enabled: false,
      page: 3,
      pageSize: 20,
    });

    const fallback = parseWordFiltersFromQuery({ level: "INVALID", enabled: "maybe", page: "0" });
    expect(fallback).toEqual({
      keyword: "",
      level: "",
      enabled: "all",
      page: 1,
      pageSize: 20,
    });
    expect(buildWordQueryFromFilters(fallback)).toEqual({});
  });

  it("validates sensitive word drafts before submit", () => {
    expect(
      validateWordDraft({ word: "  ", level: "HIGH", category: "GENERAL", enabled: true }),
    ).toEqual({
      valid: false,
      wordError: "请输入敏感词文本",
      categoryError: null,
    });
    expect(
      validateWordDraft({
        word: "a".repeat(65),
        level: "HIGH",
        category: "c".repeat(33),
        enabled: true,
      }),
    ).toEqual({
      valid: false,
      wordError: "敏感词长度不能超过 64 个字符",
      categoryError: "分类名称不能超过 32 个字符",
    });
    expect(
      validateWordDraft({ word: "违禁词", level: "HIGH", category: "ILLEGAL", enabled: true })
        .valid,
    ).toBe(true);
  });

  it("maps numeric auth and moderation error codes cleanly", () => {
    expect(
      describeModerationError(
        new ApiError({
          code: AUTH_ERROR_CODES.FORBIDDEN,
          message: "无权",
          httpStatus: 403,
          traceId: "t-403",
        }),
      ),
    ).toMatchObject({ kind: "forbidden", traceId: "t-403" });

    expect(
      describeModerationError(
        new ApiError({
          code: MODERATION_ERROR_CODES.SENSITIVE_WORD_ALREADY_EXISTS,
          message: "重复",
          httpStatus: 400,
        }),
      ),
    ).toMatchObject({ kind: "failed", title: "敏感词已存在" });

    expect(
      describeModerationError(
        new ApiError({
          code: MODERATION_ERROR_CODES.SENSITIVE_WORD_NOT_FOUND,
          message: "不存在",
          httpStatus: 404,
        }),
      ),
    ).toMatchObject({ kind: "failed", title: "敏感词不存在" });
  });
});
