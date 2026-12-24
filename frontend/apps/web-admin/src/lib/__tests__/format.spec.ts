import { describe, expect, it } from "vitest";
import { formatDateTime } from "../format";

describe("formatDateTime", () => {
  it("输出精确到分钟的紧凑单行时间", () => {
    const iso = "2026-12-08T06:07:09Z";
    const expected = new Intl.DateTimeFormat("zh-CN", {
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      hour12: false,
    }).format(new Date(iso));

    const formatted = formatDateTime(iso);
    expect(formatted).toBe(expected);
    expect(formatted).not.toContain("\n");
    expect(formatted).toMatch(/^\d{4}\/\d{2}\/\d{2} \d{2}:\d{2}$/);
  });

  it("非法日期保留原字符串", () => {
    expect(formatDateTime("not-a-date")).toBe("not-a-date");
  });
});
