import { cleanup, fireEvent, render } from "@testing-library/vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import CopyableId from "../CopyableId.vue";

const FULL_ID = "019ac0d6-d400-7000-8000-000000000101";
const originalClipboard = Object.getOwnPropertyDescriptor(navigator, "clipboard");

function setClipboard(value: unknown): void {
  Object.defineProperty(navigator, "clipboard", { configurable: true, value });
}

describe("CopyableId", () => {
  afterEach(() => {
    cleanup();
    if (originalClipboard) {
      Object.defineProperty(navigator, "clipboard", originalClipboard);
    } else {
      Reflect.deleteProperty(navigator, "clipboard");
    }
  });

  it("长 ID 缩略展示但保留完整 title，并复制完整原值", async () => {
    const writeText = vi.fn<(value: string) => Promise<void>>().mockResolvedValue();
    setClipboard({ writeText });
    const { getByText, getByRole, findByText } = render(CopyableId, {
      props: { value: FULL_ID, label: "评论 ID" },
    });

    const code = getByText("019ac0d6…0101");
    expect(code.getAttribute("title")).toBe(FULL_ID);
    await fireEvent.click(getByRole("button", { name: `复制评论 ID ${FULL_ID}` }));

    expect(writeText).toHaveBeenCalledWith(FULL_ID);
    expect(await findByText("已复制")).toBeTruthy();
  });

  it("短 ID 原样展示", () => {
    const { getByText } = render(CopyableId, { props: { value: "comment-normal" } });
    expect(getByText("comment-normal")).toBeTruthy();
  });

  it("剪贴板不可用时展示失败而不抛未捕获错误", async () => {
    setClipboard(undefined);
    const { getByRole, findByText } = render(CopyableId, { props: { value: FULL_ID } });

    await fireEvent.click(getByRole("button", { name: `复制ID ${FULL_ID}` }));
    expect(await findByText("复制失败")).toBeTruthy();
  });

  it("写入剪贴板失败时不假报成功", async () => {
    setClipboard({ writeText: vi.fn().mockRejectedValue(new Error("denied")) });
    const { getByRole, findByText, queryByText } = render(CopyableId, {
      props: { value: FULL_ID },
    });

    await fireEvent.click(getByRole("button", { name: `复制ID ${FULL_ID}` }));
    expect(await findByText("复制失败")).toBeTruthy();
    expect(queryByText("已复制")).toBeNull();
  });
});
