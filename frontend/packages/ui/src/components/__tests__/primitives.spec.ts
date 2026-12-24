import { cleanup, fireEvent, render } from "@testing-library/vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import { defineComponent, ref } from "vue";
import Checkbox from "../checkbox/Checkbox.vue";
import Select from "../select/Select.vue";
import Table from "../table/Table.vue";
import TableBody from "../table/TableBody.vue";
import TableCell from "../table/TableCell.vue";
import TableHead from "../table/TableHead.vue";
import TableHeader from "../table/TableHeader.vue";
import TableRow from "../table/TableRow.vue";

const OPTIONS = `
  <option value="TEXT">纯文</option>
  <option value="VIDEO">视频</option>
`;

describe("Select", () => {
  afterEach(cleanup);

  it("通过 v-model 同步选择值并保留 combobox 无障碍名称", async () => {
    const Wrapper = defineComponent({
      components: { Select },
      setup() {
        return { value: ref("TEXT") };
      },
      template: `
        <Select v-model="value" aria-label="作品形态">${OPTIONS}</Select>
        <output aria-label="当前形态">{{ value }}</output>
      `,
    });
    const { getByRole } = render(Wrapper);

    await fireEvent.update(getByRole("combobox", { name: "作品形态" }), "VIDEO");
    expect(getByRole("status", { name: "当前形态" }).textContent).toBe("VIDEO");
  });

  it("v-model 与 change 同时使用时，提交读取到最新选择值", async () => {
    const Wrapper = defineComponent({
      components: { Select },
      setup() {
        const value = ref("TEXT");
        const submitted = ref("");
        function submit(): void {
          submitted.value = value.value;
        }
        return { value, submitted, submit };
      },
      template: `
        <Select v-model="value" aria-label="作品形态" @change="submit">${OPTIONS}</Select>
        <output aria-label="已提交形态">{{ submitted }}</output>
      `,
    });
    const { getByRole } = render(Wrapper);

    await fireEvent.update(getByRole("combobox", { name: "作品形态" }), "VIDEO");
    expect(getByRole("status", { name: "已提交形态" }).textContent).toBe("VIDEO");
  });

  it("支持 value 与 change 监听，父级 change 只触发一次", async () => {
    const onChange = vi.fn();
    const { getByRole } = render(Select, {
      attrs: { value: "TEXT", onChange, "aria-label": "作品形态" },
      slots: { default: OPTIONS },
    });

    await fireEvent.update(getByRole("combobox", { name: "作品形态" }), "VIDEO");
    expect(onChange).toHaveBeenCalledTimes(1);
    expect((getByRole("combobox") as HTMLSelectElement).value).toBe("VIDEO");
  });
});

describe("Checkbox", () => {
  afterEach(cleanup);

  it("未传 modelValue 时使用 checked 属性并保留 change 监听", async () => {
    const onChange = vi.fn();
    const { getByRole } = render(Checkbox, {
      attrs: { checked: true, onChange, "aria-label": "只看被举报" },
    });
    const checkbox = getByRole("checkbox", { name: "只看被举报" }) as HTMLInputElement;

    expect(checkbox.checked).toBe(true);
    await fireEvent.click(checkbox);
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it("通过 v-model 同步布尔值并透传原生属性", async () => {
    const Wrapper = defineComponent({
      components: { Checkbox },
      setup() {
        const checked = ref(false);
        const submitted = ref<boolean | null>(null);
        function submit(): void {
          submitted.value = checked.value;
        }
        return { checked, submitted, submit };
      },
      template: `
        <label for="enabled">立即启用</label>
        <Checkbox id="enabled" v-model="checked" name="enabled" @change="submit" />
        <output aria-label="启用状态">{{ checked }}</output>
        <output aria-label="已提交启用状态">{{ submitted }}</output>
      `,
    });
    const { getByLabelText, getByRole } = render(Wrapper);
    const checkbox = getByLabelText("立即启用") as HTMLInputElement;

    expect(checkbox.name).toBe("enabled");
    await fireEvent.click(checkbox);
    expect(checkbox.checked).toBe(true);
    expect(getByRole("status", { name: "启用状态" }).textContent).toBe("true");
    expect(getByRole("status", { name: "已提交启用状态" }).textContent).toBe("true");
  });
});

describe("Table primitives", () => {
  afterEach(cleanup);

  it("把无障碍名称与行列属性落在对应语义元素上", () => {
    const Wrapper = defineComponent({
      components: { Table, TableHeader, TableBody, TableRow, TableHead, TableCell },
      template: `
        <Table aria-label="账号列表" data-testid="accounts">
          <TableHeader>
            <TableRow><TableHead scope="rowgroup">昵称</TableHead></TableRow>
          </TableHeader>
          <TableBody>
            <TableRow><TableCell data-testid="nickname">观星者</TableCell></TableRow>
          </TableBody>
        </Table>
      `,
    });
    const { getByRole, getByTestId } = render(Wrapper);

    expect(getByRole("table", { name: "账号列表" })).toBe(getByTestId("accounts"));
    expect(getByRole("rowheader", { name: "昵称" }).getAttribute("scope")).toBe("rowgroup");
    expect(getByTestId("nickname").tagName).toBe("TD");
  });
});
