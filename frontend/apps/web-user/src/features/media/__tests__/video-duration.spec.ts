import { describe, expect, it } from "vitest";
import { exceedsDurationLimit, formatDuration } from "../video-duration";

describe("exceedsDurationLimit", () => {
  it("未超过上限时放行", () => {
    expect(exceedsDurationLimit(59, 60)).toBe(false);
  });

  it("容差内的溢出仍放行（容器时长误差 1 秒）", () => {
    expect(exceedsDurationLimit(61, 60)).toBe(false);
  });

  it("超过容差后拒绝", () => {
    expect(exceedsDurationLimit(63, 60)).toBe(true);
  });

  it("时长不可读（NaN / Infinity）时不拒绝，交给服务端兜底", () => {
    expect(exceedsDurationLimit(Number.NaN, 60)).toBe(false);
    expect(exceedsDurationLimit(Number.POSITIVE_INFINITY, 60)).toBe(false);
  });
});

describe("formatDuration", () => {
  it("不足一分钟只显示秒", () => {
    expect(formatDuration(45)).toBe("45 秒");
  });

  it("超过一分钟显示分与秒", () => {
    expect(formatDuration(125)).toBe("2 分 5 秒");
  });

  it("负数与小数被归一到整秒", () => {
    expect(formatDuration(-3)).toBe("0 秒");
    expect(formatDuration(59.6)).toBe("1 分 0 秒");
  });
});
